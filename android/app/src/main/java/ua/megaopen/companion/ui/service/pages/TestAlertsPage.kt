package ua.megaopen.companion.ui.service.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.alerts.Phrases
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.toast

/**
 * Service › Test alerts: the seven buttons. The board raises the alert as if the car had
 * (`POST /api/alerts/test`); this app says it. The request runs on the app's scope
 * (AppGraph.scope, architecture §4.1: no network in a screen's scope), the answer is a toast.
 * Copied from the old home screen's «Перевірка».
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TestAlertsPage(graph: AppGraph) {
    val app = LocalContext.current.applicationContext
    val board by graph.connection.board.collectAsStateWithLifecycle()

    ServicePageColumn {
        Group(stringResource(R.string.page_test_alerts), first = true) {
            Line(stringResource(R.string.home_test_note))
            if (board == null) Line(stringResource(R.string.svc_no_board), main = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                for (k in Phrases.KNOWN) {
                    OutlinedButton(enabled = board != null, modifier = Modifier.heightIn(min = Dimens.Row), onClick = {
                        val b = board ?: return@OutlinedButton
                        graph.scope.launch {
                            val msg = try {
                                val r = b.postJson("/api/alerts/test", JSONObject().put("sig", k.sig))
                                if (r.code == 200) app.getString(R.string.home_test_sent, b.label)
                                else app.getString(R.string.error_board, "HTTP ${r.code} ${r.text()}")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                app.getString(R.string.error_board, e.message ?: e.javaClass.simpleName)
                            }
                            toast(app, msg)
                        }
                    }) { Text(stringResource(k.label), fontSize = Dimens.Body) }
                }
            }
        }
    }
}
