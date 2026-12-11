package com.faro.app.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Posición relativa de un amigo respecto a mí (este, norte en metros) estimada con un
 * filtro de partículas que fusiona TODAS las señales disponibles:
 *
 *  - GPS de cada móvil (diferencia de posiciones)            σ ≈ 5–15 m
 *  - GNSS diferencial con medidas brutas compartidas          σ ≈ 2–8 m (errores comunes anulados)
 *  - Distancias: UWB (±0,1 m), sonido BeepBeep (±0,05 m), Wi‑Fi RTT (±1–2 m), Bluetooth RSSI (log-normal)
 *  - Ángulos: UWB AoA, "Gira para localizar"
 *  - Mis pasos (PDR) y los del amigo (compartidos): desplazan las partículas
 *
 * La clave: mientras caminas, varias distancias medidas desde puntos distintos fijan la
 * dirección del amigo SIN brújula ni GPS ("apertura sintética" con tu propio recorrido).
 * Las medidas sin visión directa (cuerpos, escenarios) se modelan como mezcla robusta,
 * así un rebote no arrastra la estimación.
 */
class FriendTracker(private val n: Int = 1500, seed: Int = 7) {
    private val rnd = Random(seed)
    private val x = DoubleArray(n)
    private val y = DoubleArray(n)
    private val w = DoubleArray(n) { 1.0 / n }
    var initialized = false
        private set
    var lastUpdateMs = 0L
        private set
    private val sources = HashMap<String, Long>()

    data class Estimate(
        val east: Double,
        val north: Double,
        val distance: Double,
        val distanceSigma: Double,
        /** Rumbo absoluto (0 = norte) hacia el amigo. */
        val bearing: Double,
        /** Incertidumbre angular aproximada (grados, 1σ); 180 = no se sabe. */
        val bearingSigma: Double,
        /** Semiejes de la elipse de error (1σ, m). */
        val major: Double,
        val minor: Double,
        val sources: Set<String>,
    ) {
        val directionKnown get() = bearingSigma < 35
        /** Hay una distancia precisa (no solo GPS/Bluetooth): andar en L revela la dirección. */
        val hasPreciseRange get() = sources.any { it in PRECISE }
        /**
         * ¿Qué conviene enseñar?
         *  - dirección clara → flecha;
         *  - sin dirección pero con distancia precisa → "camina recto y gira" (triangula en segundos);
         *  - sin distancia precisa → flecha a la mejor estimación aunque sea dudosa: las vueltas
         *    en L solo sirven con distancias precisas; sin ellas el simulador mostró que hacían
         *    perder el doble de búsquedas delante del escenario.
         */
        val showArrow get() = directionKnown || !hasPreciseRange

        /**
         * ¿Merece la pena enseñar la estimación fusionada en vez de la flecha simple del GPS?
         * Solo si tiene algo que el GPS no tiene: una distancia precisa, una dirección medida
         * (luz, UWB, vuelta con Bluetooth), GNSS diferencial con fase, o es claramente más
         * estrecha. Con solo GPS + Bluetooth débil + pasos, el simulador mostró que la flecha
         * suavizada se "encasquilla" en un punto desviado y se encuentra MENOS que con la
         * flecha simple (33 % frente a 87 % delante del escenario).
         */
        val betterThanGps get() = hasPreciseRange || sources.any { it in DIRECTIONAL }
    }

    companion object {
        val PRECISE = setOf("UWB", "Wi‑Fi RTT", "Sonido", "Bluetooth CS")
        val DIRECTIONAL = setOf("Luz", "UWB", "Gira para localizar", "GNSS diferencial")
    }

    // ------------------------------------------------------------------ inicialización

    private fun initGaussian(e: Double, nn: Double, sigma: Double) {
        for (i in 0 until n) { x[i] = e + gauss() * sigma; y[i] = nn + gauss() * sigma; w[i] = 1.0 / n }
        initialized = true
    }

    private fun initRing(r: Double, sigma: Double) {
        for (i in 0 until n) {
            val a = rnd.nextDouble() * 2 * PI
            val rr = max(0.1, r + gauss() * sigma)
            x[i] = rr * sin(a); y[i] = rr * cos(a); w[i] = 1.0 / n
        }
        initialized = true
    }

