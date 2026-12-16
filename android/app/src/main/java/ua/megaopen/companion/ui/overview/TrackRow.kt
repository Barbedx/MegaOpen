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

