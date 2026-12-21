package com.example.myapplication.data.gnss.net

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.example.myapplication.data.gnss.usb.ReceiverFrame
import com.example.myapplication.data.gnss.usb.UbxNmeaFramer
import com.example.myapplication.data.gnss.usb.UbxProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

enum class UdpReceiverStatus(val label: String) {
    STOPPED("Wi-Fi receiver off"),
    WAITING("Listening on UDP :9090, no data yet"),
    STREAMING("Streaming"),
    ERROR("UDP error")
}

data class UdpReceiverState(
    val status: UdpReceiverStatus = UdpReceiverStatus.STOPPED,
    /** Address of the only sender currently accepted. */
    val source: String? = null,
    val packets: Long = 0,
    val nmeaSentences: Long = 0,
    val galileoPages: Long = 0,
    /** `$PTRSRAWX` sentences and UBX-RXM-RAWX frames that passed their checks (audit F22). */
    val rawxEpochs: Long = 0,
    val ignoredPackets: Long = 0,
    /** `TRISAT_PING` registrations sent to the ESP32 bridge (audit F23). */
    val registrationPings: Long = 0,
    val lastError: String? = null
) {
    /** The ESP32 access point always has this address; any other sender is not the ESP32 bridge. */
    val isEsp32AccessPoint: Boolean get() = source == UdpGnssReceiver.ESP32_AP_ADDRESS
}

/**
 * Locks onto one sender, so a second device broadcasting on the same port cannot mix its data into
 * the session. The lock is released after [timeoutMillis] without data from that sender.
 */
class UdpSourceLock(private val timeoutMillis: Long = 5_000L) {
    var source: String? = null
        private set
    private var lastSeenMillis = 0L

    fun accept(address: String, nowMillis: Long): Boolean {
        expire(nowMillis)
        if (source != null && source != address) return false
        source = address
        lastSeenMillis = nowMillis
        return true
    }

    /** Releases a silent sender. Returns true if there is no active sender. */
    fun expire(nowMillis: Long): Boolean {
        if (source != null && nowMillis - lastSeenMillis > timeoutMillis) source = null
        return source == null
    }
}

/**
 * Receives NMEA, `$GALINAV` and `$PTRSRAWX` sentences from the TRISAT ESP32 bridge over its Wi-Fi access
 * point (SSID `TRISAT-GNSS`, UDP port 9090), and `RAW:` + UBX frames from `f9p_bridge.py`. Unlike its BLE link,
 * the bridge sends every Galileo E1 I/NAV page over Wi-Fi. UDP is unauthenticated: the checksums only detect
 * transmission errors.
 *
 * While listening it registers with the bridge (`TRISAT_PING` every 5 s, as the Apple and desktop apps do), so
 * another client registering does not stop the stream to this phone (audit F23).
 *
 * Checksum-valid frames are delivered on the reader thread through [onFrame].
 */
