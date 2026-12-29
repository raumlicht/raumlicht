package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.wled.WledInfo
import kotlinx.serialization.Serializable

/** How the app reaches a device. Rooms saved before USB existed have no field: [NETWORK]. */
@Serializable
enum class Connection {
    /** Wi-Fi / LAN: JSON API over HTTP, LEDs over DDP (UDP). */
    NETWORK,

    /** A USB cable at the phone: JSON API and Adalight over serial (identified by its MAC). */
    USB,
}

/**
 * The WLED's own access point the device was reached on (see [de.soerface.raumlicht.discovery.WledAp]):
 * the app asks Android for this network again when the room is opened.
 *
 * @property ssid the AP's name, null if not known (then any AP whose name starts with "WLED")
 * @property password the AP's password, null if not known (then WLED's default "wled1234")
 * @property open the AP has no password
 * @property bssid the AP's BSSID (lowercase `aa:bb:…`) where this device's MAC was confirmed,
 *   if Android told it (not without the location permission on most versions): requests for
 *   this device ask for that AP, not just any one with its name. Not the device's MAC (on an
 *   ESP32 they differ).
 */
@Serializable
data class ApLink(
    val ssid: String? = null,
    val password: String? = null,
    val open: Boolean = false,
    val bssid: String? = null,
)

/**
 * A saved WLED device. It belongs to exactly one [Room] (it is stored inside it).
 *
 * @property id stable id: the MAC address (12 lowercase hex digits) when known, else a generated
 *   one; a device added by IP gets its MAC on the first answer and keeps its id.
 * @property host IP address or host name; updated when the finder sees the same MAC elsewhere.
 * @property ledCount last known LED count (from `/json/info`), so the room's LED addressing
 *   stays the same while the device is offline.
 * @property rgbw the strip has a white channel: frames are sent as DDP RGBW (4 bytes per LED).
 * @property connection network or USB cable; a USB device has its MAC as [id] and [USB_HOST] as
 *   host when added over USB (a device switched to USB keeps its network host, unused meanwhile).
 * @property ap reached on the WLED's own access point (its [host] is then 4.3.2.1), null on a
 *   normal network.
 */
@Serializable
data class RoomDevice(
    val id: String,
    val host: String,
    val name: String? = null,
    val mac: String? = null,
    val ledCount: Int = 0,
    val rgbw: Boolean = false,
    /** WLED's own name of the device (`/json/info` name), shown when [name] is not set. */
    val wledName: String? = null,
    /** In-app simulated device (demo rooms only, never saved). */
    val simulated: Boolean = false,
    val connection: Connection = Connection.NETWORK,
    val ap: ApLink? = null,
) {
    val usb: Boolean get() = connection == Connection.USB

    /**
     * Reached on a WLED access point: its sockets are bound to that Wi-Fi (never the default
     * routing, which would send 4.3.2.1 out to the internet).
     */
    val viaAp: Boolean get() = !usb && !simulated && (ap != null || de.soerface.raumlicht.discovery.WledAp.isApHost(host))

    /**
     * Its MAC as far as known: the one it reported, or its id if that is a MAC (devices added with
     * one have it as their id). The device's identity: see [Mac.match].
     */
    val knownMac: String? get() = mac ?: id.takeIf { Mac.normalize(it) == it }

    /** What to call the device in the UI. */
    val label: String get() = name?.takeIf { it.isNotBlank() } ?: wledName?.takeIf { it.isNotBlank() } ?: address

    /** Where it is, as shown: its host, or "USB". */
    val address: String get() = if (usb) USB_HOST else host

    /** Channels per LED in the DDP stream. */
    val channels: Int get() = if (rgbw) 4 else 3

    companion object {
        /** The host of a USB device (shown as such; never used as an address). */
        const val USB_HOST = "USB"
    }
}

/**
 * A room (setup): several WLED devices used together, with one shared LED map (the room's LEDs
 * are addressed by a global index over its devices in list order, see [RoomAddressing]).
 *
 * @property storageKey key of the room's map and paint files. A room migrated from the
 *   single-device app keeps the old device key (its host), so its files are used as they are.
 */
