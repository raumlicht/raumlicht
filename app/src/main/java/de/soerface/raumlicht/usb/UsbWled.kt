package de.soerface.raumlicht.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.Ch34xSerialDriver
import com.hoho.android.usbserial.driver.Cp21xxSerialDriver
import com.hoho.android.usbserial.driver.FtdiSerialDriver
import com.hoho.android.usbserial.driver.ProlificSerialDriver
import com.hoho.android.usbserial.driver.SerialTimeoutException
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.IOException

/** Espressif's USB vendor id: native USB of the ESP32-S2/S3/C3/C6 (CDC or USB-Serial/JTAG). */
private const val ESPRESSIF_VID = 0x303A

/** Product id of the USB-Serial/JTAG controller (ESP32-C3/C6/S3; CDC-ACM plus JTAG). */
private const val ESPRESSIF_USB_JTAG = 0x1001

/** Runs [block], ignoring a failure (a chip that cannot set a line, a port already gone). */
private inline fun trying(block: () -> Unit) {
    try {
        block()
    } catch (e: Exception) {
        // best effort
    }
}

/**
 * A port of usb-serial-for-android as a [SerialPort]. Input is read all the time in the
 * background ([InputPump]): the ESP32-C3/S3 USB-Serial/JTAG only takes data while the host polls.
 * Output goes in packets of the endpoint size; a write that times out reports how far it got.
 */
class AndroidSerialPort(private val port: UsbSerialPort, vendorId: Int) : SerialPort {
    override val hasBaudRate: Boolean = vendorId != ESPRESSIF_VID

    private val input = InputPump({ buf, timeout -> port.read(buf, timeout) })

    override fun setBaudRate(baud: Int) = port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)

    override fun write(bytes: ByteArray, timeoutMillis: Int): Int = try {
        port.write(bytes, timeoutMillis.coerceAtLeast(1))
        bytes.size
    } catch (e: SerialTimeoutException) {
        // the device took only part of it (WLED busy): the caller finishes the frame later
        e.bytesTransferred
    }

    override fun read(buffer: ByteArray, timeoutMillis: Int): Int = input.read(buffer, timeoutMillis.coerceAtLeast(1))

    override fun purgeInput() = input.clear()

    override fun close() {
        input.close()
        trying { port.close() }
    }
}

/**
 * The phone's side of USB: which serial adapters are plugged in (usb-serial-for-android), the
 * permission to open them, plug and unplug broadcasts; it feeds the process-wide [UsbHub].
 * Thin on purpose: the protocol and all decisions are in [SerialWledLink] and [UsbHub].
 */