class UdpGnssReceiver(
    context: Context,
    private val onFrame: (ReceiverFrame) -> Unit
) {
    private val appContext = context.applicationContext

    private val _state = MutableStateFlow(UdpReceiverState())
    val state: StateFlow<UdpReceiverState> = _state.asStateFlow()

    private var socket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    @Synchronized
    fun start() {
        if (socket != null) return
        val newSocket = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = READ_TIMEOUT_MS
                bind(InetSocketAddress(PORT))
            }
        } catch (e: Exception) {
            _state.value = UdpReceiverState(status = UdpReceiverStatus.ERROR, lastError = e.message)
            return
        }
        socket = newSocket
        acquireMulticastLock()
        _state.value = UdpReceiverState(status = UdpReceiverStatus.WAITING)
        Thread({ readLoop(newSocket) }, "trisat-udp-gnss").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        val old = socket
        socket = null
        old?.close()
        multicastLock?.let { if (it.isHeld) it.release() }
        multicastLock = null
        _state.value = UdpReceiverState()
    }

    /** Many phones drop Wi-Fi broadcast packets unless an app holds a multicast lock. */
    private fun acquireMulticastLock() {
        try {
            val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("trisat-udp-gnss")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Multicast lock unavailable", e)
        }
    }

    private fun isCurrent(s: DatagramSocket) = socket === s

    private fun readLoop(s: DatagramSocket) {
        val buffer = ByteArray(4096)
        val sourceLock = UdpSourceLock()
        var framer = udpFramer()
        var framerSource: String? = null
        val registration = BridgeRegistration()
        while (isCurrent(s)) {
            if (registration.due(System.currentTimeMillis())) register(s)
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                s.receive(packet)
            } catch (_: SocketTimeoutException) {
                if (sourceLock.expire(System.currentTimeMillis()) && isCurrent(s)) {
                    _state.update { it.copy(status = UdpReceiverStatus.WAITING, source = null) }
                }
                continue
            } catch (e: Exception) {
                if (isCurrent(s)) {
                    _state.update { it.copy(status = UdpReceiverStatus.ERROR, lastError = e.message) }
                }
                return
            }
            val address = packet.address?.hostAddress ?: continue
            if (BridgeRegistration.isPing(buffer, packet.length)) continue // another client registering
            if (!sourceLock.accept(address, System.currentTimeMillis())) {
                _state.update { it.copy(ignoredPackets = it.ignoredPackets + 1) }
                continue
            }
            if (framerSource != address) {
                framer = udpFramer()
                framerSource = address
            }
            var nmea = 0L
            var pages = 0L
            var rawx = 0L
            for (frame in framer.feed(buffer, packet.length)) {
                when (frame) {
                    is ReceiverFrame.Nmea -> when {
                        GalinavSentence.isGalinav(frame.sentence) -> if (GalinavSentence.parse(frame.sentence) != null) pages++
                        RawxRelaySentence.isRelay(frame.sentence) -> if (RawxRelaySentence.payload(frame.sentence) != null) rawx++
                        else -> nmea++
                    }
                    is ReceiverFrame.Ubx -> if (frame.msgClass == UbxProtocol.CLASS_RXM && frame.msgId == UbxProtocol.ID_RXM_RAWX) rawx++
                }
                if (!isCurrent(s)) return
                try {
                    onFrame(frame)
                } catch (e: Exception) {
                    Log.w(TAG, "Frame handler failed", e)
                }
            }
            if (isCurrent(s)) {
                _state.update {
                    it.copy(
                        status = UdpReceiverStatus.STREAMING,
                        source = address,
                        packets = it.packets + 1,
                        nmeaSentences = it.nmeaSentences + nmea,
                        galileoPages = it.galileoPages + pages,
                        rawxEpochs = it.rawxEpochs + rawx
                    )
                }
            }
        }
    }

    /** Sends one `TRISAT_PING` from the listening socket, so the bridge learns this phone's address. */
    private fun register(s: DatagramSocket) {
        if (!isOnBridgeNetwork()) return
        try {
            val ping = (BridgeRegistration.PING + "\r\n").toByteArray(Charsets.US_ASCII)
            s.send(DatagramPacket(ping, ping.size, InetAddress.getByName(ESP32_AP_ADDRESS), PORT))
            if (isCurrent(s)) _state.update { it.copy(registrationPings = it.registrationPings + 1) }
        } catch (e: Exception) {
            Log.d(TAG, "Bridge registration not sent: ${e.message}")
        }
    }

    companion object {
        const val PORT = 9090
        const val ESP32_AP_ADDRESS = "192.168.4.1"
        private const val TAG = "UdpGnssReceiver"
        private const val READ_TIMEOUT_MS = 1_000

        /** Datagrams are whole sentences, and a `$PTRSRAWX` relay is far longer than an NMEA sentence. */
        fun udpFramer() = UbxNmeaFramer(maxNmeaLength = RawxRelaySentence.MAX_LENGTH)

        /** True when the phone has an address on the bridge's 192.168.4.0/24 access point network. */
        fun isOnBridgeNetwork(): Boolean = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { nic ->
                nic.isUp && nic.inetAddresses.toList().any { addr ->
                    val b = addr.address
                    addr is Inet4Address && b[0] == 192.toByte() && b[1] == 168.toByte() && b[2] == 4.toByte() && b[3] != 1.toByte()
                }
            }
        } catch (_: Exception) {
            false
        }
    }
}