@Serializable
data class Room(
    val id: String,
    val name: String? = null,
    val devices: List<RoomDevice> = emptyList(),
    val storageKey: String = "room-$id",
    /** Built-in demo room with simulated devices (never saved). */
    val demo: Boolean = false,
) {
    fun label(index: Int = 0): String = name?.takeIf { it.isNotBlank() } ?: if (demo) "Demo room" else "Room ${index + 1}"

    val ledCount: Int get() = devices.sumOf { it.ledCount }

    val addressing: RoomAddressing get() = RoomAddressing.of(devices)

    fun device(id: String): RoomDevice? = devices.firstOrNull { it.id == id }
}

/** All saved rooms and which one was used last. */
@Serializable
data class RoomsData(
    val rooms: List<Room> = emptyList(),
    val currentRoomId: String? = null,
    val version: Int = 1,
) {
    fun room(id: String?): Room? = rooms.firstOrNull { it.id == id }

    /** The room that holds the device [deviceId], with the device. */
    fun findDevice(deviceId: String): Pair<Room, RoomDevice>? =
        rooms.firstNotNullOfOrNull { r -> r.device(deviceId)?.let { r to it } }

    /** The room that holds a device with [mac] (any form), with the device. */
    fun findByMac(mac: String?): Pair<Room, RoomDevice>? {
        val m = Mac.normalize(mac) ?: return null
        return rooms.firstNotNullOfOrNull { r -> r.devices.firstOrNull { it.mac == m || it.id == m }?.let { r to it } }
    }

    /** The MACs of all saved devices but [deviceId]: a WLED reporting one of them is that other device. */
    fun macsExcept(deviceId: String): Set<String> =
        rooms.flatMap { it.devices }.filter { it.id != deviceId }.mapNotNullTo(HashSet()) { it.knownMac }

    /**
     * The saved device a WLED found at [host] reporting [mac] is: the one with that MAC, else
     * (it reports none, or it is not saved) one without a known MAC at the same host. So a WLED
     * at 4.3.2.1 (every WLED's own access point) is the saved device with its MAC, not whichever
     * saved device has that address.
     */
    fun savedAs(mac: String?, host: String): Pair<Room, RoomDevice>? {
        findByMac(mac)?.let { return it }
        // a MAC of another saved device was handled above; a device that knows its MAC is another one
        return rooms.firstNotNullOfOrNull { r -> r.devices.firstOrNull { it.knownMac == null && it.host == host }?.let { r to it } }
    }
}

/** MAC address handling: WLED reports it as 12 hex digits without separators ("a8032a1b2c3d"). */
object Mac {
    /** 12 lowercase hex digits, or null if [mac] is not a usable MAC (empty, all zero). */
    fun normalize(mac: String?): String? {
        val hex = mac?.lowercase()?.filter { it in '0'..'9' || it in 'a'..'f' } ?: return null
        if (hex.length != 12 || hex.all { it == '0' }) return null
        return hex
    }

    /** "a8:03:2a:1b:2c:3d" */
    fun pretty(mac: String): String = mac.chunked(2).joinToString(":")

    /** Whether a WLED that answered is the saved device: see [match]. */
    enum class Match {
        /** It reports the saved device's MAC. */
        SAME,

        /** Cannot tell (the saved device has no MAC yet, or the WLED reports none): taken as that device. */
        UNKNOWN,

        /** It reports another MAC, or (the saved one having none) the MAC of another saved device. */
        OTHER,
    }

    /**
     * Whether the WLED that answered, reporting [reported], is the saved device whose MAC is
     * [saved] (null: not known yet). [taken]: the MACs of the other saved devices
     * ([RoomsData.macsExcept]). Devices are told apart by their MAC everywhere ([RoomsData.findByMac]);
     * this is the same rule for a device reached at an address another WLED may have too
     * (4.3.2.1 on every WLED's own access point).
     */
    fun match(saved: String?, reported: String?, taken: Set<String> = emptySet()): Match {
        val s = normalize(saved)
        val r = normalize(reported) ?: return Match.UNKNOWN
        return when {
            s != null -> if (r == s) Match.SAME else Match.OTHER
            r in taken -> Match.OTHER
            else -> Match.UNKNOWN
        }
    }
}