class UsbWled private constructor(context: Context) {
    private val app = context.applicationContext
    private val usb = app.getSystemService(Context.USB_SERVICE) as? UsbManager
    val hub = UsbHub(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    // CdcAcmSerialDriver also takes every device with a CDC-ACM interface (CH9102, ESP32-S2/S3);
    // the USB-Serial/JTAG is named explicitly so it never depends on that probing
    private val prober = UsbSerialProber(UsbSerialProber.getDefaultProbeTable().addProduct(ESPRESSIF_VID, ESPRESSIF_USB_JTAG, CdcAcmSerialDriver::class.java))

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED, UsbManager.ACTION_USB_DEVICE_DETACHED -> refresh()
                ACTION_PERMISSION -> permissionAnswer(intent)
            }
        }
    }

    private fun permissionAnswer(intent: Intent) {
        refresh()
        val device = intent.device() ?: return
        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) || usb?.hasPermission(device) == true
        if (granted) hub.permissionGranted(device.deviceName) else hub.permissionDenied(device.deviceName)
    }

    init {
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_PERMISSION)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }

    /** Whether the phone can be a USB host at all. */
    val supported: Boolean get() = usb != null && app.packageManager.hasSystemFeature("android.hardware.usb.host")

    /** Looks at what is plugged in now (also called by the finder every few seconds, in case a broadcast was missed). */
    fun refresh() {
        val manager = usb ?: return
        val drivers = try {
            prober.findAllDrivers(manager)
        } catch (e: Exception) {
            emptyList()
        }
        for (d in drivers) {
            val device = d.device
            hub.attached(device.deviceName, chipName(d), manager.hasPermission(device)) { open(manager, d) }
        }
        hub.retain(drivers.map { it.device.deviceName }.toSet())
    }

    /** Asks Android for the permission to open device [key] (the user sees a dialog). */
    fun requestPermission(key: String) {
        val manager = usb ?: return
        val device = manager.deviceList.values.firstOrNull { it.deviceName == key } ?: return
        if (manager.hasPermission(device)) {
            hub.permissionGranted(key)
            return
        }
        // mutable: Android adds the device and the answer; explicit (package set), as Android 14 requires
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = PendingIntent.getBroadcast(app, 0, Intent(ACTION_PERMISSION).setPackage(app.packageName), flags or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.requestPermission(device, intent)
    }

    /** The user let Android open the app for [device] (USB_DEVICE_ATTACHED): the permission comes with it. */
    fun attachedIntent(intent: Intent) {
        refresh()
        intent.device()?.let { d -> if (usb?.hasPermission(d) == true) hub.permissionGranted(d.deviceName) }
    }

    private fun open(manager: UsbManager, driver: UsbSerialDriver): SerialPort {
        val device = driver.device
        val connection = manager.openDevice(device) ?: throw IOException(
            if (!manager.hasPermission(device)) "no USB permission" else "cannot open the USB device",
        )
        val port = driver.ports.firstOrNull() ?: run {
            connection.close()
            throw IOException("no serial port on this USB device")
        }
        try {
            port.open(connection)
            port.setParameters(WledSerial.DEFAULT_BAUD, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            when {
                // ESP32-C3/C6/S3 USB-Serial/JTAG: DTR/RTS reset the chip (into the bootloader,
                // see esptool's reset sequence), and WLED's HWCDC needs neither: left alone
                device.vendorId == ESPRESSIF_VID && device.productId == ESPRESSIF_USB_JTAG -> {}
                // TinyUSB CDC (ESP32-S2/S3 OTG): "connected" means DTR; RTS is never raised
                device.vendorId == ESPRESSIF_VID -> trying { port.setDTR(true) }
                // USB-UART chips: DTR/RTS drive EN and GPIO0 (auto-reset); RTS alone resets the
                // chip, so RTS goes low first, then DTR: the ESP keeps running
                else -> {
                    trying { port.setRTS(false) }
                    trying { port.setDTR(false) }
                }
            }
        } catch (e: Exception) {
            trying { port.close() }
            throw if (e is IOException) e else IOException(e.message ?: e.toString(), e)
        }
        return AndroidSerialPort(port, device.vendorId)
    }

    companion object {
        /** [chipName] of Espressif's native USB. */
        const val NATIVE_CHIP = "ESP32 USB"

        private const val ACTION_PERMISSION = "de.soerface.raumlicht.USB_PERMISSION"

        @Volatile private var instance: UsbWled? = null

        fun get(context: Context): UsbWled =
            instance ?: synchronized(this) { instance ?: UsbWled(context).also { instance = it } }

        /** The hub if [get] was called already (the app's activity does it at start). */
        val hubOrNull: UsbHub? get() = instance?.hub

        fun chipName(d: UsbSerialDriver): String = when (d) {
            is Ch34xSerialDriver -> "CH340"
            is Cp21xxSerialDriver -> "CP210x"
            is FtdiSerialDriver -> "FTDI"
            is ProlificSerialDriver -> "PL2303"
            is CdcAcmSerialDriver -> when (d.device.vendorId) {
                ESPRESSIF_VID -> NATIVE_CHIP
                0x1A86 -> "CH9102"
                else -> "USB CDC"
            }
            else -> d.javaClass.simpleName.removeSuffix("SerialDriver")
        }

        @Suppress("DEPRECATION")
        private fun Intent.device(): UsbDevice? =
            if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }
}
