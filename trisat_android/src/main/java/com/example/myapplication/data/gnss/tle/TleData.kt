package com.example.myapplication.data.gnss.tle

/** One satellite of a CelesTrak element set (TLE). */
class TleData(val name: String, val constellation: String, val line1: String, val line2: String) {
    /** The number receivers use (PRN, SV ID or GLONASS slot); null when the satellite has none. */
    val number: Int? = GnssSatelliteNumbers.number(name, constellation)

    /** Null when the two lines are damaged or describe another kind of orbit. */
    val orbit: Sgp4DeepSpace? = Sgp4DeepSpace.parse(line1, line2)
}
