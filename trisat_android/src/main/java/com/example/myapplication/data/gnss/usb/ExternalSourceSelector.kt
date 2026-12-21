package com.example.myapplication.data.gnss.usb

/** The external receivers Android reads in External Receiver mode. */
enum class ExternalSource(val label: String) { USB("USB receiver"), WIFI("Wi-Fi receiver") }

/**
 * Chooses which external receiver feeds the OSNMA session (audit F24). USB has priority, but only while it is
 * actually delivering frames: an open USB receiver that has been silent for [UsbReceiverState.STALE_MS] no longer
 * hides the Wi-Fi receiver. The two are never mixed: when the source that is accepted changes, [select] says so,
 * and the caller resets the session's signal state before using the new source's data.
 */
class ExternalSourceSelector {
    data class Decision(val accept: Boolean, val sourceChanged: Boolean)

    @Volatile
    var active: ExternalSource? = null
        private set

    @Synchronized
    fun select(source: ExternalSource, usbReceiving: Boolean): Decision {
        if (source == ExternalSource.WIFI && usbReceiving) return Decision(accept = false, sourceChanged = false)
        val changed = active != null && active != source
        active = source
        return Decision(accept = true, sourceChanged = changed)
    }

    @Synchronized
    fun reset() {
        active = null
    }
}
