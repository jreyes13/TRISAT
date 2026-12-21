package com.example.myapplication

import com.example.myapplication.data.gnss.usb.ExternalSource
import com.example.myapplication.data.gnss.usb.ExternalSourceSelector
import com.example.myapplication.data.gnss.usb.UsbReceiverState
import com.example.myapplication.data.gnss.usb.UsbReceiverStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit F24: an open USB link is not proof of data, and a silent one must not hide the Wi-Fi receiver. */
class ExternalSourceSelectorTest {
    private val t0 = 1_797_000_000_000L
    private val open = UsbReceiverState(status = UsbReceiverStatus.STREAMING, openedAtMillis = t0)

    @Test
    fun anOpenLinkWithoutAFirstFrameIsNotReceiving() {
        assertFalse(open.isReceiving(t0 + 100))
        assertTrue(open.linkText(t0 + 2_000).startsWith("Open · no data received yet"))
    }

    @Test
    fun receivingLastsUntilTheLinkHasBeenSilentForFiveSeconds() {
        val fed = open.copy(lastFrameAtMillis = t0 + 1_000)
        assertTrue(fed.isReceiving(t0 + 1_000 + UsbReceiverState.STALE_MS))
        assertTrue(fed.linkText(t0 + 1_400).startsWith("Open · receiving (last frame 0.4 s ago)"))
        assertFalse(fed.isReceiving(t0 + 1_001 + UsbReceiverState.STALE_MS))
        assertEquals("Open · no data for 12 s", fed.linkText(t0 + 13_000))
    }

    @Test
    fun aDisconnectedLinkIsNeverReceiving() {
        val gone = open.copy(status = UsbReceiverStatus.NO_DEVICE, lastFrameAtMillis = t0)
        assertFalse(gone.isReceiving(t0))
        assertEquals(UsbReceiverStatus.NO_DEVICE.label, gone.linkText(t0))
    }

    @Test
    fun wifiIsUsedOnlyWhileUsbIsSilent_andEveryChangeOfSourceIsReported() {
        val selector = ExternalSourceSelector()
        // USB delivering: Wi-Fi is ignored
        assertEquals(ExternalSourceSelector.Decision(true, false), selector.select(ExternalSource.USB, usbReceiving = true))
        assertEquals(ExternalSourceSelector.Decision(false, false), selector.select(ExternalSource.WIFI, usbReceiving = true))
        // USB silent: Wi-Fi takes over, and the change is reported so the signal state is reset
        assertEquals(ExternalSourceSelector.Decision(true, true), selector.select(ExternalSource.WIFI, usbReceiving = false))
        assertEquals(ExternalSourceSelector.Decision(true, false), selector.select(ExternalSource.WIFI, usbReceiving = false))
        // USB back: it has priority again
        assertEquals(ExternalSourceSelector.Decision(true, true), selector.select(ExternalSource.USB, usbReceiving = true))
        assertEquals(ExternalSourceSelector.Decision(false, false), selector.select(ExternalSource.WIFI, usbReceiving = true))
        selector.reset()
        assertEquals(ExternalSourceSelector.Decision(true, false), selector.select(ExternalSource.WIFI, usbReceiving = false))
    }
}
