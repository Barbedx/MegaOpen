package ua.megaopen.companion.car.stage

import android.content.res.AssetManager
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Presets
import ua.megaopen.carview.gfx.Surface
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
        /** The graphics params ([GfxParams]): live, no rebuild. Not a [CarLook] field: [diff] never names it, a fresh view takes it. */
        Gfx,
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
    val LIVE: Set<Part> = setOf(Part.Gfx, Part.Paint, Part.Lamps, Part.Plate, Part.Road)

    /** What changed from [old] to [new]; [old] null (nothing applied yet): every part. */
    fun diff(old: CarLook?, new: CarLook): Set<Part> {
        if (old == null) return Part.entries.toSet()
        return buildSet {
            if (old.body != new.body) add(Part.Model)
            if (old.paint != new.paint || old.finish != new.finish || old.rims != new.rims) add(Part.Paint)
            if (old.head != new.head || old.position != new.position) add(Part.Lamps)
            if (old.plate != new.plate) add(Part.Plate)
            if (old.road != new.road) add(Part.Road)
        }
    }

    /**
     * The params a view on [surface] gets until G3's GfxController resolves the stored config
     * (Settings.gfx, the class, the governor): Auto on an unknown device, i.e. «Середня» in the
     * studio, under the eco caps on [Surface.SMALL] (gfx.json "eco"). The stored setting does not
     * reach the scene yet (G0).
     */
    fun gfx(surface: Surface): GfxParams = if (surface == Surface.SMALL) Presets.Eco().on(GfxParams()) else GfxParams()

    /**
     * Puts [parts] of [l] on [v] ([Part.Model] ignored). The only place a view's graphics are set
     * ([Part.Gfx]: [gfx] for its [surface]).
     */
    fun apply(v: FilamentCarView, l: CarLook, assets: AssetManager, parts: Set<Part> = LIVE, surface: Surface = Surface.FULL) {
        if (Part.Gfx in parts) v.gfx = gfx(surface)
        if (Part.Paint in parts) v.paint(l.paint, l.finish, l.rims)
        if (Part.Lamps in parts) v.lampTint(l.head, l.position)
        if (Part.Plate in parts) v.plate(CarLook.plateOr(l, assets))
        if (Part.Road in parts) v.road(l.road)
    }
}
