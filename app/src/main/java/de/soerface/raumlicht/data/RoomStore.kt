package de.soerface.raumlicht.data

import android.content.Context
import de.soerface.raumlicht.rooms.Room
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.rooms.RoomsData
import de.soerface.raumlicht.wled.sim.VirtualLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The rooms, shared by all screens (one instance per process): loaded once, every change is
 * saved. [rooms] is null until loaded.
 */
class RoomStore private constructor(context: Context) {
    private val repo = RoomRepository(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _rooms = MutableStateFlow<RoomsData?>(null)
    val rooms: StateFlow<RoomsData?> = _rooms.asStateFlow()
    private val mutex = Mutex()

    init {
        scope.launch { _rooms.value = repo.load() }
    }

    suspend fun data(): RoomsData = mutex.withLock { _rooms.value ?: repo.load().also { _rooms.value = it } }

    /** Applies [change] and saves the result (if it changed). Throws what [change] throws. */
    suspend fun update(change: (RoomsData) -> RoomsData): RoomsData = mutex.withLock {
        val old = _rooms.value ?: repo.load()
        val new = change(old)
        if (new != old) {
            _rooms.value = new
            repo.save(new)
        }
        new
    }

    /** A room by id: a saved one or a built-in demo room. */
    fun room(id: String?): Room? = DemoRooms.all.firstOrNull { it.id == id } ?: _rooms.value?.room(id)

    companion object {
        @Volatile private var instance: RoomStore? = null

        fun get(context: Context): RoomStore =
            instance ?: synchronized(this) { instance ?: RoomStore(context).also { instance = it } }
    }
}

/** Built-in rooms with simulated devices (never saved; their maps are, under their storage keys). */
object DemoRooms {
    /** The single demo strip of the single-device app (its map key "demo" is kept). */
    val one = Room(
        id = "demo",
        name = "Demo room",
        devices = listOf(RoomDevice(id = "sim-1", host = "demo", name = "Demo strip", ledCount = VirtualLayout.DEFAULT_LED_COUNT, simulated = true)),
        storageKey = "demo",
        demo = true,
    )

    /** Two simulated strips side by side, to try rooms with several devices. */
    val two = Room(
        id = "demo2",
        name = "Demo room, 2 strips",
        devices = listOf(
            RoomDevice(id = "sim-1", host = "demo", name = "Demo strip A", ledCount = VirtualLayout.DEFAULT_LED_COUNT, simulated = true),
            RoomDevice(id = "sim-2", host = "demo", name = "Demo strip B", ledCount = 100, simulated = true),
        ),
        storageKey = "demo2",
        demo = true,
    )

    /** A tree, a helix and a shelf corner with a ready-made 3D map: to try the 3D view, 3D effects and 3D painting. */
    val three = Room(
        id = "demo3d",
        name = "Demo room, 3D",
        devices = listOf(
            RoomDevice(id = "sim-1", host = "demo", name = "Tree", ledCount = 150, simulated = true),
            RoomDevice(id = "sim-2", host = "demo", name = "Helix", ledCount = 100, simulated = true),
            RoomDevice(id = "sim-3", host = "demo", name = "Shelf", ledCount = 100, simulated = true),
        ),
        storageKey = "demo3d",
        demo = true,
    )

    val all = listOf(one, two, three)
}
