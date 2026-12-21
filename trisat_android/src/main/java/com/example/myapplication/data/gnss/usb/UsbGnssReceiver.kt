package com.example.myapplication.data.gnss.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class UsbReceiverStatus(val label: String) {
    STOPPED("USB receiver off"),
    NO_DEVICE("No USB GNSS receiver connected"),
    PERMISSION_REQUIRED("Waiting for USB permission"),
    PERMISSION_DENIED("USB permission denied"),
    UNSUPPORTED_DEVICE("USB device is not a CDC-ACM serial receiver"),
    CONNECTING("Opening USB receiver"),
    /** The USB link is open. Whether data is arriving is [UsbReceiverState.isReceiving], not this status (audit F24). */
    STREAMING("USB link open"),
    ERROR("USB error")
}

data class UsbReceiverState(
    val status: UsbReceiverStatus = UsbReceiverStatus.STOPPED,
    val deviceName: String? = null,
    val vendorId: Int? = null,
    val productId: Int? = null,
    val firmware: String? = null,
    /** Constellations enabled in the receiver, as it reports them. Null until it answers (M8 does not). */
    val constellations: List<String>? = null,
    val bytesRead: Long = 0,
    val nmeaSentences: Long = 0,
    val ubxMessages: Long = 0,
    val galileoSfrbxPages: Long = 0,
    val lastError: String? = null,
    /** When the link was opened and when the last complete frame (NMEA or UBX) arrived. */
    val openedAtMillis: Long? = null,
    val lastFrameAtMillis: Long? = null
) {
    val isUblox: Boolean get() = vendorId == UsbGnssReceiver.UBLOX_VENDOR_ID

    /** The link is open and a frame arrived in the last [STALE_MS]. */
    fun isReceiving(nowMillis: Long): Boolean =
        status == UsbReceiverStatus.STREAMING && lastFrameAtMillis != null && nowMillis - lastFrameAtMillis <= STALE_MS

    /** Link state and data age shown apart, e.g. "Open · receiving (last frame 0.4 s ago)" or "Open · no data for 12 s". */
    fun linkText(nowMillis: Long): String {
        if (status != UsbReceiverStatus.STREAMING) return status.label
        val last = lastFrameAtMillis
        return when {
            last == null -> "Open · no data received yet" + (openedAtMillis?.let { " (${age(nowMillis - it)})" } ?: "")
            nowMillis - last <= STALE_MS -> "Open · receiving (last frame ${age(nowMillis - last)} ago)"
            else -> "Open · no data for ${age(nowMillis - last)}"
        }
    }

    companion object {
        /** Same window as the Wi-Fi source lock: after it, a silent USB link stops hiding the Wi-Fi receiver. */
        const val STALE_MS = 5_000L

        private fun age(millis: Long): String = when {
            millis < 10_000 -> String.format(java.util.Locale.US, "%.1f s", millis / 1000.0)
            millis < 120_000 -> "${millis / 1000} s"
            else -> "${millis / 60_000} min"
        }
    }
}

/**
 * Reads an external u-blox GNSS receiver (ZED-F9P, NEO-M8) plugged into the phone's USB-C port
 * (USB Host / OTG), using the receiver's USB CDC-ACM interface through [UsbManager]. No root and no
 * third-party driver. FTDI/CH340/CP210x USB-UART adapters (e.g. Geneq SXblue) are not supported yet.
 *
 * Frames are delivered on the reader thread through [onFrame].
 */
