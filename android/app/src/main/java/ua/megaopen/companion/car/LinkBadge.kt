package ua.megaopen.companion.car

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ua.megaopen.companion.R
import ua.megaopen.companion.board.Board

/** How alive the link to the board is: [Fresh] green, [Stale] yellow, [Gone] red. */
enum class LinkHealth { Fresh, Stale, Gone }

/** Age in [value] [unit]s: "2 s", "5 min", "3 h". */
data class LinkAge(val value: Int, val unit: Unit) {
    enum class Unit { Sec, Min, Hour }
}

/** What the link badge says, from a [CarFeed.Link] and the time (System.currentTimeMillis). */
object LinkBadge {
    const val FRESH_MS = 3_000L
    const val GONE_MS = 60_000L

    /** No board: red. A way but no answer yet, or an answer older than [FRESH_MS]: yellow; older than [GONE_MS]: red. */
    fun health(link: CarFeed.Link, nowMs: Long): LinkHealth {
        if (link.via == null) return LinkHealth.Gone
        if (link.lastMs == 0L) return LinkHealth.Stale
        val age = nowMs - link.lastMs
        return when {
            age <= FRESH_MS -> LinkHealth.Fresh
            age <= GONE_MS -> LinkHealth.Stale
            else -> LinkHealth.Gone
        }
    }

    /** The last answer's age, null when there was none (or the clock went back). */
    fun age(link: CarFeed.Link, nowMs: Long): LinkAge? {
        if (link.via == null || link.lastMs == 0L) return null
        val s = ((nowMs - link.lastMs).coerceAtLeast(0) / 1000).toInt()
        return when {
            s < 60 -> LinkAge(s, LinkAge.Unit.Sec)
            s < 3600 -> LinkAge(s / 60, LinkAge.Unit.Min)
            else -> LinkAge(s / 3600, LinkAge.Unit.Hour)
        }
    }

    fun color(h: LinkHealth) = when (h) {
        LinkHealth.Fresh -> Color(0xFF81C784)
        LinkHealth.Stale -> Color(0xFFFFD54F)
        LinkHealth.Gone -> Color(0xFFE57373)
    }

    fun viaName(via: Board.Via?): Int = when (via) {
        Board.Via.Usb -> R.string.link_usb
        Board.Via.Ble -> R.string.link_ble
        Board.Via.Wifi -> R.string.link_wifi
        null -> R.string.link_none
    }
}

/** The compact "board link" badge: a dot in the health's colour, the way, the age of the last answer. */
@Composable
fun LinkBadgeView(link: CarFeed.Link, nowMs: Long, modifier: Modifier = Modifier, small: Boolean = false) {
    val h = LinkBadge.health(link, nowMs)
    val c = LinkBadge.color(h)
    val age = LinkBadge.age(link, nowMs)
    val ageText = age?.let {
        stringResource(when (it.unit) {
            LinkAge.Unit.Sec -> R.string.link_age_s
            LinkAge.Unit.Min -> R.string.link_age_m
            LinkAge.Unit.Hour -> R.string.link_age_h
        }, it.value)
    }
    val text = stringResource(LinkBadge.viaName(link.via)) + (ageText?.let { " · $it" } ?: "")
    Row(
        modifier.background(Color(0xCC14161B), RoundedCornerShape(50))
            .padding(horizontal = if (small) 6.dp else 10.dp, vertical = if (small) 2.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.size(if (small) 6.dp else 8.dp).background(c, CircleShape)) {}
        Text(text, color = c, fontSize = if (small) 10.sp else 12.sp, modifier = Modifier.padding(start = 5.dp))
    }
}