    // ------------------------------------------------------------------ predicción

    /**
     * Avanza el tiempo [dt] s. [myMove] y [friendMove] son desplazamientos (este, norte) medidos
     * por pasos; si el del amigo no se conoce, se asume que puede andar en cualquier dirección.
     */
    fun predict(dt: Double, myMove: Pair<Double, Double>?, friendMove: Pair<Double, Double>?) {
        if (!initialized || dt <= 0) return
        val mx = myMove?.first ?: 0.0; val my = myMove?.second ?: 0.0
        val fx = friendMove?.first ?: 0.0; val fy = friendMove?.second ?: 0.0
        val myLen = hypot(mx, my); val fLen = hypot(fx, fy)
        // Error de pasos ~5 % de la distancia + ~10° de rumbo (≈ 17 % lateral)
        val qMe = 0.18 * myLen + 0.02
        val qFriend = if (friendMove != null) 0.18 * fLen + 0.02 else min(0.5 * dt, 3.0) + 0.02
        val q = sqrt(qMe * qMe + qFriend * qFriend)
        for (i in 0 until n) {
            x[i] += fx - mx + gauss() * q
            y[i] += fy - my + gauss() * q
        }
    }

    // ------------------------------------------------------------------ medidas

    /** Diferencia de posiciones absolutas (GPS de cada uno): media y σ por eje. */
    fun updatePosition(east: Double, north: Double, sigma: Double, nowMs: Long, tag: String = "GPS") {
        val s = max(sigma, 1.0)
        if (!initialized) { initGaussian(east, north, s); mark(tag, nowMs); return }
        val inv = 1.0 / (2 * s * s)
        reweight { i -> val dx = x[i] - east; val dy = y[i] - north; 0.97 * exp(-(dx * dx + dy * dy) * inv) + 0.03 * exp(-(dx * dx + dy * dy) * inv / 16) }
        mark(tag, nowMs)
    }

    /** Línea de base GNSS diferencial (covarianza completa 2×2). */
    fun updateBaseline(east: Double, north: Double, cee: Double, cnn: Double, cen: Double, nowMs: Long) {
        val det = cee * cnn - cen * cen
        if (det <= 1e-6) return updatePosition(east, north, sqrt(max(cee, cnn)), nowMs, "GNSS diferencial")
        if (!initialized) { initGaussian(east, north, sqrt(max(cee, cnn))); mark("GNSS diferencial", nowMs); return }
        val i11 = cnn / det; val i22 = cee / det; val i12 = -cen / det
        reweight { i ->
            val dx = x[i] - east; val dy = y[i] - north
            val m = dx * dx * i11 + 2 * dx * dy * i12 + dy * dy * i22
            0.95 * exp(-0.5 * m) + 0.05 * exp(-0.5 * m / 9)
        }
        mark("GNSS diferencial", nowMs)
    }

    /**
     * Distancia medida. [nlosBias] = cuánto más larga suele salir sin visión directa
     * (rebote en un cuerpo, escenario…). Mezcla: 85 % directa, 15 % rebote, 2 % basura.
     */
    fun updateRange(r: Double, sigma: Double, nowMs: Long, tag: String, nlosBias: Double = 1.0) {
        if (!initialized) { initRing(r, sigma + 0.5); mark(tag, nowMs); return }
        // Si una distancia precisa contradice TODAS las hipótesis (p. ej. venían de un RSSI
        // engañoso), recolocamos las partículas en el radio medido conservando su dirección.
        var best = Double.MAX_VALUE
        for (i in 0 until n) { val e = kotlin.math.abs(r - hypot(x[i], y[i])); if (e < best) best = e }
        if (best > 4 * sigma + nlosBias + 1) {
            for (i in 0 until n) {
                val a = atan2(x[i], y[i]); val rr = max(0.1, r + gauss() * sigma)
                x[i] = rr * sin(a); y[i] = rr * cos(a)
            }
        }
        val s2 = 2 * sigma * sigma
        val sn = sigma * 2 + nlosBias
        val sn2 = 2 * sn * sn
        reweight { i ->
            val d = hypot(x[i], y[i])
            val e1 = r - d
            val e2 = r - (d + nlosBias)
            0.85 * exp(-e1 * e1 / s2) / sigma + 0.13 * exp(-e2 * e2 / sn2) / sn + 0.02 / (r + 10)
        }
        mark(tag, nowMs)
    }

