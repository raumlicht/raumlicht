package de.soerface.raumlicht.ui.rooms

import de.soerface.raumlicht.R
import android.app.Application
import android.os.Build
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
import de.soerface.raumlicht.discovery.Ipv4
import de.soerface.raumlicht.discovery.NetKind
import de.soerface.raumlicht.discovery.RangeInput
import de.soerface.raumlicht.discovery.ScanPlan
import de.soerface.raumlicht.discovery.ScanTarget
import de.soerface.raumlicht.discovery.SweepPart
import de.soerface.raumlicht.discovery.VpnHint
import de.soerface.raumlicht.discovery.WledFinder
import de.soerface.raumlicht.discovery.ApRoute
import de.soerface.raumlicht.discovery.WledAp
import de.soerface.raumlicht.discovery.WledApConnector
import de.soerface.raumlicht.rooms.ApLink
import de.soerface.raumlicht.wled.routedThrough
import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.rooms.RoomMapSummaries
import de.soerface.raumlicht.rooms.Room
import de.soerface.raumlicht.rooms.RoomDevice
import de.soerface.raumlicht.rooms.RoomsData
import de.soerface.raumlicht.rooms.RoomsEditor
import de.soerface.raumlicht.ui.DeviceStatus
import de.soerface.raumlicht.ui.map.MapViews
import de.soerface.raumlicht.wled.Blink
import de.soerface.raumlicht.wled.DdpOutput
import de.soerface.raumlicht.wled.WledClient
import de.soerface.raumlicht.usb.WledDevices
import de.soerface.raumlicht.usb.UsbEntry
import de.soerface.raumlicht.usb.UsbWled
import de.soerface.raumlicht.rooms.Connection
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import de.soerface.raumlicht.wled.OtherDeviceException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

/** One sweep of the finder: a network (or part of it, or a typed-in range) and its progress. */
data class NetworkProgress(
    val id: String,
    val kind: NetKind,
    /** "192.168.1.0/24", or the typed-in range. */
    val range: String,
    val total: Int,
    val probed: Int = 0,
    /** The network's size if only part of it is swept (the nearest addresses), else null. */
    val of: Long? = null,
    /** The network ([ScanTarget.key]) the sweep runs on, null for the default routing. */
    val network: String? = null,
    /**
     * Not swept: Android sends traffic for it into another network (e.g. a VPN captures the own
     * hotspot's subnet), so nothing could be found there.
     */
    val blockedBy: RouteWarning? = null,
)

/** A found device the default routing (blink, streaming) reaches through another network. */
data class RouteWarning(val kind: NetKind?, val range: String?)

/** A network only part of which was swept: "search further" can add [count] more addresses. */
data class MoreOption(val id: String, val kind: NetKind, val range: String, val count: Int)

/** The finder's state. */
data class FinderState(
    val scanning: Boolean = false,
    /** The sweeps of this search, per network, in order. */
    val networks: List<NetworkProgress> = emptyList(),
    val found: List<FoundDevice> = emptyList(),
    val error: String? = null,
    /** mDNS found something (it works on this network). */
    val mdnsHits: Int = 0,
    /** What "search further" offers once the search is done. */
    val more: List<MoreOption> = emptyList(),
    /** Connected VPNs that are not swept (single address or full tunnel): a range has to be entered. */
    val vpnHints: List<VpnHint> = emptyList(),
    /** By [FoundDevice.key]: found devices the default routing reaches through another network. */
    val routeWarnings: Map<String, RouteWarning> = emptyMap(),
    /** A WLED access point is one of the networks (the app's own request, or joined in the settings). */
    val wledAp: Boolean = false,
) {
    /** The network [network] (a [FoundDevice.network]) as shown, or null. */
    fun networkOf(network: String?): NetworkProgress? = network?.let { n -> networks.firstOrNull { it.network == n } }

    val total: Int get() = networks.sumOf { it.total }
    val probed: Int get() = networks.sumOf { it.probed }
}

/** The maps a room has, for its card and page. */
data class MapKinds(val flat: Boolean = false, val space: Boolean = false)

/** Backup export/import in the settings. */
data class BackupUiState(
    val busy: Boolean = false,
    /** A backup that was read and waits for the user's confirmation to import it. */
    val pending: BackupContents? = null,
    val message: String? = null,
    val isError: Boolean = false,
)

/**
 * A message for the rooms screens (errors of adding, blinking ...).
 * [roomId]: about what was just added to this room, for its page to show.
 */