/**
 * Edits of [RoomsData]. Pure functions, so the rules (one room per device, de-duplication by MAC,
 * IP updates) are unit-tested without Android.
 */
object RoomsEditor {
    class DeviceInOtherRoom(val room: Room, val device: RoomDevice) :
        IllegalStateException("\"${device.label}\" is already in ${room.name?.takeIf { it.isNotBlank() } ?: "another room"}")

    fun createRoom(data: RoomsData, id: String, name: String?): RoomsData =
        data.copy(rooms = data.rooms + Room(id = id, name = name?.trim()?.ifEmpty { null }))

    fun renameRoom(data: RoomsData, roomId: String, name: String?): RoomsData =
        updateRoom(data, roomId) { it.copy(name = name?.trim()?.ifEmpty { null }) }

    fun deleteRoom(data: RoomsData, roomId: String): RoomsData = data.copy(
        rooms = data.rooms.filterNot { it.id == roomId },
        currentRoomId = data.currentRoomId.takeIf { it != roomId },
    )

    fun select(data: RoomsData, roomId: String?): RoomsData = data.copy(currentRoomId = roomId)

    /**
     * Adds a device to [roomId]. A device is identified by its MAC: if one with the same MAC is
     * already in this room, its host and info are updated instead; if it is in another room,
     * [DeviceInOtherRoom] is thrown (a device belongs to exactly one room). Without a MAC, a
     * device with the same host in this room is updated.
     *
     * @param newId id for a device without a MAC.
     */
    fun addDevice(
        data: RoomsData,
        roomId: String,
        host: String,
        info: WledInfo?,
        newId: () -> String,
        name: String? = null,
        /** The WLED access point it was reached on, null on a normal network. */
        ap: ApLink? = null,
    ): RoomsData {
        val room = data.room(roomId) ?: throw IllegalArgumentException("No room $roomId")
        val mac = Mac.normalize(info?.mac)
        val h = host.trim()
        val existing = data.findByMac(mac)
        if (existing != null && existing.first.id != roomId) throw DeviceInOtherRoom(existing.first, existing.second)
        val same = existing?.second ?: room.devices.firstOrNull { mac == null && it.host.equals(h, ignoreCase = true) }
        if (same != null) {
            return updateDevice(data, same.id) { d ->
                // added by its address: reached over the network (again)
                d.copy(host = h, name = name?.trim()?.ifEmpty { null } ?: d.name, connection = Connection.NETWORK, ap = ap).withInfo(info)
            }
        }
        val device = RoomDevice(
            id = mac ?: newId(),
            host = h,
            name = name?.trim()?.ifEmpty { null },
            ap = ap,
        ).withInfo(info)
        return updateRoom(data, roomId) { it.copy(devices = it.devices + device) }
    }

    /**
     * Adds the WLED on the USB cable ([info] from its serial JSON API) to [roomId]. Its MAC is its
     * identity: if it is already in this room (also as a network device), it is switched to USB;
     * in another room, [DeviceInOtherRoom] is thrown.
     */
    fun addUsbDevice(data: RoomsData, roomId: String, info: WledInfo, name: String? = null): RoomsData {
        val room = data.room(roomId) ?: throw IllegalArgumentException("No room $roomId")
        val mac = Mac.normalize(info.mac) ?: throw IllegalArgumentException("WLED on USB reports no MAC")
        val existing = data.findByMac(mac)
        if (existing != null && existing.first.id != room.id) throw DeviceInOtherRoom(existing.first, existing.second)
        if (existing != null) {
            return updateDevice(data, existing.second.id) { d ->
                d.copy(connection = Connection.USB, name = name?.trim()?.ifEmpty { null } ?: d.name).withInfo(info)
            }
        }
        val device = RoomDevice(id = mac, host = RoomDevice.USB_HOST, name = name?.trim()?.ifEmpty { null }, connection = Connection.USB).withInfo(info)
        return updateRoom(data, roomId) { it.copy(devices = it.devices + device) }
    }

    /** A device to add with [addAll]: on the network at [host] (on a WLED access point: [ap]), or on the [usb] cable. */
    class NewDevice(val host: String, val info: WledInfo, val usb: Boolean = false, val ap: ApLink? = null)

