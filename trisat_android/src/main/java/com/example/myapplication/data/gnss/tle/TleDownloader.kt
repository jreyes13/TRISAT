package com.example.myapplication.data.gnss.tle

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads the element sets of the four constellations and keeps the last ones in [cacheFile]. There is no built-in
 * catalogue: without a download there is no predicted sky.
 */
class TleDownloader(private val cacheFile: File? = null) {

    private val _isDownloading = MutableStateFlow(false)
    val isDownloading: StateFlow<Boolean> = _isDownloading.asStateFlow()

    private val _totalTleCount = MutableStateFlow(0)
    val totalTleCount: StateFlow<Int> = _totalTleCount.asStateFlow()

    private val _galileoCount = MutableStateFlow(0)
    val galileoCount: StateFlow<Int> = _galileoCount.asStateFlow()

    private val _gpsCount = MutableStateFlow(0)
    val gpsCount: StateFlow<Int> = _gpsCount.asStateFlow()

    private val _glonassCount = MutableStateFlow(0)
    val glonassCount: StateFlow<Int> = _glonassCount.asStateFlow()

    private val _beidouCount = MutableStateFlow(0)
    val beidouCount: StateFlow<Int> = _beidouCount.asStateFlow()

    private val _downloadStatusText = MutableStateFlow(NO_DATA_TEXT)
    val downloadStatusText: StateFlow<String> = _downloadStatusText.asStateFlow()

    private val _parsedTles = MutableStateFlow<List<TleData>>(emptyList())
    val parsedTles: StateFlow<List<TleData>> = _parsedTles.asStateFlow()

    init {
        val cached = try {
            cacheFile?.takeIf { it.isFile }?.readLines().orEmpty().chunked(4).filter { it.size == 4 }
                .map { TleData(it[1], it[0], it[2], it[3]) }.filter { it.orbit != null }
        } catch (_: java.io.IOException) {
            emptyList()
        }
        if (cached.isNotEmpty()) apply(cached, "")
    }

    /** A constellation that cannot be downloaded keeps the orbits it had. */
    suspend fun fetchAllTleOrbits() {
        if (!_isDownloading.compareAndSet(expect = false, update = true)) return
        try {
            _downloadStatusText.value = "Fetching Galileo, GPS, GLONASS & BeiDou TLEs..."
            val tles = mutableListOf<TleData>()
            val failed = mutableListOf<String>()
            withContext(Dispatchers.IO) {
                for ((constellation, group) in GROUPS) {
                    val fresh = parse(download(group), constellation)
                    if (fresh.isEmpty()) {
                        failed.add(constellation)
                        tles.addAll(_parsedTles.value.filter { it.constellation == constellation })
                    } else {
                        tles.addAll(fresh)
                    }
                }
            }
            if (failed.size == GROUPS.size) {
                _downloadStatusText.value =
                    if (tles.isEmpty()) "Download failed. $NO_DATA_TEXT" else "Download failed: the previous orbits are kept"
                return
            }
            apply(tles, if (failed.isEmpty()) "" else ". Not downloaded: ${failed.joinToString()}")
            withContext(Dispatchers.IO) {
                try {
                    cacheFile?.writeText(tles.joinToString("") { "${it.constellation}\n${it.name}\n${it.line1}\n${it.line2}\n" })
                } catch (_: java.io.IOException) {
                    // The orbits are in use anyway; the next start asks for a new download
                }
            }
        } finally {
            _isDownloading.value = false
        }
    }

    private fun download(group: String): String {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("https://celestrak.org/NORAD/elements/gp.php?GROUP=$group&FORMAT=tle").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                setRequestProperty("User-Agent", "TRISAT-Android/2.0")
            }
            if (connection.responseCode == HttpURLConnection.HTTP_OK) connection.inputStream.bufferedReader().use { it.readText() } else ""
        } catch (_: java.io.IOException) {
            ""
        } finally {
            connection?.disconnect()
        }
    }

    private fun apply(tles: List<TleData>, note: String) {
        _parsedTles.value = tles
        _totalTleCount.value = tles.size
        _galileoCount.value = tles.count { it.constellation == "GALILEO" }
        _gpsCount.value = tles.count { it.constellation == "GPS" }
        _glonassCount.value = tles.count { it.constellation == "GLONASS" }
        _beidouCount.value = tles.count { it.constellation == "BEIDOU" }
        // Age of the orbits themselves (median epoch), which is what decides how good the prediction is
        val epochs = tles.mapNotNull { it.orbit?.epochMillis }.sorted()
        val days = ((System.currentTimeMillis() - epochs[epochs.size / 2]) / 86_400_000.0).toInt().coerceAtLeast(0)
        _downloadStatusText.value = "${tles.size} satellites, orbits $days days old${if (days > 14) ": refresh them" else ""}$note"
    }

    companion object {
        const val NO_DATA_TEXT = "No TLE data: download it to see the predicted sky"

        private val GROUPS = listOf("GALILEO" to "galileo", "GPS" to "gps-ops", "GLONASS" to "glo-ops", "BEIDOU" to "beidou")

        /** Groups of name, line 1 and line 2. Sets with a wrong checksum are left out. */
        fun parse(text: String, constellation: String): List<TleData> =
            text.lines().map { it.trim() }.filter { it.isNotEmpty() }.windowed(3)
                .filter { it[1].startsWith("1 ") && it[2].startsWith("2 ") }
                .map { TleData(it[0], constellation, it[1], it[2]) }
                .filter { it.orbit != null }
    }
}
