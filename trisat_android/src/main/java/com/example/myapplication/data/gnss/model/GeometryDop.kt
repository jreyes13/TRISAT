package com.example.myapplication.data.gnss.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Dilution of precision from the directions of the satellites alone (unit weights, one receiver clock). */
data class GeometryDop(val pdop: Double, val hdop: Double, val vdop: Double) {
    companion object {
        /** The satellites used in the fix, or those above 10 degrees when the receiver names fewer than four. */
        fun of(satellites: List<SatelliteDetail>): GeometryDop? {
            val placed = satellites.filter { it.elevationDegrees > 0f }
            val used = placed.filter { it.usedInFix }
            val sats = if (used.size >= 4) used else placed.filter { it.elevationDegrees > 10f }
            if (sats.size < 4) return null
            val n = Array(4) { DoubleArray(4) }
            for (sat in sats) {
                val el = Math.toRadians(sat.elevationDegrees.toDouble())
                val az = Math.toRadians(sat.azimuthDegrees.toDouble())
                val row = doubleArrayOf(cos(el) * sin(az), cos(el) * cos(az), sin(el), 1.0)
                for (r in 0 until 4) for (c in 0 until 4) n[r][c] += row[r] * row[c]
            }
            val q = inverse(n) ?: return null
            val horizontal = q[0][0] + q[1][1]
            val vertical = q[2][2]
            if (!(horizontal > 0 && vertical > 0 && horizontal + vertical < 1e4)) return null
            return GeometryDop(sqrt(horizontal + vertical), sqrt(horizontal), sqrt(vertical))
        }

        /** Gauss-Jordan with partial pivoting; null when the matrix is singular. */
        private fun inverse(matrix: Array<DoubleArray>): Array<DoubleArray>? {
            val a = Array(4) { r -> DoubleArray(8) { c -> if (c < 4) matrix[r][c] else if (c - 4 == r) 1.0 else 0.0 } }
            for (col in 0 until 4) {
                val pivot = (col until 4).maxBy { abs(a[it][col]) }
                if (abs(a[pivot][col]) < 1e-12) return null
                val swap = a[col]; a[col] = a[pivot]; a[pivot] = swap
                val p = a[col][col]
                for (c in 0 until 8) a[col][c] /= p
                for (r in 0 until 4) if (r != col) {
                    val f = a[r][col]
                    for (c in 0 until 8) a[r][c] -= f * a[col][c]
                }
            }
            return Array(4) { r -> a[r].copyOfRange(4, 8) }
        }
    }
}