class UsbGnssReceiver(
    context: Context,
    @Volatile private var galileoOnly: Boolean = false,
    private val onFrame: (ReceiverFrame) -> Unit
) {
    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager

    private val _state = MutableStateFlow(UsbReceiverState())
    val state: StateFlow<UsbReceiverState> = _state.asStateFlow()

    @Volatile private var running = false
    private var receiversRegistered = false
    @Volatile private var connection: UsbDeviceConnection? = null
    private var claimed: List<UsbInterface> = emptyList()
    private var outEndpoint: UsbEndpoint? = null
    private var readerThread: Thread? = null
    private var openDevice: UsbDevice? = null

    private val usbEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (!running) return
                    if (granted && device != null) {
                        open(device)
                    } else {
                        _state.update { it.copy(status = UsbReceiverStatus.PERMISSION_DENIED) }
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> if (running && openDevice == null) connect()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device != null && device.deviceName == openDevice?.deviceName) {
                        close()
                        _state.update { UsbReceiverState(status = UsbReceiverStatus.NO_DEVICE) }
                    }
                }
            }
        }
    }

    /** Starts watching USB and connects to a receiver if one is plugged in. */
    fun start() {
        if (running) return
        running = true
        if (!receiversRegistered) {
            val filter = IntentFilter().apply {
                addAction(ACTION_USB_PERMISSION)
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(appContext, usbEvents, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiversRegistered = true
        }
        connect()
    }

    fun stop() {
        running = false
        close()
        if (receiversRegistered) {
            try { appContext.unregisterReceiver(usbEvents) } catch (_: IllegalArgumentException) {}
            receiversRegistered = false
        }
        _state.value = UsbReceiverState(status = UsbReceiverStatus.STOPPED)
    }

    /** Finds a receiver and opens it, asking for permission first if needed. */
    fun connect() {
        if (!running) return
        if (openDevice != null) return
        val device = findReceiver()
        if (device == null) {
            _state.update { UsbReceiverState(status = UsbReceiverStatus.NO_DEVICE) }
            return
        }
        _state.update {
            it.copy(deviceName = describe(device), vendorId = device.vendorId, productId = device.productId)
        }
        if (usbManager.hasPermission(device)) {
            open(device)
        } else {
            _state.update { it.copy(status = UsbReceiverStatus.PERMISSION_REQUIRED) }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
            usbManager.requestPermission(device, PendingIntent.getBroadcast(appContext, 0, intent, flags))
        }
    }

    /** Sends raw bytes (UBX commands) to the receiver. Returns false if not connected. */
    fun write(bytes: ByteArray): Boolean {
        val conn = connection ?: return false
        val ep = outEndpoint ?: return false
        return conn.bulkTransfer(ep, bytes, bytes.size, WRITE_TIMEOUT_MS) == bytes.size
    }

    /** Commands that must not run on the main thread, or that wait for the receiver. */
    private val commands = Executors.newSingleThreadScheduledExecutor { Thread(it, "trisat-usb-commands").apply { isDaemon = true } }

    fun setGalileoOnly(enabled: Boolean) {
        galileoOnly = enabled
        if (connection != null) sendConstellations()
    }

    /** The receiver restarts its GNSS part after a change; what it reports then is what the app shows. */
    private fun sendConstellations() {
        _state.update { it.copy(constellations = null) }
        commands.execute { write(UbxProtocol.constellations(galileoOnly)) }
        commands.schedule({ write(UbxProtocol.pollConstellations()) }, CONSTELLATION_CHANGE_MS, TimeUnit.MILLISECONDS)
    }

    /** Cold start. Returns false if no u-blox receiver is connected. */
    fun coldStart(): Boolean {
        if (connection == null || !_state.value.isUblox) return false
        commands.execute { write(UbxProtocol.coldStart()) }
        return true
    }

    private fun findReceiver(): UsbDevice? {
        val devices = usbManager.deviceList.values
        return devices.firstOrNull { it.vendorId == UBLOX_VENDOR_ID }
            ?: devices.firstOrNull { findCdcInterfaces(it) != null }
    }

    private fun open(device: UsbDevice) {
        if (openDevice != null) return
        _state.update { it.copy(status = UsbReceiverStatus.CONNECTING, lastError = null) }
        val cdc = findCdcInterfaces(device)
        if (cdc == null) {
            _state.update { it.copy(status = UsbReceiverStatus.UNSUPPORTED_DEVICE) }
            return
        }
        val conn = usbManager.openDevice(device)
        if (conn == null) {
            _state.update { it.copy(status = UsbReceiverStatus.ERROR, lastError = "openDevice failed") }
            return
        }
        val interfaces = listOfNotNull(cdc.control, cdc.data)
        if (!interfaces.all { conn.claimInterface(it, true) }) {
            interfaces.forEach { conn.releaseInterface(it) }
            conn.close()
            _state.update { it.copy(status = UsbReceiverStatus.ERROR, lastError = "claimInterface failed") }
            return
        }
        cdc.control?.let { configureLine(conn, it.id) }

        connection = conn
        claimed = interfaces
        outEndpoint = cdc.bulkOut
        openDevice = device
        _state.update { it.copy(status = UsbReceiverStatus.STREAMING, openedAtMillis = System.currentTimeMillis(), lastFrameAtMillis = null) }

        UbxProtocol.usbReceiverConfiguration().forEach { write(it) }
        // Without the option, the receiver keeps its own constellations
        if (galileoOnly) sendConstellations() else commands.execute { write(UbxProtocol.pollConstellations()) }

        val inEndpoint = cdc.bulkIn
        readerThread = Thread({ readLoop(conn, inEndpoint) }, "trisat-usb-gnss").apply {
            isDaemon = true
            start()
        }
    }

    private fun readLoop(conn: UsbDeviceConnection, inEndpoint: UsbEndpoint) {
        val framer = UbxNmeaFramer()
        val buffer = ByteArray(maxOf(inEndpoint.maxPacketSize, 512) * 8)
        while (running && connection === conn) {
            val n = conn.bulkTransfer(inEndpoint, buffer, buffer.size, READ_TIMEOUT_MS)
            if (n <= 0) continue // timeout; detach is reported by ACTION_USB_DEVICE_DETACHED
            var nmea = 0L
            var ubx = 0L
            var sfrbx = 0L
            val frames = framer.feed(buffer, n)
            val frameAt = if (frames.isNotEmpty()) System.currentTimeMillis() else null
            for (frame in frames) {
                when (frame) {
                    is ReceiverFrame.Nmea -> nmea++
                    is ReceiverFrame.Ubx -> {
                        ubx++
                        if (frame.msgClass == UbxProtocol.CLASS_RXM && frame.msgId == UbxProtocol.ID_RXM_SFRBX &&
                            SfrbxDecoder.decodeGalileo(frame.payload) != null
                        ) sfrbx++
                        if (frame.msgClass == UbxProtocol.CLASS_MON && frame.msgId == UbxProtocol.ID_MON_VER) {
                            UbxProtocol.parseMonVer(frame.payload)?.let { fw -> _state.update { it.copy(firmware = fw) } }
                        }
                        if (frame.msgClass == UbxProtocol.CLASS_CFG && frame.msgId == UbxProtocol.ID_CFG_VALGET) {
                            UbxProtocol.parseConstellations(frame.payload)?.let { list -> _state.update { it.copy(constellations = list) } }
                        }
                    }
                }
                try {
                    onFrame(frame)
                } catch (e: Exception) {
                    Log.w(TAG, "Frame handler failed", e)
                }
            }
            _state.update {
                it.copy(
                    bytesRead = it.bytesRead + n,
                    nmeaSentences = it.nmeaSentences + nmea,
                    ubxMessages = it.ubxMessages + ubx,
                    galileoSfrbxPages = it.galileoSfrbxPages + sfrbx,
                    lastFrameAtMillis = frameAt ?: it.lastFrameAtMillis
                )
            }
        }
    }

    private fun close() {
        val conn = connection
        connection = null
        outEndpoint = null
        openDevice = null
        readerThread?.interrupt()
        readerThread = null
        if (conn != null) {
            claimed.forEach { conn.releaseInterface(it) }
            conn.close()
        }
        claimed = emptyList()
    }

    /** CDC-ACM: 115200 8N1 (ignored by native USB receivers) and DTR+RTS asserted so the receiver sends data. */
    private fun configureLine(conn: UsbDeviceConnection, controlInterfaceId: Int) {
        val baud = 115_200
        val lineCoding = byteArrayOf(
            (baud and 0xFF).toByte(), ((baud shr 8) and 0xFF).toByte(),
            ((baud shr 16) and 0xFF).toByte(), ((baud shr 24) and 0xFF).toByte(),
            0, 0, 8 // 1 stop bit, no parity, 8 data bits
        )
        conn.controlTransfer(CDC_REQUEST_TYPE, CDC_SET_LINE_CODING, 0, controlInterfaceId, lineCoding, lineCoding.size, WRITE_TIMEOUT_MS)
        conn.controlTransfer(CDC_REQUEST_TYPE, CDC_SET_CONTROL_LINE_STATE, 0x03, controlInterfaceId, null, 0, WRITE_TIMEOUT_MS)
    }

    private class CdcInterfaces(
        val control: UsbInterface?,
        val data: UsbInterface,
        val bulkIn: UsbEndpoint,
        val bulkOut: UsbEndpoint
    )

    private fun findCdcInterfaces(device: UsbDevice): CdcInterfaces? {
        var control: UsbInterface? = null
        var data: UsbInterface? = null
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            when (intf.interfaceClass) {
                UsbConstants.USB_CLASS_COMM -> if (control == null) control = intf
                UsbConstants.USB_CLASS_CDC_DATA -> if (data == null) data = intf
            }
        }
        val dataIntf = data ?: return null
        var bulkIn: UsbEndpoint? = null
        var bulkOut: UsbEndpoint? = null
        for (e in 0 until dataIntf.endpointCount) {
            val ep = dataIntf.getEndpoint(e)
            if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (ep.direction == UsbConstants.USB_DIR_IN) bulkIn = ep else bulkOut = ep
        }
        if (bulkIn == null || bulkOut == null) return null
        return CdcInterfaces(control, dataIntf, bulkIn, bulkOut)
    }

    private fun describe(device: UsbDevice): String {
        // Descriptor strings can throw SecurityException before USB permission is granted.
        val strings = runCatching { listOfNotNull(device.manufacturerName, device.productName) }.getOrDefault(emptyList())
        val name = strings.joinToString(" ").ifBlank { if (device.vendorId == UBLOX_VENDOR_ID) "u-blox" else device.deviceName }
        return "$name (%04X:%04X)".format(device.vendorId, device.productId)
    }

    companion object {
        const val UBLOX_VENDOR_ID = 0x1546
        private const val TAG = "UsbGnssReceiver"
        private const val ACTION_USB_PERMISSION = "com.example.myapplication.USB_GNSS_PERMISSION"
        private const val READ_TIMEOUT_MS = 250
        private const val CONSTELLATION_CHANGE_MS = 1_500L
        private const val WRITE_TIMEOUT_MS = 500
        private const val CDC_REQUEST_TYPE = 0x21 // host-to-device, class, interface
        private const val CDC_SET_LINE_CODING = 0x20
        private const val CDC_SET_CONTROL_LINE_STATE = 0x22
    }
}
