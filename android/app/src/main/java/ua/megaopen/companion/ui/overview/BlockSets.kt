package ua.megaopen.companion.ui.overview

import androidx.annotation.StringRes
import ua.megaopen.companion.R
import ua.megaopen.companion.car.Measure
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.car.measure

/**
 * One block of the overview's deck (architecture §4.7). Every block fits one of a set's
 * [BlockSets.SLOTS] places except [Tyres], which takes two ([slots]).
 */
sealed interface Block {
    /** How many of a set's places the block takes. */
    val slots: Int get() = 1

    /** The four tyres from above: state (colour and word), deviation %, the learning's progress. */
    data object Tyres : Block {
        override val slots get() = 2
    }

    /** Now playing: cover, title, artist. */
    data object Media : Block

    /** The lamps: handbrake, doors, lights, heater. */
    data object Lamps : Block

    /** A number with its unit and a small graph of [measure] (AppGraph.history). */
    data class Value(val measure: Measure) : Block
}

/** A page of the deck: [id] is what the settings store ([BlockSets.encode]); [blocks] in reading order. */
class BlockSet(val id: String, @StringRes val title: Int, val blocks: List<Block>) {
    /** Places taken: never more than [BlockSets.SLOTS] (BlockSetsTest). */
    val slots: Int get() = blocks.sumOf { it.slots }
}

/**
 * The block sets. The owner chooses which sets show and in which order (Settings ›
 * Overview, `Settings.Values.overview.sets`); what is in a set is fixed here (no block
 * editor in this version). Pure: BlockSetsTest.
 *
 * The «Шини» set is the tyres and the wheels' spread: the learning's progress is part
 * of the Tyres block (its KDoc), not a block of its own.
 */
object BlockSets {
    /** A set fits the deck without scrolling: at most this many places. */
    const val SLOTS = 4

    val ALL: List<BlockSet> = listOf(
        BlockSet("trip", R.string.set_trip, listOf(
            Block.Value(measure(Sig.SPEED)), Block.Value(measure(Sig.RPM)), Block.Media, Block.Lamps)),
        BlockSet("tyres", R.string.set_tyres, listOf(
            Block.Tyres, Block.Value(measure(Sig.WHEEL_SPREAD)))),
        BlockSet("engine", R.string.set_engine, listOf(
            Block.Value(measure(Sig.ENG_TEMP)), Block.Value(measure(Sig.BATT_V)),
            Block.Value(measure(Sig.BOOST)), Block.Value(measure(Sig.HEATER_W)))),
        BlockSet("climate", R.string.set_climate, listOf(
            Block.Value(measure(Sig.CABIN_TEMP)), Block.Value(measure(Sig.CLIM_SET)),
            Block.Value(measure(Sig.OUT_TEMP)), Block.Value(measure(Sig.CLIM_SUN)))),
        BlockSet("dynamics", R.string.set_dynamics, listOf(
            Block.Value(measure(Sig.ACCEL_LAT)), Block.Value(measure(Sig.YAW_RATE)),
            Block.Value(measure(Sig.THROTTLE)), Block.Value(measure(Sig.WHEEL_SPREAD)))),
    )

    /** On, in this order, when the owner chose nothing (or switched every set off). */
    val DEFAULT: List<String> = listOf("trip", "tyres", "engine", "climate")

    /** The set of [id]; null for an unknown one. */
    fun byId(id: String): BlockSet? = ALL.firstOrNull { it.id == id }

    /** The sets of [ids] in that order (unknown ids skipped). */
    fun sets(ids: List<String>): List<BlockSet> = ids.mapNotNull(::byId)

    /**
     * The stored value (`overview_sets`, "trip,tyres,engine,climate") to the ids shown, in order:
     * blanks, unknown ids and repeats are dropped; nothing left (or nothing stored) → [DEFAULT].
     */
    fun parse(stored: String?): List<String> {
        val ids = stored.orEmpty().split(',').map { it.trim() }.filter { byId(it) != null }.distinct()
        return ids.ifEmpty { DEFAULT }
    }

    /** The ids to the stored value: unknown ids and repeats dropped. An empty list stores "" (read back as [DEFAULT]). */
    fun encode(ids: List<String>): String = ids.filter { byId(it) != null }.distinct().joinToString(",")
}
