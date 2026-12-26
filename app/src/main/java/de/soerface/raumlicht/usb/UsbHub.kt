package de.soerface.raumlicht.usb

import de.soerface.raumlicht.rooms.Mac
import de.soerface.raumlicht.wled.WledInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is known about a USB serial device that is plugged in. */
sealed interface UsbState {
    /** Android has not allowed the app to open it yet. */
    data object NoPermission : UsbState

    /** Looking for WLED on it ([step]: the last thing done). */
    data class Detecting(val step: String? = null) : UsbState

    data class Ready(val info: WledInfo, val baud: Int, val version: String?, val nativeUsb: Boolean) : UsbState {
        val mac: String? get() = Mac.normalize(info.mac)
    }

    /** No WLED found, or it cannot be opened: [message] says why, [steps] what was tried. */
    data class Failed(val message: String, val steps: List<String> = emptyList()) : UsbState
}

/** A USB serial device that is plugged in. [key]: Android's device name; [chip]: e.g. "CH340". */
data class UsbEntry(val key: String, val chip: String, val state: UsbState) {
    val mac: String? get() = (state as? UsbState.Ready)?.mac
}

/**
 * The USB serial devices that are plugged in and the WLED on each: one [SerialWledLink] per
 * device, shared by the finder and the rooms (a port can only be opened once). The Android glue
 * ([UsbWled]) reports what is plugged in ([attached], [detached]); everything else is here and
 * unit-tested.
 *
 * A link that is lost while the device stays plugged in (WLED restarted, too many unanswered
 * requests) is found again on its own, after [reconnectMillis].
 */
class UsbHub(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val newLink: (SerialPort) -> SerialWledLink = { SerialWledLink(it) },
    private val reconnectMillis: Long = 2_000,
    private val bootMillis: Long = 6_000,
) {
    private class Slot(val key: String, val chip: String, var open: () -> SerialPort, var link: SerialWledLink? = null, var job: Job? = null, var everReady: Boolean = false)

    private val slots = LinkedHashMap<String, Slot>()
    private val _entries = MutableStateFlow<List<UsbEntry>>(emptyList())
    val entries: StateFlow<List<UsbEntry>> = _entries.asStateFlow()

    private fun set(key: String, state: UsbState) {
        de.soerface.raumlicht.diag.AppLog.i("usb", "$key: " + when (state) {
            is UsbState.Ready -> "ready, ${state.info.name}, ${state.info.leds.count} LEDs, MAC ${state.mac}, ${if (state.nativeUsb) "native USB" else "${state.baud} baud"}, WLED ${state.version}"
            is UsbState.Failed -> "failed: ${state.message} (${state.steps.joinToString(" / ")})"
            else -> state.toString()
        })
        _entries.update { list ->
            val i = list.indexOfFirst { it.key == key }
            if (i < 0) list else list.toMutableList().also { it[i] = it[i].copy(state = state) }
        }
    }

    /**
     * Device [key] is plugged in (again called for every device on each refresh: no-op if it is
     * known). Without [permission] it waits for [permissionGranted].
     */
    fun attached(key: String, chip: String, permission: Boolean, open: () -> SerialPort) {
        synchronized(slots) {
            val known = slots[key]
            if (known != null) {
                known.open = open
                if (permission && _entries.value.firstOrNull { it.key == key }?.state == UsbState.NoPermission) connect(known)
                return
            }
            val slot = Slot(key, chip, open)
            slots[key] = slot
            _entries.update { it + UsbEntry(key, chip, if (permission) UsbState.Detecting() else UsbState.NoPermission) }
            if (permission) connect(slot)
        }
    }

    fun permissionGranted(key: String) {
        synchronized(slots) { slots[key]?.let { connect(it) } }
    }

    fun permissionDenied(key: String) {
        set(key, UsbState.NoPermission)
    }

    /** Device [key] was unplugged. */
    fun detached(key: String) {
        val slot = synchronized(slots) { slots.remove(key) } ?: return
        slot.job?.cancel()
        slot.link?.close()
        _entries.update { list -> list.filterNot { it.key == key } }
    }

    /** Every device not in [present] was unplugged. */
    fun retain(present: Set<String>) {
        synchronized(slots) { slots.keys.filter { it !in present } }.forEach(::detached)
    }

    /** Looks for WLED on [key] again (the "Try again" of the finder). */
    fun retry(key: String) {
        synchronized(slots) { slots[key]?.let { connect(it) } }
    }

    private fun connect(slot: Slot) {
        slot.job?.cancel()
        set(slot.key, UsbState.Detecting())
        slot.job = scope.launch(io) {
            var attempt = 0
            while (true) {
                try {
                    val link = slot.link?.takeIf { it.phase != SerialWledLink.Phase.CLOSED }
                        ?: newLink(slot.open()).also { slot.link = it }
                    val info = link.connect(bootMillis)
                    slot.everReady = true
                    set(slot.key, UsbState.Ready(info, link.baud, link.version, !link.port.hasBaudRate))
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val link = slot.link
                    val msg = (e.message ?: e.toString()).let { if (it.startsWith("USB:")) it else "USB: $it" }
                    set(slot.key, UsbState.Failed(msg, link?.steps.orEmpty()))
                    // the port itself failed (cable, permission): open it anew next time
                    if (e !is UsbWledException || e.cause != null) {
                        link?.close()
                        slot.link = null
                    }
                    // a device that worked before is looked for again (WLED restarting); one
                    // where WLED was never found waits for "Try again"
                    if (!slot.everReady || ++attempt > 30) return@launch
                    delay(reconnectMillis)
                }
            }
        }
    }

    /** The ready link of the WLED with [mac], if it is plugged in. */
    fun link(mac: String): SerialWledLink? {
        val m = Mac.normalize(mac) ?: return null
        val key = _entries.value.firstOrNull { it.mac == m }?.key ?: return null
        return synchronized(slots) { slots[key]?.link }
    }

    /** What the device with [mac] is doing, null if it is not plugged in (or not found yet). */
    fun entry(mac: String): UsbEntry? {
        val m = Mac.normalize(mac) ?: return null
        return _entries.value.firstOrNull { it.mac == m }
    }

    /**
     * Runs [block] on the link of the WLED with [mac] (on the IO dispatcher). Throws
     * [UsbWledException] if it is not plugged in; a link lost meanwhile is looked for again.
     */
    suspend fun <T> call(mac: String, block: (SerialWledLink) -> T): T = withContext(io) {
        val link = link(mac) ?: throw UsbWledException(
            if (_entries.value.any { it.state is UsbState.Detecting }) "USB: connecting to WLED" else "USB: WLED not connected (cable unplugged?)",
        )
        try {
            block(link)
        } finally {
            if (link.phase == SerialWledLink.Phase.LOST) lost(link)
        }
    }

    /** Writes a frame to the WLED with [mac] (blocking; for [SerialLedOutput]). */
    fun sink(mac: String): FrameSink = object : FrameSink {
        override fun write(frame: ByteArray) {
            val link = link(mac) ?: throw UsbWledException("USB: WLED not connected")
            try {
                link.writeFrame(frame)
            } finally {
                if (link.phase == SerialWledLink.Phase.LOST) lost(link)
            }
        }

        override fun wireMillis(bytes: Int): Long = link(mac)?.wireMillis(bytes) ?: 0

        override fun describe(): String = link(mac)?.describe().orEmpty()
    }

    private fun lost(link: SerialWledLink) {
        synchronized(slots) {
            val slot = slots.values.firstOrNull { it.link === link } ?: return
            if (slot.job?.isActive == true) return
            connect(slot)
        }
    }
}
