package com.faro.app.core

/**
 * Vigila la salud del bucle del servicio: si entre dos vueltas pasan más de [thresholdMs]
 * (Doze, ahorro de batería del fabricante, servicio congelado), devuelve cuánto duró el hueco.
 * El bucle espera 0,5–1 s, así que 5 s es claramente anómalo. Pura, para poder probarla.
 */
class GapWatch(private val thresholdMs: Long = 5_000L) {
    private var last = -1L
    var count = 0
        private set
    var lastGapMs = 0L
        private set

    /** Llamar en cada vuelta. Devuelve la duración del hueco (ms) si lo hubo, o null. */
    fun onTick(nowMs: Long): Long? {
        val prev = last
        last = nowMs
        if (prev < 0) return null
        val gap = nowMs - prev
        if (gap <= thresholdMs) return null
        count++
        lastGapMs = gap
        return gap
    }

    fun reset() { last = -1L; count = 0; lastGapMs = 0 }
}
