package com.faro.app.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Cuándo se puede fiar uno de la dirección que da el GPS.
 * Cada GPS se equivoca unos metros; si la suma de errores es parecida a la distancia,
 * la flecha apuntaría a cualquier sitio. En ese caso es mejor decirlo y usar otra técnica.
 */
object Direction {
    /** Velocidad media supuesta del amigo para envejecer su posición (pasear entre gente). */
    private const val DRIFT_M_PER_S = 0.3

    fun uncertaintyMeters(myAccuracy: Double, friendAccuracy: Double, friendAgeSeconds: Long): Double =
        myAccuracy + friendAccuracy + min(friendAgeSeconds.coerceAtLeast(0), 600) * DRIFT_M_PER_S

    /** La dirección es fiable si la distancia es claramente mayor que la incertidumbre. */
    fun reliable(distance: Double, uncertainty: Double): Boolean = distance > 1.5 * uncertainty && distance > 8

    /** Error angular aproximado (grados) de la flecha GPS, para mostrar un "cono". */
    fun angularErrorDeg(distance: Double, uncertainty: Double): Double =
        if (distance <= uncertainty) 180.0 else Math.toDegrees(kotlin.math.asin(uncertainty / distance))
}

/**
 * Media ponderada de varias lecturas de GPS cuando estás quieto: con 5 lecturas el error
 * baja aproximadamente a la mitad. Peso = 1 / precisión².
 */
object FixAverager {
    data class Sample(val lat: Double, val lon: Double, val accuracy: Double)

    fun average(samples: List<Sample>): Sample? {
        if (samples.isEmpty()) return null
        var wSum = 0.0; var lat = 0.0; var lon = 0.0
        samples.forEach { s ->
            val w = 1.0 / max(s.accuracy, 1.0).let { it * it }
            wSum += w; lat += s.lat * w; lon += s.lon * w
        }
        return Sample(lat / wSum, lon / wSum, max(2.0, 1.0 / sqrt(wSum)))
    }
}

/**
 * "Gira para localizar": con el móvil delante del pecho, tu propio cuerpo bloquea la señal
 * Bluetooth que llega por detrás (10–15 dB). Si das una vuelta despacio, la señal es más
 * fuerte cuando miras hacia tu amigo. Sirve a pocos metros, justo donde el GPS no sirve.
 */
class BleSweep(private val sectors: Int = 12) {
    private val sum = DoubleArray(sectors)
    private val count = IntArray(sectors)
    private val max = DoubleArray(sectors) { Double.NEGATIVE_INFINITY }

    data class Result(val bearing: Double, val confidenceDb: Double, val coverage: Int)

    fun add(headingDeg: Double, rssi: Int) {
        val i = (((headingDeg % 360 + 360) % 360) / (360.0 / sectors)).toInt().coerceIn(0, sectors - 1)
        sum[i] += rssi; count[i]++
        max[i] = maxOf(max[i], rssi.toDouble())
    }

    /** Sectores (de [sectors]) con al menos una medida: para la barra de progreso. */
    val coverage: Int get() = count.count { it > 0 }
    val samples: Int get() = count.sum()

    fun result(minCoverage: Int = sectors * 3 / 4): Result? {
        if (coverage < minCoverage) return null
        // Valor por sector: mezcla de media y máximo (el máximo resiste mejor el ruido de las multitudes)
        val v = DoubleArray(sectors) { i -> if (count[i] == 0) Double.NaN else 0.5 * (sum[i] / count[i]) + 0.5 * max[i] }
        // Suavizado circular con los vecinos
        val sm = DoubleArray(sectors) { i ->
            val vals = listOf(v[(i - 1 + sectors) % sectors] to 0.25, v[i] to 0.5, v[(i + 1) % sectors] to 0.25).filter { !it.first.isNaN() }
            if (vals.isEmpty()) Double.NaN else vals.sumOf { it.first * it.second } / vals.sumOf { it.second }
        }
        val valid = sm.withIndex().filter { !it.value.isNaN() }
        val best = valid.maxByOrNull { it.value } ?: return null
        val sorted = valid.map { it.value }.sorted()
        val median = sorted[sorted.size / 2]
        // Afinar el ángulo con la media vectorial ponderada del sector ganador y sus vecinos
        var x = 0.0; var y = 0.0
        for (d in -1..1) {
            val j = (best.index + d + sectors) % sectors
            if (sm[j].isNaN()) continue
            val w = max(0.0, sm[j] - median) + 0.01
            val ang = Math.toRadians((j + 0.5) * 360.0 / sectors)
            x += cos(ang) * w; y += sin(ang) * w
        }
        val bearing = (Math.toDegrees(atan2(y, x)) + 360) % 360
        return Result(bearing, best.value - median, coverage)
    }

    companion object {
        /** Por debajo de esta diferencia la vuelta no es concluyente (demasiado ruido o rebotes). */
        const val MIN_CONFIDENCE_DB = 4.0

        fun angleDiff(a: Double, b: Double) = abs(Geo.relativeAngle(a, b))
    }
}
