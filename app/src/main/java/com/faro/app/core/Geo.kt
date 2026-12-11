package com.faro.app.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    private const val EARTH_RADIUS_M = 6_371_008.8

    /** Distancia en metros (haversine). */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1)
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Rumbo inicial 0..360 (0 = norte, 90 = este). */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** Ángulo que debe girar la flecha en pantalla: rumbo al objetivo menos hacia dónde miro. */
    fun relativeAngle(bearingToTarget: Double, heading: Double): Double =
        ((bearingToTarget - heading) % 360 + 540) % 360 - 180

    fun formatDistance(m: Double): String = when {
        m < 1000 -> "${m.roundToInt()} m"
        else -> "%.1f km".format(m / 1000)
    }

    fun formatAge(seconds: Long): String = when {
        seconds < 10 -> "ahora"
        seconds < 60 -> "hace $seconds s"
        seconds < 3600 -> "hace ${seconds / 60} min"
        else -> "hace ${seconds / 3600} h"
    }

    /** Media circular de ángulos (para suavizar la brújula sin saltos en 0/360). */
    fun smoothAngle(previous: Double, next: Double, alpha: Double): Double {
        val diff = relativeAngle(next, previous)
        return (previous + alpha * diff + 360) % 360
    }
}

/**
 * Estimación de distancia por intensidad de señal Bluetooth (modelo log-distancia)
 * con filtro de Kalman 1D para eliminar el ruido típico (±8 dB) de las multitudes.
 */
class RssiTracker(
    private val txPowerAt1m: Double = -59.0,
    private val pathLossExponent: Double = 2.7, // >2 por absorción de los cuerpos
) {
    private var estimate = Double.NaN
    private var errorCov = 1.0
    private val processNoise = 0.5
    private val measurementNoise = 16.0
    var lastUpdateMs = 0L
        private set

    fun add(rssi: Int, nowMs: Long): Double {
        if (estimate.isNaN() || nowMs - lastUpdateMs > 30_000) {
            estimate = rssi.toDouble()
            errorCov = 1.0
        } else {
            errorCov += processNoise
            val gain = errorCov / (errorCov + measurementNoise)
            estimate += gain * (rssi - estimate)
            errorCov *= (1 - gain)
        }
        lastUpdateMs = nowMs
        return estimate
    }

    val smoothedRssi: Double get() = estimate

    fun distanceMeters(): Double? =
        if (estimate.isNaN()) null else distanceFor(estimate)

    fun distanceFor(rssi: Double): Double =
        10.0.pow((txPowerAt1m - rssi) / (10 * pathLossExponent)).coerceIn(0.3, 150.0)

    /** 0 = frío (lejos), 1 = muy caliente (al lado). */
    fun warmth(): Float {
        if (estimate.isNaN()) return 0f
        return ((estimate + 100) / 55).toFloat().coerceIn(0f, 1f)
    }
}
