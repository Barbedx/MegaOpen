package ua.megaopen.companion.ui.service.pages

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.media.Cover
import ua.megaopen.companion.media.MediaDiag
import ua.megaopen.companion.media.MediaListener
import ua.megaopen.companion.media.MediaSender
import ua.megaopen.companion.media.NowPlaying
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.rememberClock
import ua.megaopen.companion.ui.toast

/**
 * Service › Media: what the app can and does see of the music, so a refused access is plain
 * to see. Access, the listener, the sessions, the last track and its position, the board's
 * answer to it (once: the old Home card said it twice, audit §3), the cover as the board gets
 * it (48×48 bits) and the adb lines for a head unit without the access screen. The access
 * itself is granted on Settings › Permissions. Copied from the old home screen's media block,
 * MediaSection, CoverView and sentText.
 */
@Composable
fun MediaPage(graph: AppGraph) {
    val ctx = LocalContext.current
    val d by graph.media.diag.collectAsStateWithLifecycle()
    val np by graph.media.now.collectAsStateWithLifecycle()
    val sent by graph.mediaSender.status.collectAsStateWithLifecycle()
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    rememberClock()   // "N s ago" moves
    val yes = stringResource(R.string.mdiag_yes)
    val no = stringResource(R.string.mdiag_no)

    ServicePageColumn {
        Group(stringResource(R.string.mdiag_title), first = true) {
            if (!perms.has(Permissions.Kind.MediaAccess)) MissingPermission(Permissions.Kind.MediaAccess)
            Line(stringResource(R.string.mdiag_access, if (d.access) yes else no), main = true)
            Line(stringResource(R.string.mdiag_listener, if (d.connected) yes else no), main = true)
            Line(stringResource(R.string.mdiag_sessions, if (d.access) MediaDiag.sessionsText(d.sessions) else "—"))
            if (d.error.isNotEmpty()) Line(stringResource(R.string.mdiag_error, d.error), color = Palette.Warn)
            if (d.lastAtMs == 0L) Line(stringResource(R.string.mdiag_track_none))
            else {
                val ago = ((System.currentTimeMillis() - d.lastAtMs) / 1000).coerceAtLeast(0)
                Line(stringResource(R.string.mdiag_track, d.lastTrack, ago))
                MediaDiag.timeText(d.positionMs, d.durationMs).takeIf { it.isNotEmpty() }?.let { Line(stringResource(R.string.mdiag_time, it)) }
            }
        }

        Group(stringResource(R.string.svc_media_board)) {
            Line(sentText(ctx, sent), main = true)
        }

        Group(stringResource(R.string.svc_media_cover)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CoverView(np?.cover)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { NowPlayingText(np) }
            }
        }

        Group(stringResource(R.string.svc_media_adb)) {
            if (!d.access) {
                // Android 13+: an APK put on by hand may not get the listener ("restricted
                // setting") until App info › ⋮ › «Allow restricted settings»; head units
                // without that screen: adb. The board's other way: the head unit's own track
                // text (the board's «Track source» = hu or auto).
                if (Build.VERSION.SDK_INT >= 33) Line(stringResource(R.string.media_access_restricted))
                Line(stringResource(R.string.media_access_adb, listenerComponent(ctx).flattenToString()))
            }
            ActionRow(stringResource(R.string.svc_media_adb_note), stringResource(R.string.mdiag_copy_adb)) {
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("adb",
                    MediaDiag.adbCommands(ctx.packageName, listenerComponent(ctx).flattenToString())))
                toast(ctx, ctx.getString(R.string.mdiag_copied))
            }
        }
    }
}

@Composable
private fun NowPlayingText(np: NowPlaying?) {
    if (np == null) {
        Line(stringResource(R.string.media_none), main = true)
        return
    }
    Line(np.title.ifEmpty { "—" }, main = true)
    if (np.artist.isNotEmpty()) Line(np.artist, main = true)
    if (np.album.isNotEmpty()) Line(np.album)
    Line(stringResource(if (np.playing) R.string.media_playing else R.string.media_paused, np.app))
    if (np.cover == null) Line(stringResource(R.string.media_no_cover))
}

// The cover exactly as the board gets it: 48×48 bits, each a square.
@Composable
private fun CoverView(cover: Cover?) {
    val lit = MaterialTheme.colorScheme.onSurface
    val dark = MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.size(144.dp)) {
        drawRect(dark)
        if (cover == null) return@Canvas
        val cell = size.width / Cover.SIZE
        for (y in 0 until Cover.SIZE) for (x in 0 until Cover.SIZE) {
            if (cover.lit(x, y)) drawRect(lit, Offset(x * cell, y * cell), Size(cell, cell))
        }
    }
}

/** The board's answer to the last track sent: when, what, to which board, and what it said. */
private fun sentText(ctx: Context, st: MediaSender.Status?): String {
    if (st == null) return ctx.getString(R.string.media_not_sent)
    val result = when {
        !st.ok -> st.error
        st.artSent -> ctx.getString(R.string.media_ok_art)
        else -> ctx.getString(R.string.media_ok)
    }
    val what = st.sent?.title?.ifEmpty { null } ?: if (st.sent == null) ctx.getString(R.string.media_none) else st.sent.app
    val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(st.atMs))
    return ctx.getString(R.string.media_reply, time, what, st.board, result)
}

private fun listenerComponent(ctx: Context) = ComponentName(ctx, MediaListener::class.java)
