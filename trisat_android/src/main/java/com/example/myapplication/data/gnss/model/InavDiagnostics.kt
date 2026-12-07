package com.example.myapplication.data.gnss.model

/**
 * Field-test counters for Galileo I/NAV reception through Android GnssNavigationMessage (TYPE_GAL_I).
 * They tell apart the three ways a phone can fail OSNMA: no I/NAV pages at all, pages that do not
 * pass CRC-24Q, and CRC-valid pages whose 40-bit OSNMA field is always zero (chipset strips it).
 */
data class InavDiagnostics(
    val pagesReceived: Int = 0,
    val unparsedPages: Int = 0,
    val crcValidPages: Int = 0,
    val nonZeroOsnmaPages: Int = 0,
    val lastPayloadBytes: Int = 0,
    val satellitesWithOsnma: Set<Int> = emptySet(),
    val lastOsnmaSvid: Int? = null,
    val lastOsnma40Hex: String? = null
) {
    val verdict: InavVerdict
        get() = when {
            pagesReceived == 0 -> InavVerdict.NO_PAGES
            crcValidPages == 0 -> InavVerdict.CRC_FAILING
            nonZeroOsnmaPages == 0 -> InavVerdict.OSNMA_FIELD_EMPTY
            else -> InavVerdict.OSNMA_RECEIVED
        }
}

enum class InavVerdict(val label: String, val explanation: String) {
    NO_PAGES(
        "NO I/NAV DETECTED",
        "No Galileo I/NAV pages yet. Go outdoors under open sky and wait 1-2 minutes. If nothing arrives, this phone does not expose navigation messages."
    ),
    CRC_FAILING(
        "I/NAV · CRC FAILING",
        "Pages arrive but none passes CRC-24Q. Check the payload size below: Android documents 29 bytes (228 bits) per page."
    ),
    OSNMA_FIELD_EMPTY(
        "I/NAV OK · OSNMA ZERO",
        "Pages pass CRC but the 40-bit OSNMA field is always zero. The chipset or firmware is not forwarding OSNMA bits (or Galileo is not broadcasting OSNMA right now)."
    ),
    OSNMA_RECEIVED(
        "OSNMA BITS RECEIVED",
        "CRC-valid pages with non-zero OSNMA bits. This phone can feed OSNMA verification."
    )
}
