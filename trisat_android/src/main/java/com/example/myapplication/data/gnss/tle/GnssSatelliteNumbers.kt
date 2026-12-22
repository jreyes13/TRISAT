package com.example.myapplication.data.gnss.tle

/**
 * The number a receiver gives to a satellite, from its name in the CelesTrak element sets.
 * The same tables are in `TleDownloader.swift`, `GnssSatelliteNumbers.cs` and `trisat_web/src/core/orbitMath.ts`.
 */
object GnssSatelliteNumbers {
    /** Galileo SV ID by GSAT number. European GNSS Service Centre, constellation information, 2026-12-22. */
    private val galileo = mapOf(
        101 to 11, 102 to 12, 103 to 19, 104 to 20, 201 to 18, 202 to 14, 203 to 26, 204 to 22, 205 to 24, 206 to 30,
        207 to 7, 208 to 8, 209 to 9, 210 to 1, 211 to 2, 212 to 3, 213 to 4, 214 to 5, 215 to 21, 216 to 25, 217 to 27,
        218 to 31, 219 to 36, 220 to 13, 221 to 15, 222 to 33, 223 to 34, 224 to 10, 225 to 29, 226 to 23, 227 to 6,
        232 to 16, 233 to 28, 234 to 32
    )

    /** Galileo satellites in orbit but out of service on that date ("NOT USABLE"). */
    val galileoOutOfService = setOf(1, 9, 14, 18, 22)

    /**
     * GLONASS orbital slot by satellite number. In December 2026 a ZED-F9P reported these slots within 1 degree of the
     * predicted satellite (1 and 13 within 5 degrees); 3 and 18 were not heard and come from the spacing inside the plane.
     * Spares without a slot (720 and 733 on 2026-12-22) are left out: they have no number.
     */
    private val glonass = mapOf(
        730 to 1, 747 to 2, 744 to 3, 759 to 4, 756 to 5, 704 to 6, 745 to 7, 703 to 8, 702 to 9, 723 to 10, 705 to 11,
        758 to 12, 721 to 13, 752 to 14, 757 to 15, 761 to 16, 751 to 17, 754 to 18, 707 to 19, 708 to 20, 755 to 21,
        706 to 22, 760 to 24
    )

    private val gsat = Regex("""GSAT(\d{4})""", RegexOption.IGNORE_CASE)
    private val prn = Regex("""PRN\s*(\d{1,2})""", RegexOption.IGNORE_CASE)
    private val glonassNumber = Regex("""\((\d{3})K?\)""", RegexOption.IGNORE_CASE)
    private val beidouNumber = Regex("""\(C(\d{1,2})\)""", RegexOption.IGNORE_CASE)

    /** Null when the name gives no number: a number is never made up from the order in the file or the catalogue number. */
    fun number(name: String, constellation: String): Int? = when (constellation) {
        "GALILEO" -> galileo[digits(gsat, name)]
        "GPS" -> digits(prn, name)
        "GLONASS" -> glonass[digits(glonassNumber, name)]
        "BEIDOU" -> digits(beidouNumber, name)
        else -> null
    }

    private fun digits(regex: Regex, text: String): Int? = regex.find(text)?.groupValues?.get(1)?.toInt()
}