    /** What [addAll] did: [names] were added; [elsewhere] belong to other rooms and stay there. */
    class Added(val data: RoomsData, val names: List<String>, val elsewhere: List<DeviceInOtherRoom>)

    /**
     * Adds [devices] in this order (it is the order of their LEDs) to room [roomId], which is
     * created once as [newName] if there is none. A device of another room is left there and
     * reported; if nothing is left to add, nothing changes (no empty room either).
     */
    fun addAll(data: RoomsData, roomId: String, newName: String?, devices: List<NewDevice>, newId: () -> String): Added {
        var d = if (data.room(roomId) != null) data else createRoom(data, roomId, newName)
        val names = ArrayList<String>()
        val elsewhere = ArrayList<DeviceInOtherRoom>()
        for (n in devices) try {
            d = if (n.usb) addUsbDevice(d, roomId, n.info) else addDevice(d, roomId, n.host, n.info, newId, ap = n.ap)
            names += n.info.name.ifBlank { n.host }
        } catch (e: DeviceInOtherRoom) {
            elsewhere += e
        }
        return Added(if (names.isEmpty()) data else d, names, elsewhere)
    }

    /**
     * Device [deviceId] is reached the other way from now on: over the network at [host], or over
     * USB (it needs a MAC for that). Its place in the room, map and painting stay. Over the
     * network it keeps (or gets, [ap]) a WLED access point only if [host] is on one: a saved AP
     * with a normal address would bind its sockets to an AP it is not on.
     */
    fun setConnection(data: RoomsData, deviceId: String, connection: Connection, host: String? = null, ap: ApLink? = null): RoomsData =
        updateDevice(data, deviceId) { d ->
            when (connection) {
                Connection.USB -> {
                    require(d.mac != null || Mac.normalize(d.id) != null) { "\"${d.label}\" has no MAC: it cannot be told apart on USB" }
                    d.copy(connection = Connection.USB)
                }
                Connection.NETWORK -> {
                    val h = host?.trim()?.ifEmpty { null } ?: d.host
                    d.copy(connection = Connection.NETWORK, host = h, ap = if (de.soerface.raumlicht.discovery.WledAp.isApHost(h)) ap ?: d.ap else null)
                }
            }
        }

    fun renameDevice(data: RoomsData, deviceId: String, name: String?): RoomsData =
        updateDevice(data, deviceId) { it.copy(name = name?.trim()?.ifEmpty { null }) }

    fun removeDevice(data: RoomsData, deviceId: String): RoomsData =
        data.copy(rooms = data.rooms.map { r -> r.copy(devices = r.devices.filterNot { it.id == deviceId }) })

    /** Moves [deviceId] one place up (-1) or down (+1) in its room (changes the LED addressing). */
    fun moveDevice(data: RoomsData, deviceId: String, by: Int): RoomsData {
        val (room, _) = data.findDevice(deviceId) ?: return data
        val list = room.devices.toMutableList()
        val i = list.indexOfFirst { it.id == deviceId }
        val j = (i + by).coerceIn(0, list.size - 1)
        if (i == j) return data
        list.add(j, list.removeAt(i))
        return updateRoom(data, room.id) { it.copy(devices = list) }
    }

    /**
     * The device answered `/json/info` with [info]: remember its MAC, LED count, colour channels
     * and WLED name. Returns [data] itself if nothing changed (so callers can skip saving), and
     * for a device on a WLED access point ([RoomDevice.viaAp]) when the answer came from another
     * WLED ([Mac.match]: another MAC, a different WLED's access point at 4.3.2.1): its LED count
     * or name must not end up with this device. On a normal network the address is the device
     * (an ESP swapped at the same address takes its place), as it always was.
     */
    fun updateFromInfo(data: RoomsData, deviceId: String, info: WledInfo): RoomsData {
        val (_, d) = data.findDevice(deviceId) ?: return data
        if (d.viaAp && Mac.match(d.knownMac, info.mac, data.macsExcept(deviceId)) == Mac.Match.OTHER) return data
        val updated = d.withInfo(info)
        if (updated == d) return data
        return updateDevice(data, deviceId) { updated }
    }

