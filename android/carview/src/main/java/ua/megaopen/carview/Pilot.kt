package ua.megaopen.carview

import ua.megaopen.carview.world.Place

/** Drives the view in place of the car's data: the race ([ua.megaopen.carview.game.RaceDrive]). */
interface Pilot {
    /** The town it drives in ([Place.of]); another one: another town is drawn. */
    val place: Place
    /** The car on the place's tile: metres east and south of its corner, degrees from the north. */
    val pose: Pose
    /** The other cars. As many as at the start. */
    val others: List<Pose>
    /** How far the camera falls behind the car's turn, degrees. */
    val lean: Float
    /** Once a frame, [dt] s after the last: what the car shows. */
    fun step(dt: Float): CarState
}

/** A car on a tile; [speed] in m/s turns its wheels. */
class Pose(var east: Float = 0f, var south: Float = 0f, var heading: Float = 0f, var speed: Float = 0f)
