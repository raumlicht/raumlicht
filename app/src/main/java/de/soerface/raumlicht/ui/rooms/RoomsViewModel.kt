package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.R
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.soerface.raumlicht.data.Backup
import de.soerface.raumlicht.data.BackupContents
import de.soerface.raumlicht.data.BackupManager
import de.soerface.raumlicht.data.LedMapRepository
import de.soerface.raumlicht.data.RoomStore
import de.soerface.raumlicht.discovery.FoundDevice
import de.soerface.raumlicht.discovery.FoundVia
import de.soerface.raumlicht.discovery.HttpWledProbe
import de.soerface.raumlicht.discovery.LocalNetworkInfo
import de.soerface.raumlicht.discovery.MdnsBrowser
import de.soerface.raumlicht.discovery.Subnet
import de.soerface.raumlicht.discovery.WledFinder
import de.soerface.raumlicht.rooms.Room
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.rooms.RoomsData
import de.soerface.raumlicht.rooms.RoomsEditor
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.wled.Blink
import de.soerface.raumlicht.wled.DdpOutput
import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

/** The finder's state. */
data class FinderState(
    val scanning: Boolean = false,
    /** Addresses swept (own /24), for the progress. */
    val total: Int = 0,
    val probed: Int = 0,
    /** "192.168.1.0/24", or null without Wi-Fi. */
    val network: String? = null,
    val found: List<FoundDevice> = emptyList(),
    val error: String? = null,
    /** mDNS found something (it works on this network). */
    val mdnsHits: Int = 0,
)

/** Backup export/import on the rooms screen. */
/** What kind of map a room has, for its card on the start screen. */
enum class MapKind { NONE, FLAT, SPACE }

data class BackupUiState(
    val busy: Boolean = false,
    /** A backup that was read and waits for the user's confirmation to import it. */
    val pending: BackupContents? = null,
    val message: String? = null,
    val isError: Boolean = false,
)

/** A message for the rooms screens (errors of adding, blinking ...). */
data class RoomsMessage(val text: String, val isError: Boolean = true, val retryHost: String? = null)

/**
 * Rooms and their devices: create, rename, delete, add devices (by IP or from the finder),
 * device status while a room's setup is shown, blinking a device that is not streamed to.
 */
class RoomsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val store = RoomStore.get(application)
    val rooms: StateFlow<RoomsData?> = store.rooms

    private val _statuses = MutableStateFlow<Map<String, DeviceStatus>>(emptyMap())
    /** Status of the devices of the watched room, by device id. */
    val statuses: StateFlow<Map<String, DeviceStatus>> = _statuses.asStateFlow()
    private var watchJob: Job? = null

    private val _message = MutableStateFlow<RoomsMessage?>(null)
    val message: StateFlow<RoomsMessage?> = _message.asStateFlow()

    private val _busy = MutableStateFlow(false)
    /** Adding a device (probing its address). */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _blinking = MutableStateFlow<String?>(null)
    /** Host currently blinked by the finder / setup (not through an open room). */
    val blinking: StateFlow<String?> = _blinking.asStateFlow()

    private val finder = WledFinder(HttpWledProbe())
    private val _finder = MutableStateFlow(FinderState())
    val finderState: StateFlow<FinderState> = _finder.asStateFlow()
    private var scanJob: Job? = null

    fun room(id: String?): Room? = store.room(id)

    private val mapRepo = de.soerface.raumlicht.data.LedMapRepository(application)
    private val _maps = MutableStateFlow<Map<String, MapKind>>(emptyMap())
    /** The kind of map of each saved room, by room id (refreshed by [refreshMaps]). */
    val maps: StateFlow<Map<String, MapKind>> = _maps.asStateFlow()

    fun refreshMaps() {
        viewModelScope.launch {
            val rooms = store.rooms.value?.rooms.orEmpty()
            _maps.value = rooms.associate { r ->
                r.id to when {
                    mapRepo.has3D(r.storageKey) -> MapKind.SPACE
                    mapRepo.has(r.storageKey) -> MapKind.FLAT
                    else -> MapKind.NONE
                }
            }
        }
    }

    private val backups = BackupManager(application)
    private val _backup = MutableStateFlow(BackupUiState())
    val backup: StateFlow<BackupUiState> = _backup.asStateFlow()

    fun backupFileName(): String = backups.suggestedName()

    fun exportBackup(uri: android.net.Uri) {
        viewModelScope.launch {
            _backup.value = BackupUiState(busy = true)
            _backup.value = try {
                val n = backups.export(uri)
                val rooms = store.data().rooms.size
                BackupUiState(message = app.resources.getQuantityString(R.plurals.backup_saved, rooms, rooms, n))
            } catch (e: Exception) {
                BackupUiState(message = app.getString(R.string.backup_failed, e.message ?: e.toString()), isError = true)
            }
        }
    }

    /** Reads the backup at [uri]; on success it waits in [BackupUiState.pending] for [importBackup] or [cancelImport]. */
    fun readBackup(uri: android.net.Uri) {
        viewModelScope.launch {
            _backup.value = BackupUiState(busy = true)
            _backup.value = try {
                BackupUiState(pending = backups.read(uri))
            } catch (e: Exception) {
                BackupUiState(message = e.message ?: e.toString(), isError = true)
            }
        }
    }

    fun cancelImport() {
        _backup.value = BackupUiState()
    }

    /** Replaces everything with the pending backup, then calls [onDone] (which restarts the app). */
    fun importBackup(onDone: () -> Unit) {
        val contents = _backup.value.pending ?: return
        viewModelScope.launch {
            _backup.value = BackupUiState(busy = true)
            try {
                // let the closed room's last saves finish before its files are replaced
                delay(500)
                backups.restore(contents)
                onDone()
            } catch (e: Exception) {
                _backup.value = BackupUiState(message = app.getString(R.string.backup_import_failed, e.message ?: e.toString()), isError = true)
            }
        }
    }

    fun clearBackupMessage() {
        _backup.update { it.copy(message = null) }
    }

    fun clearMessage() {
        _message.value = null
    }

    /** Creates a room and returns its id. */
    suspend fun createRoom(name: String?): String {
        val id = UUID.randomUUID().toString().take(8)
        store.update { RoomsEditor.createRoom(it, id, name) }
        return id
    }

    fun renameRoom(id: String, name: String?) {
        viewModelScope.launch { store.update { RoomsEditor.renameRoom(it, id, name) } }
    }

    /** Deletes the room and its maps and painting. */
    fun deleteRoom(id: String) {
        viewModelScope.launch {
            val key = store.room(id)?.storageKey
            store.update { RoomsEditor.deleteRoom(it, id) }
            if (key != null) withContext(Dispatchers.IO) {
                val files = getApplication<Application>().filesDir
                val name = LedMapRepository.fileName(key)
                listOf("ledmaps/$name.json", "ledmaps/$name.jpg", "${Backup.PHOTOS}/$name.jpg", "ledmaps/$name.3d.json", "paint/$name.json").forEach { File(files, it).delete() }
                File(files, "paint").listFiles { f -> f.name.startsWith("$name~") }?.forEach { it.delete() }
            }
        }
    }

    fun renameDevice(id: String, name: String?) {
        viewModelScope.launch { store.update { RoomsEditor.renameDevice(it, id, name) } }
    }

    fun removeDevice(id: String) {
        viewModelScope.launch { store.update { RoomsEditor.removeDevice(it, id) } }
    }

    fun moveDevice(id: String, by: Int) {
        viewModelScope.launch { store.update { RoomsEditor.moveDevice(it, id, by) } }
    }

    /**
     * Adds the WLED at [host] to room [roomId] (null: a new room is created first). Asks the
     * device for its info first; if it does not answer, nothing is added unless [evenIfOffline].
     * Calls [onAdded] with the room id.
     */
    fun addDevice(roomId: String?, host: String, info: WledInfo? = null, evenIfOffline: Boolean = false, onAdded: (String) -> Unit = {}) {
        val h = host.trim()
        if (h.isEmpty()) return
        viewModelScope.launch {
            _busy.value = true
            _message.value = null
            try {
                val i = info ?: try {
                    withTimeout(4_000) { WledClient(h).info() }
                } catch (e: Exception) {
                    if (!evenIfOffline) {
                        _message.value = RoomsMessage(app.getString(R.string.msg_cannot_reach, h, (e.message ?: e.toString()).removePrefix("Cannot reach $h: ")), retryHost = h)
                        return@launch
                    }
                    null
                }
                if (i != null && !WledFinder.isWled(i)) {
                    _message.value = RoomsMessage(app.getString(R.string.msg_not_wled, h))
                    return@launch
                }
                val target = roomId ?: createRoom(null)
                store.update { RoomsEditor.addDevice(it, target, h, i, newId = { UUID.randomUUID().toString().take(8) }) }
                _message.value = RoomsMessage(app.getString(R.string.msg_added, i?.name?.ifBlank { null } ?: h), isError = false)
                onAdded(target)
            } catch (e: RoomsEditor.DeviceInOtherRoom) {
                _message.value = RoomsMessage(e.message ?: app.getString(R.string.msg_other_room))
            } catch (e: Exception) {
                _message.value = RoomsMessage(e.message ?: e.toString())
            } finally {
                _busy.value = false
            }
        }
    }

    /** Polls the devices of [roomId] while its setup screen shows (until [unwatch]). */
    fun watch(roomId: String) {
        watchJob?.cancel()
        _statuses.value = emptyMap()
        watchJob = viewModelScope.launch {
            while (isActive) {
                val r = store.room(roomId) ?: break
                val list = r.devices.filterNot { it.simulated }
                val answers = coroutineScope {
                    list.map { d -> async { d to runCatching { withTimeout(3_000) { WledClient(d.host).info() } } } }.awaitAll()
                }
                _statuses.value = answers.associate { (d, a) ->
                    val info = a.getOrNull()
                    d.id to DeviceStatus(
                        deviceId = d.id, label = d.label, host = d.host, online = info != null, info = info,
                        error = a.exceptionOrNull()?.let { it.message ?: it.toString() },
                        ledCount = info?.leds?.count ?: d.ledCount, rgbw = info?.leds?.rgbw ?: d.rgbw,
                        live = info?.live == true,
                    )
                }
                // remember MAC / LED count / RGBW of devices that answer
                store.update { data ->
                    answers.fold(data) { acc, (d, a) -> a.getOrNull()?.let { RoomsEditor.updateFromInfo(acc, d.id, it) } ?: acc }
                }
                delay(4_000)
            }
        }
    }

    fun unwatch() {
        watchJob?.cancel()
        watchJob = null
    }

    /**
     * Blinks the WLED at [host] on its own (a short DDP stream), then hands it back: WLED returns
     * to its own effect after its realtime timeout.
     */
    fun blink(host: String, ledCount: Int, rgbw: Boolean) {
        if (_blinking.value != null || ledCount <= 0) return
        _blinking.value = host
        viewModelScope.launch {
            val out = DdpOutput.udp(WledClient.parseHost(host).host, ledCount, rgbw = rgbw)
            try {
                Blink.run(ledCount) { out.show(it) }
                delay(50)
            } catch (e: Exception) {
                _message.value = RoomsMessage(app.getString(R.string.msg_blink_failed, e.message ?: e.toString()))
            } finally {
                out.release()
                out.close()
                _blinking.value = null
            }
        }
    }

    // ---- finder ----

    /** Scans the current Wi-Fi: mDNS and a sweep of the own /24, both at once. */
    fun scan() {
        scanJob?.cancel()
        finder.reset()
        val own = LocalNetworkInfo.ownAddress(getApplication())
        val hosts = own?.let { Subnet.hosts(it.ip, it.prefixLength) }.orEmpty()
        _finder.value = FinderState(
            scanning = true,
            total = hosts.size,
            network = own?.let { o -> Subnet.toInt(o.ip)?.let { "${Subnet.toIp(it and (-1 shl 8))}/24" } },
            error = if (own == null) app.getString(R.string.finder_no_wifi) else null,
        )
        scanJob = viewModelScope.launch {
            val collect = launch {
                finder.found.collect { list -> _finder.update { it.copy(found = list) } }
            }
            val progress = launch {
                finder.probed.collect { n -> _finder.update { it.copy(probed = n) } }
            }
            val mdns = launch {
                withTimeoutOrNull(MDNS_MILLIS) {
                    MdnsBrowser(getApplication()).hosts().collect { h ->
                        _finder.update { it.copy(mdnsHits = it.mdnsHits + 1) }
                        launch { finder.offer(h, FoundVia.MDNS) }
                    }
                }
            }
            withContext(Dispatchers.IO) { finder.sweep(hosts) }
            // give mDNS a moment longer if the sweep was quick
            withTimeoutOrNull(1_500) { mdns.join() }
            mdns.cancel()
            // saved devices whose address changed (DHCP): update by MAC
            val byMac = finder.found.value.mapNotNull { d -> d.mac?.let { it to d.host } }.filter { WledFinder.isIpv4(it.second) }.toMap()
            if (byMac.isNotEmpty()) store.update { RoomsEditor.applyDiscovered(it, byMac) }
            _finder.update { it.copy(scanning = false, found = finder.found.value) }
            collect.cancel()
            progress.cancel()
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _finder.update { it.copy(scanning = false) }
    }

    /** The saved device that is [found] (same MAC, or same host if it has none), with its room. */
    fun savedAs(data: RoomsData?, found: FoundDevice): Pair<Room, RoomDevice>? {
        data ?: return null
        return data.findByMac(found.mac)
            ?: data.rooms.firstNotNullOfOrNull { r -> r.devices.firstOrNull { it.mac == null && it.host == found.host }?.let { r to it } }
    }

    override fun onCleared() {
        scanJob?.cancel()
        watchJob?.cancel()
    }

    companion object {
        const val MDNS_MILLIS = 8_000L
    }
}