    /**
     * Device [deviceId] confirmed its MAC on a WLED access point with [bssid] (as Android
     * reported it): remembered in its [ApLink], so later requests ask for that AP. Returns [data]
     * itself if there is nothing to store (BSSID unknown or redacted, already stored, not on an AP).
     */
    fun setApBssid(data: RoomsData, deviceId: String, bssid: String?): RoomsData {
        val (_, d) = data.findDevice(deviceId) ?: return data
        if (!d.viaAp) return data
        val link = de.soerface.raumlicht.discovery.WledAp.withBssid(d.ap, bssid) ?: return data
        return updateDevice(data, deviceId) { it.copy(ap = link) }
    }

    /**
     * The finder saw devices (MAC to host): saved devices with one of these MACs whose host
     * differs get the new address (a DHCP change). A device seen on a WLED access point
     * ([apByMac], its host 4.3.2.1) remembers that AP (what it knew is kept unless the AP says
     * otherwise); one seen on a normal network forgets its AP. A device saved with an address on
     * a normal network keeps it when seen on an AP (a WLED may have both: a search on its AP must
     * not move it off the home network; the finder offers to switch, see
     * [RoomsViewModel.useNetwork][de.soerface.raumlicht.ui.rooms.RoomsViewModel.useNetwork]).
     * Returns [data] itself if nothing changed.
     */
    fun applyDiscovered(data: RoomsData, hostsByMac: Map<String, String>, apByMac: Map<String, ApLink> = emptyMap()): RoomsData {
        var changed = false
        val rooms = data.rooms.map { r ->
            r.copy(devices = r.devices.map { d ->
                val mac = d.knownMac
                val host = mac?.let { hostsByMac[it] }
                if (host == null || d.simulated || d.usb) return@map d
                if (!d.viaAp && de.soerface.raumlicht.discovery.WledAp.isApHost(host)) return@map d
                val seen = apByMac[mac]
                val ap = seen?.let { n ->
                    val ssid = n.ssid ?: d.ap?.ssid
                    // the AP where the device was confirmed stays known while its name does not change
                    ApLink(ssid, if (n.open) null else n.password ?: d.ap?.password, n.open, d.ap?.bssid?.takeIf { ssid == d.ap.ssid })
                }
                val updated = d.copy(host = if (host.equals(d.host, ignoreCase = true)) d.host else host, ap = ap)
                if (updated != d) changed = true
                updated
            })
        }
        return if (changed) data.copy(rooms = rooms) else data
    }

    private fun RoomDevice.withInfo(info: WledInfo?): RoomDevice {
        if (info == null) return this
        return copy(
            mac = Mac.normalize(info.mac) ?: mac,
            ledCount = info.leds.count.takeIf { it > 0 } ?: ledCount,
            rgbw = info.leds.rgbw,
            wledName = info.name.takeIf { it.isNotBlank() } ?: wledName,
        )
    }

    private fun updateRoom(data: RoomsData, roomId: String, f: (Room) -> Room): RoomsData =
        data.copy(rooms = data.rooms.map { if (it.id == roomId) f(it) else it })

    private fun updateDevice(data: RoomsData, deviceId: String, f: (RoomDevice) -> RoomDevice): RoomsData =
        data.copy(rooms = data.rooms.map { r -> r.copy(devices = r.devices.map { if (it.id == deviceId) f(it) else it }) })
}

/**
 * Migration from the single-device app (one host in the settings, maps and paint keyed by that
 * host): the host becomes the only device of a first room whose storage key is the host, so the
 * existing map, photo, 3D map and paint files are used as they are.
 */
object RoomsMigration {
    const val FIRST_ROOM_ID = "1"

    fun fromLegacyHost(host: String?): RoomsData {
        val h = host?.trim().orEmpty()
        if (h.isEmpty()) return RoomsData()
        val room = Room(
            id = FIRST_ROOM_ID,
            name = null,
            devices = listOf(RoomDevice(id = "host-$h", host = h)),
            storageKey = h,
        )
        return RoomsData(rooms = listOf(room), currentRoomId = room.id)
    }
}
