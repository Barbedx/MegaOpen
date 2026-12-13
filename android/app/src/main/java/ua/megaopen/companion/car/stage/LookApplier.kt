package ua.megaopen.companion.car.stage

import android.content.res.AssetManager
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.Quality
import ua.megaopen.companion.car.CarLook

/**
 * The one place a [CarLook] reaches a [FilamentCarView] (architecture §5.1, §6: it was applied
 * twice, in CarActivity and in the door window). [diff] says which parts of the look changed
 * (pure: LookApplierTest), [apply] puts those parts on a view. The model ([Part.Model], the body)
 * is the caller's: it rebuilds the scene ([CarStage]) or the whole window (DoorWindow), so
 * [apply] never touches it.
 */
object LookApplier {
    enum class Part {
        /** The body: a new model, the scene rebuilt. */
        Model,
        /** The render quality: live, no rebuild. */
        Quality,
        /** The paint, its finish and the rims. */
        Paint,
        /** The headlamps' and the side lights' tint. */
        Lamps,
        /** The number plates. */
        Plate,
        /** The road style while driving. */
        Road,
    }

    /** Every part a view takes without a rebuild: what a freshly built view needs. */
    val LIVE: Set<Part> = setOf(Part.Quality, Part.Paint, Part.Lamps, Part.Plate, Part.Road)

    /** What changed from [old] to [new]; [old] null (nothing applied yet): every part. */
    fun diff(old: CarLook?, new: CarLook): Set<Part> {
        if (old == null) return Part.entries.toSet()
        return buildSet {
            if (old.body != new.body) add(Part.Model)
            if (old.quality != new.quality) add(Part.Quality)
            if (old.paint != new.paint || old.finish != new.finish || old.rims != new.rims) add(Part.Paint)
            if (old.head != new.head || old.position != new.position) add(Part.Lamps)
            if (old.plate != new.plate) add(Part.Plate)
            if (old.road != new.road) add(Part.Road)
        }
    }

    /** The quality a view gets for [l]: the setting, at most [max] (the door window: MID). */
    fun quality(l: CarLook, max: Quality? = null): Quality = if (max != null && l.quality > max) max else l.quality

    /**
     * Puts [parts] of [l] on [v] ([Part.Model] ignored). The only place a view's render quality
     * is set: [maxQuality] caps it ([quality]).
     */
    fun apply(v: FilamentCarView, l: CarLook, assets: AssetManager, parts: Set<Part> = LIVE, maxQuality: Quality? = null) {
        if (Part.Quality in parts) v.quality = quality(l, maxQuality)
        if (Part.Paint in parts) v.paint(l.paint, l.finish, l.rims)
        if (Part.Lamps in parts) v.lampTint(l.head, l.position)
        if (Part.Plate in parts) v.plate(CarLook.plateOr(l, assets))
        if (Part.Road in parts) v.road(l.road)
    }
}
