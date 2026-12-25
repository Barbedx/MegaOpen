package ua.megaopen.companion.ui

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The sizes every screen draws with, written once (architecture §2: a driver at the
 * wheel). Colours are [Palette]. No text under [Label].
 */
object Dimens {
    /** A rail or bar item, an overview button: the smallest target a driver hits. */
    val Target = 72.dp
    /** A settings row (list row, a switch, a choice): at least this tall. */
    val Row = 64.dp
    /** Between two targets. */
    val Gap = 8.dp
    /** A page's margin. */
    val Pad = 16.dp
    /** Between a page's groups. */
    val Group = 24.dp
    /** Card and block corners. */
    val Corner = 16.dp
    /** A colour swatch's circle. */
    val Swatch = 40.dp

    /** The rail's width (landscape): «Налаштування» in one line. */
    val RailWidth = 104.dp
    /** The bar's height (portrait). */
    val BarHeight = 80.dp
    /** ListDetail's list column in landscape. */
    val ListWidth = 320.dp
    /** ListDetail shows two columns from this content width. */
    val TwoPaneMinWidth = 640.dp

    /** A block's number. */
    val Value = 32.sp
    /** The smallest number on the overview. */
    val ValueMin = 28.sp
    /** The largest (the speed over the car). */
    val ValueMax = 40.sp
    /** A label, a note: the smallest text anywhere. */
    val Label = 14.sp
    /** A row's main text. */
    val Body = 16.sp
    /** A page's or a set's title. */
    val Title = 18.sp
}
