package ua.megaopen.companion.map

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import ua.megaopen.carview.world.Around
import ua.megaopen.carview.world.Place

/**
 * The road the car is on and what stands round it, out of the street map's file ([MapFile]): what the 3D
 * car's world follows. Read only while something looks at it; null without the file or a fresh fix.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun places(here: StateFlow<Here?>, map: StateFlow<MapFile.State>, scope: CoroutineScope, say: (String) -> Unit): StateFlow<Place?> =
    map.flatMapLatest { s -> if (s is MapFile.State.Ready) read(s, here, say) else flowOf(null) }
        .flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

/** These fixes, and null once the last one is [Here.STALE_MS] old: a receiver under a roof says nothing at all. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Here?>.fresh(now: () -> Long = System::currentTimeMillis): Flow<Here?> = transformLatest { h ->
    val left = if (h == null) 0 else Here.STALE_MS - (now() - h.at)
    if (left > 0) { emit(h); delay(left) }
    emit(null)
}

private fun read(s: MapFile.State.Ready, here: StateFlow<Here?>, say: (String) -> Unit): Flow<Place?> = flow {
    val a = try { Around(s.file) } catch (e: Exception) { say("map: not read for the 3D world: ${e.message}"); emit(null); return@flow }
    a.use {
        var told = false
        here.fresh().collect { h ->
            emit(if (h == null) null else try { it.look(h.lat, h.lon, h.course) } catch (e: Exception) {
                // no place in the line: where the car is stays on the head unit
                if (!told) { told = true; say("map: a tile not read: ${e.javaClass.simpleName}") }
                null
            })
        }
    }
}
