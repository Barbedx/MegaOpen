package ua.megaopen.companion.car

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.UsbOff
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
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
import ua.megaopen.companion.ui.Palette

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

    /** No board: red. A board but no answer yet, or an answer older than [FRESH_MS]: yellow; older than [GONE_MS]: red. */
    fun health(link: CarFeed.Link, nowMs: Long): LinkHealth {
        if (!link.up) return LinkHealth.Gone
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
        if (!link.up || link.lastMs == 0L) return null
        val s = ((nowMs - link.lastMs).coerceAtLeast(0) / 1000).toInt()
        return when {
            s < 60 -> LinkAge(s, LinkAge.Unit.Sec)
            s < 3600 -> LinkAge(s / 60, LinkAge.Unit.Min)
            else -> LinkAge(s / 3600, LinkAge.Unit.Hour)
        }
    }

    fun color(h: LinkHealth) = when (h) {
        LinkHealth.Fresh -> Palette.Ok
        LinkHealth.Stale -> Palette.Warn
        LinkHealth.Gone -> Palette.Bad
    }

    fun name(up: Boolean): Int = if (up) R.string.link_usb else R.string.link_none
}

/** The USB trident; crossed when there is no board. */
fun LinkBadge.icon(up: Boolean): ImageVector = if (up) Icons.Filled.Usb else Icons.Filled.UsbOff

/**
 * The compact "board link" badge: the way's symbol in the health's colour and
 * the age of the last answer ("2 s"); with no board, the crossed symbol and
 * "no board". The way's name is the symbol's description. [iconOnly]: the symbol alone (the
 * compact overview on a window too narrow for the words).
 */
@Composable
fun LinkBadgeView(link: CarFeed.Link, nowMs: Long, modifier: Modifier = Modifier, small: Boolean = false, iconOnly: Boolean = false) {
    val c = LinkBadge.color(LinkBadge.health(link, nowMs))
    val age = LinkBadge.age(link, nowMs)
    val text = when {
        !link.up -> stringResource(R.string.link_none)
        age == null -> ""
        else -> stringResource(when (age.unit) {
            LinkAge.Unit.Sec -> R.string.link_age_s
            LinkAge.Unit.Min -> R.string.link_age_m
            LinkAge.Unit.Hour -> R.string.link_age_h
        }, age.value)
    }
    Row(
        modifier.background(Palette.GlassChip, RoundedCornerShape(50))
            .padding(horizontal = if (small) 6.dp else 10.dp, vertical = if (small) 2.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(LinkBadge.icon(link.up), stringResource(LinkBadge.name(link.up)), tint = c,
            modifier = Modifier.size(if (small) 14.dp else 20.dp))
        if (text.isNotEmpty() && !iconOnly) Text(text, color = c, fontSize = if (small) 10.sp else 14.sp, modifier = Modifier.padding(start = 4.dp))
    }
}
