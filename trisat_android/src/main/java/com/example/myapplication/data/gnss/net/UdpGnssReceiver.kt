package com.example.myapplication.data.gnss.net

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.example.myapplication.data.gnss.usb.ReceiverFrame
import com.example.myapplication.data.gnss.usb.UbxNmeaFramer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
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
    val ignoredPackets: Long = 0,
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
 * Receives NMEA and `$GALINAV` sentences broadcast by the TRISAT ESP32 bridge over its Wi-Fi access
 * point (SSID `TRISAT-GNSS`, UDP port 9090). Unlike its BLE link, the bridge sends every Galileo E1
 * I/NAV page over Wi-Fi. UDP is unauthenticated: the checksums only detect transmission errors.
 *
 * Checksum-valid sentences are delivered on the reader thread through [onSentence].
 */
class UdpGnssReceiver(
    context: Context,
    private val onSentence: (String) -> Unit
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
        val buffer = ByteArray(2048)
        val sourceLock = UdpSourceLock()
        var framer = UbxNmeaFramer()
        var framerSource: String? = null
        while (isCurrent(s)) {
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
            if (!sourceLock.accept(address, System.currentTimeMillis())) {
                _state.update { it.copy(ignoredPackets = it.ignoredPackets + 1) }
                continue
            }
            if (framerSource != address) {
                framer = UbxNmeaFramer()
                framerSource = address
            }
            var nmea = 0L
            var pages = 0L
            for (frame in framer.feed(buffer, packet.length)) {
                if (frame !is ReceiverFrame.Nmea) continue
                if (GalinavSentence.isGalinav(frame.sentence)) {
                    if (GalinavSentence.parse(frame.sentence) != null) pages++
                } else {
                    nmea++
                }
                if (!isCurrent(s)) return
                try {
                    onSentence(frame.sentence)
                } catch (e: Exception) {
                    Log.w(TAG, "Sentence handler failed", e)
                }
            }
            if (isCurrent(s)) {
                _state.update {
                    it.copy(
                        status = UdpReceiverStatus.STREAMING,
                        source = address,
                        packets = it.packets + 1,
                        nmeaSentences = it.nmeaSentences + nmea,
                        galileoPages = it.galileoPages + pages
                    )
                }
            }
        }
    }

    companion object {
        const val PORT = 9090
        const val ESP32_AP_ADDRESS = "192.168.4.1"
        private const val TAG = "UdpGnssReceiver"
        private const val READ_TIMEOUT_MS = 1_000
    }
}
