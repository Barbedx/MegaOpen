package ua.megaopen.companion.ui.overview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ua.megaopen.companion.R
import ua.megaopen.companion.media.NowPlaying
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.overview.blocks.CoverImage
import ua.megaopen.companion.ui.overview.blocks.titleOf

/** «Title — Artist», one line. */
private fun line(np: NowPlaying): String = titleOf(np) + if (np.artist.isNotEmpty()) " — ${np.artist}" else ""

/** The landscape track row under the deck: the cover and «title — artist» in one line. */
@Composable
fun TrackRow(np: NowPlaying?, modifier: Modifier = Modifier) {
    Row(modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CoverImage(np?.cover, 48.dp)
        Text(np?.let(::line) ?: stringResource(R.string.media_none), color = if (np == null) Palette.InkDim else Palette.Ink,
            fontSize = Dimens.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The portrait track chip at the bottom of the block; nothing while nothing plays. */
@Composable
fun TrackChip(np: NowPlaying?, modifier: Modifier = Modifier) {
    if (np == null) return
    Row(modifier.background(Palette.GlassChip, RoundedCornerShape(50)).padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CoverImage(np.cover, 24.dp)
        Text(line(np), color = Palette.Ink, fontSize = Dimens.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
