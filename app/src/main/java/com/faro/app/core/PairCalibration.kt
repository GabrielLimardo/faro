package com.faro.app.core

import kotlin.math.log10

/**
 * Calibración automática de cada pareja de móviles. Dos móviles distintos difieren mucho
 * entre sí: el RSSI a 1 m puede variar ±10 dB según modelo y funda (= distancias ×3), el
 * Wi‑Fi RTT tiene un sesgo de chip de 0,5–3 m. Se aprende de dos maneras:
 *  1. Cuando pulsáis "¡Lo encontré!" estáis a ~0,8 m: lo medido en los últimos segundos
 *     se compara con esa distancia.
 *  2. Siempre que hay una distancia de referencia muy precisa (UWB o sonido, σ < 0,3 m),
 *     se usa como "verdad" para afinar el RSSI y el RTT medidos a la vez.
 * Se guarda por amigo y se aplica en el siguiente encuentro (y en el siguiente festival).
 */
class PairCalibration(
    var txAt1m: Double = DEFAULT_TX,
    var rttBias: Double = 0.0,
    var rssiSamples: Int = 0,
    var rttSamples: Int = 0,
) {
    val rssiCalibrated get() = rssiSamples >= 3
    val rttCalibrated get() = rttSamples >= 2

    private val recentRssi = ArrayDeque<Pair<Long, Double>>()
    private val recentRtt = ArrayDeque<Pair<Long, Double>>()

    fun onRssi(rssi: Double, nowMs: Long) { recentRssi.addLast(nowMs to rssi); trim(recentRssi, nowMs) }
    fun onRtt(meters: Double, nowMs: Long) { recentRtt.addLast(nowMs to meters); trim(recentRtt, nowMs) }

    private fun trim(q: ArrayDeque<Pair<Long, Double>>, nowMs: Long) {
        while (q.isNotEmpty() && nowMs - q.first().first > WINDOW_MS) q.removeFirst()
        while (q.size > 200) q.removeFirst()
    }

    /** RTT ya corregido con lo aprendido. */
    fun correctRtt(meters: Double) = (meters - rttBias).coerceAtLeast(0.0)

    /**
     * Hay una distancia conocida ([distance], p. ej. 0,8 m al encontrarse, o la del UWB).
     * Devuelve true si ha cambiado algo.
     */
    fun calibrateAt(distance: Double, nowMs: Long, weight: Double = 1.0): Boolean {
        var changed = false
        val rs = recentRssi.filter { nowMs - it.first < 15_000 }.map { it.second }.sorted()
        if (rs.size >= 3) {
            // Percentil 70: el cuerpo de alguien solo resta señal; la parte alta es la de visión directa
            val p = rs[(rs.size * 0.7).toInt().coerceAtMost(rs.size - 1)]
            val tx = (p + 10 * EXPONENT * log10(distance.coerceAtLeast(0.3))).coerceIn(-85.0, -35.0)
            txAt1m = blend(txAt1m, tx, rssiSamples, weight); rssiSamples++; changed = true
        }
        val rt = recentRtt.filter { nowMs - it.first < 15_000 }.map { it.second }.sorted()
        if (rt.size >= 2) {
            val bias = (rt[rt.size / 2] - distance).coerceIn(-4.0, 6.0)
            rttBias = blend(rttBias, bias, rttSamples, weight); rttSamples++; changed = true
        }
        return changed
    }

    /** Media creciente: las primeras calibraciones mandan, luego se va afinando despacio. */
    private fun blend(old: Double, new: Double, n: Int, weight: Double): Double {
        val k = (weight / (n + 1)).coerceIn(0.1, 1.0)
        return old + k * (new - old)
    }

    fun encode() = "%.2f;%.2f;%d;%d".format(java.util.Locale.ROOT, txAt1m, rttBias, rssiSamples, rttSamples)

    companion object {
        const val DEFAULT_TX = -59.0
        const val EXPONENT = 2.2
        const val WINDOW_MS = 20_000L

        fun decode(s: String?): PairCalibration? {
            val p = s?.split(";") ?: return null
            if (p.size < 4) return null
            return runCatching { PairCalibration(p[0].toDouble(), p[1].toDouble(), p[2].toInt(), p[3].toInt()) }.getOrNull()
        }
    }
}
