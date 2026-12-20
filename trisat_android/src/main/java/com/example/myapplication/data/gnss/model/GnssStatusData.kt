package com.example.myapplication.data.gnss.model

data class GnssStatusData(
    val satellites: List<SatelliteDetail> = emptyList(),
    val isMock: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis()
) {
    /** One entry per satellite, its strongest signal: [satellites] has one entry per signal (E1, E5...). */
    val strongestSignals: List<SatelliteDetail> by lazy {
        satellites.groupBy { it.constellation to it.svid }.values.map { signals -> signals.maxBy { it.cn0DbHz } }
    }

    val satelliteCount: Int
        get() = strongestSignals.size

    val usedInFixCount: Int
        get() = strongestSignals.count { it.usedInFix }

    val averageCn0DbHz: Float
        get() = if (satellites.isNotEmpty()) {
            strongestSignals.map { it.cn0DbHz }.average().toFloat()
        } else 0f

    val constellationCounts: Map<ConstellationType, Int>
        get() = strongestSignals.groupBy { it.constellation }
            .mapValues { it.value.size }
}