    /**
     * Intensidad Bluetooth (dBm). Modelo log-distancia con dos ramas: visión directa y
     * cuerpo en medio (≈ −10 dB). σ = 6 dB por el desvanecimiento en multitudes.
     */
    fun updateRssi(rssi: Double, nowMs: Long, txAt1m: Double = -59.0, exponent: Double = 2.2) {
        // El RSSI es demasiado ruidoso para arrancar el filtro: espera a GPS u otra distancia
        if (!initialized) return
        // Modelo asimétrico: entre la gente cada cuerpo resta 3–5 dB y pueden ser 10 o más,
        // así que una señal DÉBIL no prueba que esté lejos (puede haber gente en medio), pero
        // una señal FUERTE sí prueba que está cerca (nada hace que llegue más fuerte que en
        // visión directa). El RSSI funciona sobre todo como "como mucho está a X metros".
        // (El modelo simétrico anterior hacía que la fusión fuera peor que el GPS solo en
        // el simulador delante del escenario.)
        val s2 = 2 * 6.0 * 6.0
        reweight { i ->
            val d = max(hypot(x[i], y[i]), 0.3)
            val los = txAt1m - 10 * exponent * log10(d)
            val e = rssi - los
            if (e >= 0) exp(-e * e / s2) + 0.01
            else 0.3 * exp(-e * e / s2) + 0.25 * exp(-(e + 12) * (e + 12) / (2 * s2)) + (if (e > -40) 0.12 else 0.01)
        }
        mark("Bluetooth", nowMs)
    }

    /** Rumbo absoluto hacia el amigo (UWB AoA + mi brújula, o la vuelta de "Gira para localizar"). */
    fun updateBearing(bearingDeg: Double, sigmaDeg: Double, nowMs: Long, tag: String) {
        if (!initialized) return
        val kappa = 1.0 / (Math.toRadians(sigmaDeg).let { it * it })
        val b = Math.toRadians(bearingDeg)
        reweight { i ->
            val a = atan2(x[i], y[i])
            0.9 * exp(kappa * (cos(a - b) - 1)) + 0.1
        }
        mark(tag, nowMs)
    }

    private fun mark(tag: String, nowMs: Long) { sources[tag] = nowMs; lastUpdateMs = nowMs }

    // ------------------------------------------------------------------ remuestreo

    private inline fun reweight(lik: (Int) -> Double) {
        var sum = 0.0
        for (i in 0 until n) { w[i] *= lik(i); sum += w[i] }
        if (sum <= 1e-300 || sum.isNaN()) {
            // Medida incompatible con todo lo anterior: no se tira la información, se suaviza
            for (i in 0 until n) w[i] = 1.0 / n
            return
        }
        var ess = 0.0
        for (i in 0 until n) { w[i] /= sum; ess += w[i] * w[i] }
        if (1.0 / ess < n / 2) resample()
    }

    private fun resample() {
        val nx = DoubleArray(n); val ny = DoubleArray(n)
        val step = 1.0 / n
        var u = rnd.nextDouble() * step
        var c = w[0]; var j = 0
        for (i in 0 until n) {
            while (u > c && j < n - 1) { j++; c += w[j] }
            nx[i] = x[j]; ny[i] = y[j]
            u += step
        }
        // "Roughening": pequeña dispersión para no colapsar en pocas partículas
        val (sx, sy) = spread()
        val k = 0.04
        for (i in 0 until n) {
            x[i] = nx[i] + gauss() * (k * sx + 0.03)
            y[i] = ny[i] + gauss() * (k * sy + 0.03)
            w[i] = 1.0 / n
        }
    }

