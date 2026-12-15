package ua.megaopen.companion.ui

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import ua.megaopen.companion.R
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.link.UsbLink

/** A screen: a scrolling column with the page's margins. */
@Composable
fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, note: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (note != null) Note(note)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()

/** The connection in one line: the headline on Home, the notification, Diagnostics. */
fun stateText(ctx: Context, s: BoardConnection.State): String = when (s) {
    BoardConnection.State.Starting -> ctx.getString(R.string.state_starting)
    is BoardConnection.State.Usb -> ctx.getString(R.string.state_usb, s.name)
    BoardConnection.State.Waiting -> ctx.getString(R.string.state_waiting_usb)
}

/** SystemClock.elapsedRealtime, once a second: for ages that move ("N s ago"). */
@Composable
fun rememberClock(): Long {
    val now by produceState(SystemClock.elapsedRealtime()) {
        while (true) {
            value = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    return now
}

fun usbText(ctx: Context, u: UsbLink.State): String = when (u) {
    UsbLink.State.Unplugged -> ctx.getString(R.string.diag_usb_unplugged)
    UsbLink.State.NoPermission -> ctx.getString(R.string.diag_usb_permission)
    UsbLink.State.Connecting -> ctx.getString(R.string.diag_usb_connecting)
    is UsbLink.State.Up -> ctx.getString(R.string.diag_usb_up, u.hello.optString("fw"), u.hello.optString("build"))
    is UsbLink.State.Failed -> ctx.getString(R.string.diag_usb_failed, u.why)
}
