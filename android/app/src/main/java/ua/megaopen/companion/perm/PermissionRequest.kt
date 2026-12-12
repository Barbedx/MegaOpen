package ua.megaopen.companion.perm

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * The one way a screen asks for a permission: `val ask = rememberPermissionRequest(graph.permissions)`,
 * then `ask(Permissions.Kind.Mic)`. A run-time kind shows the system's dialog; when Android
 * answers at once without one (denied for good), the app's info page opens instead. Any other
 * kind opens its system screen ([Permissions.open]); MainActivity's onResume reads the status
 * again on the way back.
 */
@Composable
fun rememberPermissionRequest(p: Permissions): (Permissions.Kind) -> Unit {
    val ctx = LocalContext.current
    val asked = remember { arrayOfNulls<Permissions.Kind>(1) }
    val at = remember { longArrayOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val k = asked[0] ?: return@rememberLauncherForActivityResult
        asked[0] = null
        p.answered(ctx, k)
        // no dialog was shown (an answer within a blink): denied for good, the app's page is the way
        if (!res.values.all { it } && SystemClock.elapsedRealtime() - at[0] < NO_DIALOG_MS) p.open(ctx, k)
    }
    return remember(p, launcher, ctx) {
        { k ->
            val perms = p.runtime(k)
            if (perms.isNotEmpty()) {
                asked[0] = k
                at[0] = SystemClock.elapsedRealtime()
                launcher.launch(perms)
            } else p.open(ctx, k)
        }
    }
}

private const val NO_DIALOG_MS = 350L