data class RoomsMessage(val text: String, val isError: Boolean = true, val retryHost: String? = null, val roomId: String? = null)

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

    /** The finder's probe: 4.3.2.x (mDNS, node lists, a sweep that cannot bind) only through a WLED access point. */
    private val probe = HttpWledProbe().withAp(ApRoute(WledApConnector.get(application), null))
    private val finder = WledFinder(probe)
    private val _finder = MutableStateFlow(FinderState())
    val finderState: StateFlow<FinderState> = _finder.asStateFlow()
    private var scanJob: Job? = null
    /** The networks of the last [scan]. */
    private var targets: List<ScanTarget> = emptyList()
    /** Networks [scanMore] has extended (not offered again). */
    private val moreDone = HashSet<String>()
    private var customCount = 0
    /** The default network of the last [scan] is Wi-Fi / Ethernet (not mobile data). */
    private var defaultLocal = false
    /** All networks that are up at the last [scan], swept or not (to say where traffic goes). */
    private var others: List<de.soerface.raumlicht.discovery.SeenNetwork> = emptyList()

    fun room(id: String?): Room? = store.room(id)

    private val mapRepo = de.soerface.raumlicht.data.LedMapRepository(application)
    private val _maps = MutableStateFlow<Map<String, MapKinds>>(emptyMap())
    /** The kind of map of each saved room, by room id (refreshed by [refreshMaps]). */
    val maps: StateFlow<Map<String, MapKinds>> = _maps.asStateFlow()

    /** How each room's maps are looked at (zoom, camera), by room and single strip: kept when the phone is turned. */
    val mapViews = HashMap<String, MapViews>()

    fun refreshMaps() {
        viewModelScope.launch {
            val rooms = store.rooms.value?.rooms.orEmpty()
            _maps.value = rooms.associate { r ->
                r.id to MapKinds(flat = mapRepo.has(r.storageKey), space = mapRepo.has3D(r.storageKey))
            }
        }
    }

    private val _summaries = MutableStateFlow<RoomMapSummaries?>(null)
    /** The saved maps of the room whose page shows (see [loadSummaries]). */
    val summaries: StateFlow<RoomMapSummaries?> = _summaries.asStateFlow()
    private var summaryJob: Job? = null

    fun loadSummaries(roomId: String) {
        summaryJob?.cancel()
        summaryJob = viewModelScope.launch {
            val r = store.room(roomId) ?: return@launch
            val flat = mapRepo.load(r.storageKey)
            val space = mapRepo.load3D(r.storageKey)
            _summaries.value = withContext(Dispatchers.Default) { RoomMapSummaries.of(r, flat, space) }
        }
    }

    /** The map is being deleted (its file goes a moment later). */
    fun forgetSummary(in3D: Boolean) {
        summaryJob?.cancel()
        _summaries.update { s -> if (in3D) s?.copy(space = null) else s?.copy(flat = null) }
    }

    /** Deletes the 2D or 3D map of [room], which is not open. */
    fun deleteMap(room: Room, in3D: Boolean) {
        viewModelScope.launch {
            if (in3D) mapRepo.delete3D(room.storageKey) else mapRepo.delete(room.storageKey)
            refreshMaps()
            loadSummaries(room.id)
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

    /** Forgets the message, unless it is about what was just added to room [keepFor]. */
    fun clearMessage(keepFor: String? = null) = _message.update { m -> m?.takeIf { keepFor != null && it.roomId == keepFor } }

    /** Creates a room and returns its id. */
    suspend fun createRoom(name: String?): String {
        val id = UUID.randomUUID().toString().take(8)
        store.update { RoomsEditor.createRoom(it, id, name) }
        return id
    }

    private val _picks = MutableStateFlow<List<FinderPick>>(emptyList())
    /** What is ticked in the finder (also from the camera's result), see [FinderPicks]. */
    val picks: StateFlow<List<FinderPick>> = _picks.asStateFlow()

    fun togglePick(p: FinderPick) = _picks.update { FinderPicks.toggle(it, p) }

    /** Opens the finder: nothing ticked, a new search. */
    fun startFinder() {
        _message.value = null
        _picks.value = emptyList()
        scan()
    }

    /**
     * Adds [picks] to room [roomId] (null: a new one, [newName]) in one go, with one message at
     * the end. Calls [onAdded] with the room if at least one was added.
     */
    fun addPicks(roomId: String?, picks: List<FinderPick>, newName: String?, onAdded: (String) -> Unit) {
        if (picks.isEmpty() || _busy.value) return
        _busy.value = true
        _message.value = null
        viewModelScope.launch {
            try {
                // on a WLED's own access point: remember which one, to ask Android for it again
                val devices = picks.map { p -> RoomsEditor.NewDevice(p.host, p.info, p.usb, if (p.onAp) apLinkFor(p.host, p.info.mac) else null) }
                val target = roomId ?: UUID.randomUUID().toString().take(8)
                var added: RoomsEditor.Added? = null
                store.update { d -> RoomsEditor.addAll(d, target, newName, devices) { UUID.randomUUID().toString().take(8) }.also { added = it }.data }
                val a = added ?: return@launch
                val elsewhere = a.elsewhere.map { app.getString(R.string.msg_in_other_room, it.device.label, nameOf(it.room, a.data)) }
                if (elsewhere.isNotEmpty()) {
                    val n = a.names.size
                    val done = if (n > 0) app.resources.getQuantityString(R.plurals.msg_strips_added, n, n) else null
                    _message.value = RoomsMessage((listOfNotNull(done) + elsewhere).joinToString(" "), roomId = target)
                }
                _picks.value = emptyList()
                if (a.names.isNotEmpty()) onAdded(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = RoomsMessage(e.message ?: e.toString())
            } finally {
                _busy.value = false
            }
        }
    }

    /** "Kitchen", or "Room 2" for a room without a name. */
    private fun nameOf(room: Room, data: RoomsData): String =
        room.name?.takeIf { it.isNotBlank() } ?: app.getString(R.string.room_n, data.rooms.indexOfFirst { it.id == room.id } + 1)

    /**
     * Asks the address [host] typed into the finder: a WLED there is listed and ticked. One that
     * is saved in [roomId] gets this address instead; one of another room is reported.
     */
    fun lookUp(host: String, roomId: String?, onListed: () -> Unit = {}) {
        val h = host.trim()
        if (h.isEmpty() || _busy.value) return
        _busy.value = true
        _message.value = null
        viewModelScope.launch {
            val info = try {
                askInfo(h)
            } finally {
                _busy.value = false
            } ?: return@launch
            val data = store.data()
            val saved = data.savedAs(Mac.normalize(info.mac), h)
            when {
                saved == null -> {
                    val d = finder.put(h, info, FoundVia.MANUAL)
                    _finder.update { it.copy(found = finder.found.value) }
                    if (_picks.value.none { it.key == d.key }) togglePick(FinderPick.of(d))
                    onListed()
                }
                saved.first.id == roomId -> addDevice(roomId, h, info) { onListed() }
                else -> _message.value = RoomsMessage(app.getString(R.string.msg_in_other_room, saved.second.label, nameOf(saved.first, data)))
            }
        }
    }

    /** The info of the WLED at [h], or null after a message why there is none ("add anyway" if it did not answer). */
    private suspend fun askInfo(h: String): WledInfo? {
        val i = try {
            withTimeout(4_000) { clientFor(h).info() }
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            _message.value = RoomsMessage(app.getString(R.string.msg_cannot_reach, h, (e.message ?: e.toString()).removePrefix("Cannot reach $h: ")), retryHost = h)
            return null
        }
        if (WledFinder.isWled(i)) return i
        _message.value = RoomsMessage(app.getString(R.string.msg_not_wled, h))
        return null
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
     * Adds the WLED at [host] to room [roomId] (null: a new room is created first), with what it
     * says about itself; [info] null: "add anyway", also if it still does not answer.
     * Calls [onAdded] with the room id.
     */
    fun addDevice(roomId: String?, host: String, info: WledInfo? = null, newName: String? = null, onAdded: (String) -> Unit = {}) {
        val h = host.trim()
        if (h.isEmpty()) return
        viewModelScope.launch {
            _busy.value = true
            _message.value = null
            try {
                // it may answer by now
                val i = info ?: runCatching { withTimeout(4_000) { clientFor(h).info() } }.getOrNull()?.takeIf(WledFinder::isWled)
                // on a WLED's own access point: remember which one, to ask Android for it again
                val ap = if (WledAp.isApHost(h)) apLinkFor(h, i?.mac) else null
                val target = roomId ?: createRoom(newName)
                store.update { RoomsEditor.addDevice(it, target, h, i, newId = { UUID.randomUUID().toString().take(8) }, ap = ap) }
                _message.value = RoomsMessage(app.getString(R.string.msg_added, i?.name?.ifBlank { null } ?: h), isError = false)
                onAdded(target)
            } catch (e: RoomsEditor.DeviceInOtherRoom) {
                _message.value = RoomsMessage(app.getString(R.string.msg_in_other_room, e.device.label, nameOf(e.room, store.data())))
            } catch (e: Exception) {
                _message.value = RoomsMessage(e.message ?: e.toString())
            } finally {
                _busy.value = false
            }
        }
    }

    /**
     * Polls the devices of [roomId] while its page shows (until [unwatch]), without those of
     * [except]: the open room polls its devices itself. A WLED access
     * point that is there is held meanwhile ([WledApConnector.SETUP]) if one of them is on one.
     */
    fun watch(roomId: String, except: Set<String> = emptySet()) {
        watchJob?.cancel()
        _statuses.value = _statuses.value - except
        watchJob = viewModelScope.launch {
            while (isActive) {
                val r = store.room(roomId) ?: break
                val list = r.devices.filterNot { it.simulated || it.id in except }
                if (list.any { it.viaAp }) apConnector.hold(WledApConnector.SETUP) else apConnector.release(WledApConnector.SETUP)
                val saved = store.data()
                val answers = coroutineScope {
                    list.map { d -> async { d to runCatching { withTimeout(3_000) { WledDevices.create(app, d, taken = saved.macsExcept(d.id)).info() } } } }.awaitAll()
                }
                _statuses.value = answers.associate { (d, a) ->
                    val info = a.getOrNull()
                    d.id to DeviceStatus(
                        deviceId = d.id, label = d.label, host = d.address, online = info != null, info = info,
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
        apConnector.release(WledApConnector.SETUP)
    }

    /**
     * Blinks the WLED at [host] on its own (a short DDP stream), then hands it back: WLED returns
     * to its own effect after its realtime timeout.
     */
    fun blink(host: String, ledCount: Int, rgbw: Boolean) =
        blinkWith(host, ledCount, onAp = WledAp.isApHost(host)) { DdpOutput.udp(WledClient.parseHost(host).host, ledCount, rgbw = rgbw, route = apRoute(host)) }

    /**
     * Blinks the saved device [d] on its own: over the network, the USB cable, or a WLED's access
     * point (there only once the WLED at 4.3.2.1 turned out to be [d], see [WledDevices.create]).
     */
    fun blink(d: RoomDevice, ledCount: Int, rgbw: Boolean) {
        if (!d.usb && !d.viaAp) return blink(d.host, ledCount, rgbw)
        blinkWith(blinkKey(d), ledCount, onAp = d.viaAp) {
            val dev = WledDevices.create(app, d, taken = store.data().macsExcept(d.id))
            if (d.viaAp) withTimeout(3_000) { dev.info() }
            dev.openOutput(ledCount, rgbw)
        }
    }

    /** Blinks the WLED on the USB cable with [mac] (the finder's USB row). */
    fun blinkUsb(mac: String, ledCount: Int) =
        blinkWith(usbBlinkKey(mac), ledCount) { de.soerface.raumlicht.usb.UsbWledDevice(mac, UsbWled.get(app).hub).openOutput(ledCount) }

    /** [onAp]: the device is on a WLED access point, held while it blinks ([WledApConnector.BLINK]). */
    private fun blinkWith(key: String, ledCount: Int, onAp: Boolean = false, open: suspend () -> de.soerface.raumlicht.wled.LedOutput) {
        if (_blinking.value != null || ledCount <= 0) return
        _blinking.value = key
        if (onAp) apConnector.hold(WledApConnector.BLINK)
        val done = {
            _blinking.value = null
            if (onAp) apConnector.release(WledApConnector.BLINK)
        }
        viewModelScope.launch {
            val out = try {
                open()
            } catch (e: TimeoutCancellationException) {
                // a CancellationException too, but the WLED did not answer in time: say so
                _message.value = RoomsMessage(app.getString(R.string.msg_blink_failed, app.getString(R.string.msg_no_answer_in_time)))
                done()
                return@launch
            } catch (e: CancellationException) {
                done()
                throw e
            } catch (e: Exception) {
                val why = (e as? OtherDeviceException)?.let { app.getString(R.string.err_ap_other_device, it.name ?: it.mac ?: "?") }
                _message.value = RoomsMessage(app.getString(R.string.msg_blink_failed, why ?: e.message ?: e.toString()))
                done()
                return@launch
            }
            try {
                Blink.run(ledCount) { out.show(it) }
                delay(80)
            } catch (e: TimeoutCancellationException) {
                _message.value = RoomsMessage(app.getString(R.string.msg_blink_failed, app.getString(R.string.msg_no_answer_in_time)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = RoomsMessage(app.getString(R.string.msg_blink_failed, e.message ?: e.toString()))
            } finally {
                out.release()
                out.close()
                done()
            }
        }
    }

    // ---- USB ----

    private val usbWled = UsbWled.get(application)
    /** The USB serial devices plugged in, and the WLED on each. */
    val usbEntries: StateFlow<List<UsbEntry>> = usbWled.hub.entries
    val usbSupported: Boolean get() = usbWled.supported

    /**
     * Whether what was just plugged in is not one of the rooms' USB strips; waits a while for it to
     * answer (it may still boot). Without USB strips anything plugged in is new.
     */
    suspend fun newStripPluggedIn(): Boolean {
        val data = store.data()
        if (data.rooms.none { r -> r.devices.any { it.usb } }) return true
        return withTimeoutOrNull(PLUGGED_IN_MILLIS) { usbEntries.mapNotNull { UsbPlugged.isNew(it, data) }.first() } ?: false
    }

    /** Looks for plugged-in devices now (the finder does it every few seconds, in case a broadcast was missed). */
    fun usbRefresh() = usbWled.refresh()

    fun usbRequestPermission(key: String) = usbWled.requestPermission(key)

    fun usbRetry(key: String) = usbWled.hub.retry(key)

    /** The saved device that is the WLED on the USB cable ([info]) in [roomId] is reached over the cable from now on. */
    fun useUsb(roomId: String, info: WledInfo) {
        viewModelScope.launch {
            _message.value = null
            try {
                store.update { RoomsEditor.addUsbDevice(it, roomId, info) }
                _message.value = RoomsMessage(app.getString(R.string.msg_added_usb, info.name.ifBlank { "WLED" }), isError = false)
            } catch (e: RoomsEditor.DeviceInOtherRoom) {
                _message.value = RoomsMessage(app.getString(R.string.msg_in_other_room, e.device.label, nameOf(e.room, store.data())))
            } catch (e: Exception) {
                _message.value = RoomsMessage(e.message ?: e.toString())
            }
        }
    }

    /** The saved device [deviceId] is reached over the network at [host] again (the finder found it there). */
    fun useNetwork(deviceId: String, host: String) {
        viewModelScope.launch {
            // found on a WLED access point: remember which one, as when adding it there
            val ap = if (WledAp.isApHost(host)) apLinkFor(host, store.data().findDevice(deviceId)?.second?.knownMac) else null
            store.update { RoomsEditor.setConnection(it, deviceId, Connection.NETWORK, host, ap) }
            _message.value = RoomsMessage(app.getString(R.string.msg_now_network, host), isError = false)
        }
    }

    // ---- WLED access point ----

    private val apConnector = WledApConnector.get(application)
    /** The app's own request for a WLED access point. */
    val apState: StateFlow<WledApConnector.State> = apConnector.state
    /** Android can be asked for the AP (10+); before that it is joined in the settings. */
    val apSupported: Boolean get() = apConnector.supported
    private var apJob: Job? = null

    /**
     * Asks Android for a WLED access point ([ssid] as typed: empty is any "WLED…" AP, see
     * [WledAp.ssidMatch]; [password] unless [open]) and searches again once connected (the AP is
     * then one of the networks, and 4.3.2.1 is found there). Held until the finder closes.
     */
    fun apConnect(ssid: String, password: String, open: Boolean) {
        val match = WledAp.ssidMatch(ssid)
        apConnector.connect(WledApConnector.FINDER, match, if (open) null else password)
        apJob?.cancel()
        apJob = viewModelScope.launch {
            if (apConnector.awaitConnected(AP_WAIT_MILLIS)) {
                // Android may need a moment to give the network its address
                delay(500)
                scan()
            }
        }
    }

    /** Lets the AP go at once. */
    fun apDisconnect() {
        apJob?.cancel()
        apConnector.disconnect()
    }

    /** The finder shows: it keeps an AP it connected to (again after a rotation). */
    fun apHoldFinder() = apConnector.hold(WledApConnector.FINDER)

    /** The finder closed: the AP stays a little longer (the room may take it over), then goes. */
    fun apReleaseFinder() = apConnector.release(WledApConnector.FINDER)

    /** The route for [host]: bound to a WLED access point if it is on one ([WledAp.isApHost]), else none (default routing). */
    private fun apRoute(host: String, link: ApLink? = null): ApRoute? =
        if (WledAp.isApHost(host)) ApRoute(apConnector, link) else null

    /** A client for [host]: bound to the WLED access point if it is on one. */
    private fun clientFor(host: String): WledClient =
        apRoute(host)?.let { WledClient(host, WledClient.defaultHttpClient.routedThrough(it)) } ?: WledClient(host)

    /**
     * What to remember for the device at [host] on a WLED access point: the AP's name (WLED's
     * `/json/cfg`, else what Android says) and the password of the request that connected the
     * phone to it ([WledAp.credentials]: none for an AP joined in the settings, so a password
     * typed for another AP never ends up here); what the saved device with [mac] knew is kept
     * otherwise.
     */
    private suspend fun apLinkFor(host: String, mac: String?): ApLink {
        // the device answers through the own request's network if there is one (ApRoute)
        val creds = WledAp.credentials(apConnector.connectedRequest)
        val ssid = apConnector.connectedSsid
        val config = runCatching { withTimeout(3_000) { WledAp.parseApConfig(clientFor(host).config()) } }.getOrNull()
        val old = store.data().findByMac(mac)?.second?.ap
        return WledAp.linkFor(config, ssid, creds?.first, creds?.second, old)
    }

    /**
     * Whether the web page of [f] opens in the browser (4.3.2.x only while the phone's default
     * network is that WLED access point, [WledAp.webUiReachable]).
     */
    fun webUiReachable(f: FoundDevice): Boolean = !WledAp.isApHost(f.host) || onDefaultAp(f)

    /** Whether [f] can be added now: one on a WLED access point only while the phone is connected to it. */
    fun canPick(f: FoundDevice): Boolean =
        !WledAp.isApHost(f.host) || apConnector.state.value is WledApConnector.State.Connected || onDefaultAp(f)

    private fun onDefaultAp(f: FoundDevice): Boolean =
        WledAp.webUiReachable(f.host, f.network, apConnector.defaultApHandle())

    // ---- finder ----

    /**
     * Searches every network the phone is on (Wi-Fi, Ethernet, VPN, own hotspot / tethering;
     * never mobile data, see [ScanPlan.targets]): mDNS and a sweep of each, all at once. A
     * network larger than a /22 is swept only around the own address; [scanMore] adds more.
     */
    fun scan() {
        scanJob?.cancel()
        finder.reset()
        moreDone.clear()
        val snapshot = LocalNetworkInfo.snapshot(getApplication())
        targets = ScanPlan.targets(snapshot.networks, snapshot.interfaces)
        others = ScanPlan.others(snapshot.networks, snapshot.interfaces)
        defaultLocal = ScanPlan.defaultIsLocal(ScanPlan.live(snapshot.networks, snapshot.interfaces), snapshot.default)
        val t = targets
        val local = defaultLocal
        finder.nodeFilter = { ScanPlan.mayProbe(it, t, local) }
        // two networks with the same addresses are both swept, each bound to its network
        val sweeps = targets.map { it to it.autoHosts() }.filter { it.second.isNotEmpty() }.map { (t, h) ->
            Sweep(NetworkProgress(t.key, t.kind, t.cidr.toString(), h.size, of = if (t.partial) t.hostCount() else null, network = t.key), h, t.handle, t.localAddresses)
        }
        _finder.value = FinderState(
            scanning = true,
            networks = sweeps.map { it.progress },
            vpnHints = ScanPlan.vpnHints(snapshot.networks, snapshot.interfaces, targets),
            wledAp = targets.any { it.kind == NetKind.WLED_AP },
            error = when {
                targets.isNotEmpty() -> null
                ScanPlan.localWithoutIpv4(snapshot.networks, snapshot.interfaces, targets) -> app.getString(R.string.finder_no_ipv4)
                else -> app.getString(R.string.finder_no_wifi)
            },
        )
        de.soerface.raumlicht.diag.AppLog.i(
            "finder",
            "search: " + targets.joinToString { "${it.kind} ${it.cidr}${if (it.partial) " (part)" else ""}" }.ifEmpty { "nothing to sweep (${ScanPlan.describe(snapshot.networks, snapshot.interfaces)})" } +
                ScanPlan.vpnHints(snapshot.networks, snapshot.interfaces, targets).let { if (it.isEmpty()) "" else "; hints: $it" },
        )
        run(sweeps, mdnsOn = targets.mapNotNull { it.handle }.toSet())
    }

    /** Sweeps the rest of the network [id] of the last [scan] (up to [ScanPlan.MORE_LIMIT] addresses). */
    fun scanMore(id: String) {
        val t = targets.firstOrNull { it.key == id } ?: return
        moreDone += id
        val hosts = t.moreHosts()
        start(Sweep(NetworkProgress("more ${t.key}", t.kind, t.cidr.toString(), hosts.size, of = t.hostCount(), network = t.key), hosts, t.handle, t.localAddresses))
    }

    /** Sweeps the range typed in [text]; returns why not if it cannot be read or is too large. */
    fun scanRange(text: String): RangeInput.Result {
        val r = RangeInput.parse(text)
        if (r is RangeInput.Ok) {
            val handle = when (val route = ScanPlan.routeFor(r.first, targets, defaultLocal)) {
                ScanPlan.Route.Default -> null
                is ScanPlan.Route.Bound -> route.handle
                // only mobile data: never
                ScanPlan.Route.None -> return RangeInput.NoNetwork
            }
            val target = handle?.let { h -> targets.firstOrNull { it.handle == h && r.first in it.cidr } ?: targets.firstOrNull { it.handle == h } }
            start(Sweep(NetworkProgress("range ${customCount++} $r", NetKind.CUSTOM, r.toString(), r.size.toInt(), network = target?.key), r.hosts(), handle, target?.localAddresses.orEmpty()))
        }
        return r
    }

    /** Adds [sweep] to the current search (found devices stay; addresses already asked are not asked again). */
    private fun start(sweep: Sweep) {
        scanJob?.cancel()
        _finder.update { st -> st.copy(scanning = true, more = emptyList(), networks = st.networks + sweep.progress) }
        run(listOf(sweep), mdnsOn = null)
    }

    /** [local]: the phone's addresses on the network, to check where the default routing sends it. */
    private class Sweep(val progress: NetworkProgress, val hosts: List<Long>, val handle: Long?, val local: List<String>)

    /** Runs [sweeps] (and mDNS, on the default network and the networks [mdnsOn], if not null). */
    private fun run(sweeps: List<Sweep>, mdnsOn: Set<Long>?) {
        scanJob = viewModelScope.launch {
            val collect = launch {
                finder.found.collect { list -> _finder.update { it.copy(found = list) } }
            }
            val progress = launch {
                finder.progress.collect { m ->
                    _finder.update { st -> st.copy(networks = st.networks.map { n -> m[n.id]?.let { n.copy(probed = it) } ?: n }) }
                }
            }
            val mdns = mdnsOn?.let { handles ->
                launch {
                    val browsers = listOf(MdnsBrowser(getApplication())) +
                        if (Build.VERSION.SDK_INT >= 34) LocalNetworkInfo.networks(getApplication(), handles).map { MdnsBrowser(getApplication(), it) } else emptyList()
                    withTimeoutOrNull(MDNS_MILLIS) {
                        browsers.map { b ->
                            launch {
                                b.hosts().collect { h ->
                                    _finder.update { it.copy(mdnsHits = it.mdnsHits + 1) }
                                    launch { finder.offer(h, FoundVia.MDNS) }
                                }
                            }
                        }.joinAll()
                    }
                }
            }
            withContext(Dispatchers.IO) {
                val base = probe
                val parts = ArrayList<SweepPart>()
                val blocked = HashMap<String, RouteWarning>()
                for (sw in sweeps) {
                    // bound to its network if Android lets the app; else see where the default routing goes
                    val network = LocalNetworkInfo.bindable(getApplication(), sw.handle)
                    val source = if (network == null) sw.hosts.firstOrNull()?.let { LocalNetworkInfo.sourceAddressFor(Ipv4.format(it)) } else null
                    when (val reach = ScanPlan.reach(sw.local, network != null, source, targets, others)) {
                        is ScanPlan.Reach.Elsewhere -> blocked[sw.progress.id] = RouteWarning(reach.via, reach.range)
                        else -> parts += SweepPart(sw.progress.id, sw.hosts.map(Ipv4::format), LocalNetworkInfo.probeFor(network, base), sw.progress.network)
                    }
                }
                if (blocked.isNotEmpty()) {
                    _finder.update { st -> st.copy(networks = st.networks.map { n -> blocked[n.id]?.let { n.copy(blockedBy = it) } ?: n }) }
                }
                finder.sweepParts(parts)
            }
            if (mdns != null) {
                // give mDNS a moment longer if the sweep was quick
                withTimeoutOrNull(1_500) { mdns.join() }
                mdns.cancel()
            }
            // saved devices whose address changed (DHCP): update by MAC
            val byMac = finder.found.value.mapNotNull { d -> d.mac?.let { it to d.host } }.filter { WledFinder.isIpv4(it.second) }.toMap()
            // devices on a WLED access point: which one (asked only for saved devices)
            val apByMac = byMac.filter { (mac, host) -> WledAp.isApHost(host) && store.data().findByMac(mac) != null }
                .mapValues { (mac, host) -> apLinkFor(host, mac) }
            if (byMac.isNotEmpty()) store.update { RoomsEditor.applyDiscovered(it, byMac, apByMac) }
            collect.cancel()
            progress.cancel()
            val warnings = withContext(Dispatchers.IO) { routeWarnings(finder.found.value) }
            de.soerface.raumlicht.diag.AppLog.i(
                "finder",
                "done: ${finder.found.value.size} found" + finder.found.value.joinToString("") { d ->
                    "\n${d.info.name} ${d.host} MAC ${d.mac ?: "?"} via ${d.via} on ${d.network ?: "default"}${warnings[d.key]?.let { " (routed elsewhere: $it)" } ?: ""}"
                },
            )
            _finder.update { st ->
                st.copy(
                    scanning = false,
                    found = finder.found.value,
                    networks = st.networks.map { n -> finder.progress.value[n.id]?.let { n.copy(probed = it) } ?: n },
                    more = moreOptions(),
                    routeWarnings = warnings,
                )
            }
        }
    }

    /**
     * Found devices that blinking and streaming (default routing, no binding) would reach through
     * another network than the one they were found on: with the same addresses on two networks
     * that may be a different device.
     */
    private fun routeWarnings(found: List<FoundDevice>): Map<String, RouteWarning> = found.mapNotNull { d ->
        val t = targets.firstOrNull { it.key == d.network } ?: return@mapNotNull null
        if (!WledFinder.isIpv4(d.host)) return@mapNotNull null
        val source = LocalNetworkInfo.sourceAddressFor(d.host)
        if (!ScanPlan.routedElsewhere(source, t)) return@mapNotNull null
        val other = targets.firstOrNull { source in it.localAddresses && it.key != t.key }
        d.key to RouteWarning(other?.kind, other?.cidr?.toString())
    }.toMap()

    /** Networks of the last [scan] that were swept only in part and not extended yet. */
    private fun moreOptions(): List<MoreOption> = targets.filter { it.partial && it.key !in moreDone }.map { t ->
        MoreOption(t.key, t.kind, t.cidr.toString(), (minOf(t.hostCount(), ScanPlan.MORE_LIMIT.toLong()) - ScanPlan.AUTO_LIMIT).toInt())
    }

    fun stopScan() {
        scanJob?.cancel()
        _finder.update { it.copy(scanning = false, more = moreOptions()) }
    }

    /**
     * The saved device that is [found] (same MAC; else one without a MAC at the same host), with
     * its room: see [RoomsData.savedAs].
     */
    fun savedAs(data: RoomsData?, found: FoundDevice): Pair<Room, RoomDevice>? = data?.savedAs(found.mac, found.host)

    override fun onCleared() {
        apJob?.cancel()
        apConnector.release(WledApConnector.FINDER)
        apConnector.release(WledApConnector.SETUP)
        apConnector.release(WledApConnector.BLINK)
        scanJob?.cancel()
        watchJob?.cancel()
    }

    companion object {
        const val MDNS_MILLIS = 8_000L

        /** How long a WLED that was plugged in may take to boot and answer. */
        const val PLUGGED_IN_MILLIS = 10_000L

        /** How long the finder waits for Android's AP dialog and the connection. */
        const val AP_WAIT_MILLIS = 120_000L

        /** What [blinking] holds while device [d] blinks on its own. */
        fun blinkKey(d: RoomDevice): String = if (d.usb) usbBlinkKey(d.mac ?: d.id) else d.host

        fun usbBlinkKey(mac: String): String = "usb:$mac"
    }
}
