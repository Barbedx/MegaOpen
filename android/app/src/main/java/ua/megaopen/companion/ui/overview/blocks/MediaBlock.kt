package ua.megaopen.companion.ui.overview.blocks

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ua.megaopen.companion.R
import ua.megaopen.companion.media.Cover
import ua.megaopen.companion.media.NowPlaying
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette

/** The cover exactly as the board gets it: 48×48 bits, each a square (copied from the old home screen's cover view). */
@Composable
internal fun CoverImage(cover: Cover?, size: Dp) {
    Canvas(Modifier.size(size)) {
        drawRect(COVER_DARK)
        if (cover == null) return@Canvas
        val cell = this.size.width / Cover.SIZE
        for (y in 0 until Cover.SIZE) for (x in 0 until Cover.SIZE) {
            if (cover.lit(x, y)) drawRect(Palette.Ink, Offset(x * cell, y * cell), Size(cell, cell))
        }
    }
}

private val COVER_DARK = Color(0xFF2A2E35)

/** The title, «—» for a session with none. */
internal fun titleOf(np: NowPlaying): String = np.title.ifEmpty { "—" }

/** The landscape media block: the cover, the title and the artist. */
@Composable
fun MediaBlock(np: NowPlaying?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CoverImage(np?.cover, 64.dp)
        Column(Modifier.weight(1f)) {
            if (np == null) Text(stringResource(R.string.media_none), color = Palette.InkDim, fontSize = Dimens.Body, maxLines = 1)
            else {
                Text(titleOf(np), color = Palette.Ink, fontSize = Dimens.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (np.artist.isNotEmpty())
                    Text(np.artist, color = Palette.InkDim, fontSize = Dimens.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The portrait card: the title over the artist. */
@Composable
fun MediaCard(np: NowPlaying?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(stringResource(R.string.ov_track), color = Palette.InkDim, fontSize = Dimens.Label, maxLines = 1)
        Text(np?.let { titleOf(it) + if (it.artist.isNotEmpty()) " — ${it.artist}" else "" } ?: DASH,
            color = Palette.Ink, fontSize = Dimens.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