    private fun spread(): Pair<Double, Double> {
        var mx = 0.0; var my = 0.0
        for (i in 0 until n) { mx += w[i] * x[i]; my += w[i] * y[i] }
        var vx = 0.0; var vy = 0.0
        for (i in 0 until n) { vx += w[i] * (x[i] - mx) * (x[i] - mx); vy += w[i] * (y[i] - my) * (y[i] - my) }
        return sqrt(vx) to sqrt(vy)
    }

    // ------------------------------------------------------------------ resultado

    fun estimate(nowMs: Long, sourceWindowMs: Long = 30_000): Estimate? {
        if (!initialized) return null
        var mx = 0.0; var my = 0.0; var md = 0.0
        var cs = 0.0; var sn = 0.0
        for (i in 0 until n) {
            mx += w[i] * x[i]; my += w[i] * y[i]
            val d = hypot(x[i], y[i]); md += w[i] * d
            val a = atan2(x[i], y[i]); cs += w[i] * cos(a); sn += w[i] * sin(a)
        }
        var vd = 0.0; var cxx = 0.0; var cyy = 0.0; var cxy = 0.0
        for (i in 0 until n) {
            val d = hypot(x[i], y[i]); vd += w[i] * (d - md) * (d - md)
            val dx = x[i] - mx; val dy = y[i] - my
            cxx += w[i] * dx * dx; cyy += w[i] * dy * dy; cxy += w[i] * dx * dy
        }
        // Rumbo: media circular (resiste distribuciones en anillo mejor que la media cartesiana)
        val rbar = hypot(cs, sn).coerceIn(1e-9, 1.0)
        val bearing = (Math.toDegrees(atan2(sn, cs)) + 360) % 360
        val circStd = if (rbar > 0.999) Math.toDegrees(sqrt(2 * (1 - rbar))) else Math.toDegrees(sqrt(-2 * ln(rbar)))
        val tr = cxx + cyy
        val disc = sqrt(max(0.0, (cxx - cyy) * (cxx - cyy) / 4 + cxy * cxy))
        val l1 = tr / 2 + disc; val l2 = max(0.0, tr / 2 - disc)
        return Estimate(
            east = mx, north = my, distance = md, distanceSigma = sqrt(vd),
            bearing = bearing, bearingSigma = min(180.0, circStd),
            major = sqrt(l1), minor = sqrt(l2),
            sources = sources.filter { nowMs - it.value < sourceWindowMs }.keys,
        )
    }

    private fun gauss(): Double {
        // Box–Muller
        val u1 = rnd.nextDouble().coerceAtLeast(1e-12); val u2 = rnd.nextDouble()
        return sqrt(-2 * ln(u1)) * cos(2 * PI * u2)
    }
}

/**
 * Calibración de la longitud de paso con el GPS: cuando andas en línea recta con buena
 * señal, se compara la distancia GPS con los pasos dados (error típico de PDR: 2–5 %).
 */
class StepCalibrator(private var stepLength: Double = 0.72) {
    val length get() = stepLength

    fun observe(gpsDistance: Double, steps: Int, gpsAccuracy: Double) {
        if (steps < 30 || gpsDistance < 25 || gpsAccuracy > 12) return
        val l = (gpsDistance / steps).coerceIn(0.45, 1.05)
        stepLength = 0.8 * stepLength + 0.2 * l
    }
}

/**
 * Diferencia de altura por barómetro. Dos móviles juntos pueden diferir el equivalente a
 * una planta entera (sesgo de fábrica), así que se calibra el sesgo cuando se sabe que
 * estáis juntos (UWB/sonido/"¡Lo encontré!").
 */
class BaroCalibrator {
    private var offsetHpa: Double? = null

    /** Llamar cuando sabemos que los dos móviles están a la misma altura (< 1 m). */
    fun calibrate(myHpa: Double, friendHpa: Double) { offsetHpa = friendHpa - myHpa }

    val calibrated get() = offsetHpa != null

    /** Metros que el amigo está por encima de mí (positivo = más arriba). ≈ 8,3 m por hPa a nivel del mar. */
    fun heightDiff(myHpa: Double, friendHpa: Double): Double {
        val dp = friendHpa - myHpa - (offsetHpa ?: 0.0)
        return -dp * 8.3
    }
}
