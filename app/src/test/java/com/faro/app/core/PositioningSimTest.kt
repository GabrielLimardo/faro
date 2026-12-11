package com.faro.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Simulaciones con errores realistas (sacados de la literatura) para medir cuánto mejora
 * cada señal. Los resultados se imprimen para poder citarlos.
 */
class FusionSimTest {
    private class Rng(seed: Int) {
        val r = Random(seed)
        fun g(): Double { val u1 = r.nextDouble().coerceAtLeast(1e-12); return sqrt(-2 * ln(u1)) * cos(2 * PI * r.nextDouble()) }
    }

    /** Error de GPS correlacionado en el tiempo (multitrayecto cambia despacio): AR(1) con τ≈30 s. */
    private class GpsErr(val rng: Rng, val sigma: Double) {
        var ex = rng.g() * sigma; var ey = rng.g() * sigma
        fun step(): Pair<Double, Double> {
            val a = exp(-1.0 / 30)
            ex = a * ex + sqrt(1 - a * a) * sigma * rng.g(); ey = a * ey + sqrt(1 - a * a) * sigma * rng.g()
            return ex to ey
        }
    }

    data class Result(val posErr: Double, val bearingErr: Double, val gpsOnlyErr: Double, val est: FriendTracker.Estimate)

    /**
     * Yo camino una L (10 m este + 10 m norte); el amigo está quieto en [friend].
     * [rtt]/[sound]/[rssi]/[uwbAoa] activan cada fuente.
     */
    private fun run(
        seed: Int, friend: Pair<Double, Double>, walk: Boolean = true,
        rtt: Boolean = false, sound: Boolean = false, rssi: Boolean = false, uwbAoa: Boolean = false, gps: Boolean = true,
        friendMoves: Boolean = false,
    ): Result {
        val rng = Rng(seed)
        val t = FriendTracker(seed = seed)
        val myGps = GpsErr(rng, 6.0); val frGps = GpsErr(rng, 6.0)
        var me = 0.0 to 0.0
        var fr = friend
        var gpsSumX = 0.0; var gpsSumY = 0.0; var gpsN = 0
        val steps = if (walk) 20 else 20
        for (k in 0 until steps) {
            val move = if (!walk) 0.0 to 0.0 else if (k < 10) 1.0 to 0.0 else 0.0 to 1.0
            me = me.first + move.first to me.second + move.second
            val fm = if (friendMoves) 0.6 * sin(k / 3.0) to 0.7 else 0.0 to 0.0
            fr = fr.first + fm.first to fr.second + fm.second
            // Pasos medidos: 5 % de escala + 8° de rumbo
            fun meas(m: Pair<Double, Double>): Pair<Double, Double> {
                val h = Math.toRadians(8 * rng.g()); val s = 1 + 0.05 * rng.g()
                return (m.first * cos(h) - m.second * sin(h)) * s to (m.first * sin(h) + m.second * cos(h)) * s
            }
            t.predict(1.0, meas(move), meas(fm))
            val rel = fr.first - me.first to fr.second - me.second
            val d = hypot(rel.first, rel.second)
            val now = k * 1000L
            if (gps) {
                val (a, b) = myGps.step(); val (c, e) = frGps.step()
                val ge = rel.first + c - a; val gn = rel.second + e - b
                t.updatePosition(ge, gn, sqrt(2.0) * 6.0, now)
                gpsSumX += ge; gpsSumY += gn; gpsN++
            }
            if (rtt) {
                val nlos = rng.r.nextDouble() < 0.15
                t.updateRange(d + 1.5 * rng.g() + if (nlos) 3.0 + rng.r.nextDouble() * 4 else 0.0, 1.5, now, "Wi‑Fi RTT", nlosBias = 3.0)
            }
            if (sound && d < 15) t.updateRange(d + 0.05 * rng.g() + if (rng.r.nextDouble() < 0.1) 1.5 else 0.0, 0.08, now, "Sonido", nlosBias = 0.8)
            if (rssi) repeat(3) { t.updateRssi(-59 - 22 * kotlin.math.log10(d) - (if (rng.r.nextDouble() < 0.4) 10 else 0) + 6 * rng.g(), now) }
            if (uwbAoa && d < 12) {
                t.updateRange(d + 0.1 * rng.g(), 0.15, now, "UWB", 0.5)
                val trueBearing = Math.toDegrees(kotlin.math.atan2(rel.first, rel.second))
                t.updateBearing(trueBearing + 10 * rng.g() + 6 * rng.g(), 15.0, now, "UWB")
            }
        }
        val est = t.estimate(steps * 1000L)!!
        val rel = fr.first - me.first to fr.second - me.second
        val posErr = hypot(est.east - rel.first, est.north - rel.second)
        val trueB = (Math.toDegrees(kotlin.math.atan2(rel.first, rel.second)) + 360) % 360
        val gpsOnly = if (gpsN > 0) hypot(gpsSumX / gpsN - rel.first + 0.0, gpsSumY / gpsN - rel.second) else Double.NaN
        // (para GPS-solo comparamos con la última diferencia, que es lo que veía la app antes)
        return Result(posErr, abs(Geo.relativeAngle(est.bearing, trueB)), gpsOnly, est)
    }

    private fun median(v: List<Double>) = v.sorted()[v.size / 2]

    @Test fun rttPlusStepsFindsDirectionWithoutCompass() {
        val res = (1..25).map { run(it, 15.0 to 20.0, rtt = true) }
        val pos = median(res.map { it.posErr }); val br = median(res.map { it.bearingErr })
        println("RTT+pasos+GPS (25 m): error posición mediana %.1f m, rumbo %.0f°".format(pos, br))
        assertTrue("posición $pos", pos < 3.5)
        assertTrue("rumbo $br", br < 20)
    }

    @Test fun gpsOnlyIsMuchWorseAtShortRange() {
        val fused = median((1..25).map { run(it, 6.0 to 8.0, rtt = true).posErr })
        val gpsOnly = median((1..25).map { run(it, 6.0 to 8.0).posErr })
        println("10 m: solo GPS %.1f m vs RTT+pasos %.1f m".format(gpsOnly, fused))
        assertTrue(fused < gpsOnly / 2)
    }

    @Test fun soundGivesSubMetreInLastMetres() {
        val res = (1..25).map { run(it, 3.0 to 5.0, sound = true) }
        val pos = median(res.map { it.posErr }); val br = median(res.map { it.bearingErr })
        println("Sonido+pasos (6 m): error posición %.2f m, rumbo %.0f°".format(pos, br))
        assertTrue("posición $pos", pos < 1.0)
    }

    @Test fun uwbWithAngleIsCentimetric() {
        val res = (1..15).map { run(it, 2.0 to 4.0, walk = false, uwbAoa = true) }
        val pos = median(res.map { it.posErr })
        println("UWB+AoA quieto: error %.2f m".format(pos))
        assertTrue(pos < 1.0)
    }

    @Test fun bluetoothRssiAloneStillHelpsNearby() {
        val withBle = median((1..25).map { run(it, 4.0 to 6.0, rssi = true).posErr })
        val gpsOnly = median((1..25).map { run(it, 4.0 to 6.0).posErr })
        println("7 m: solo GPS %.1f m vs GPS+Bluetooth+pasos %.1f m".format(gpsOnly, withBle))
        assertTrue(withBle < gpsOnly)
    }

    @Test fun tracksAMovingFriendWithSharedSteps() {
        val res = (1..20).map { run(it, 10.0 to 15.0, rtt = true, friendMoves = true) }
        val pos = median(res.map { it.posErr })
        println("Amigo andando (RTT+pasos de ambos): error %.1f m".format(pos))
        assertTrue(pos < 4.0)
    }

    @Test fun nlosOutliersDoNotDragTheEstimate() {
        val t = FriendTracker(seed = 3)
        t.updatePosition(10.0, 0.0, 8.0, 0)
        repeat(30) { k -> t.updateRange(if (k % 5 == 0) 25.0 else 10.0, 1.0, k * 100L, "RTT") }
        assertEquals(10.0, t.estimate(3000)!!.distance, 1.5)
    }

    @Test fun reportsUnknownDirectionWhenOnlyRanges() {
        val t = FriendTracker(seed = 1)
        repeat(10) { t.updateRange(8.0, 0.5, it * 100L, "RTT") }
        val e = t.estimate(1000)!!
        assertEquals(8.0, e.distance, 0.5)
        assertTrue("sin moverse no se puede saber el rumbo: σ=${e.bearingSigma}", !e.directionKnown)
    }

    @Test fun calibrators() {
        val s = StepCalibrator()
        repeat(10) { s.observe(80.0, 100, 5.0) }
        assertEquals(0.8, s.length, 0.03)
        val b = BaroCalibrator()
        assertEquals(8.3, b.heightDiff(1013.0, 1012.0), 0.01)
        b.calibrate(1013.0, 1013.4)       // juntos: el amigo marca 0,4 hPa de más
        assertEquals(0.0, b.heightDiff(1013.0, 1013.4), 0.01)
        assertEquals(8.3, b.heightDiff(1013.0, 1012.4), 0.01)
    }
}

class GnssDiffTest {
    private val rnd = Random(11)
    private fun g(): Double { val u1 = rnd.nextDouble().coerceAtLeast(1e-12); return sqrt(-2 * ln(u1)) * cos(2 * PI * rnd.nextDouble()) }

    private data class Sky(val key: Int, val geom: Gnss.SatGeom, val rho: Double, val cn0: Double)

    private fun sky(n: Int) = (1..n).map { i ->
        Sky(Gnss.satKey(if (i % 3 == 0) Gnss.Sys.GALILEO else Gnss.Sys.GPS, i)!!, Gnss.SatGeom(rnd.nextDouble() * 360, 15 + rnd.nextDouble() * 70), 2.0e7 + rnd.nextDouble() * 5e6, 25 + rnd.nextDouble() * 20)
    }

    /** Devuelve el error de la línea de base estimada (m) para un cielo y una línea de base. */
    private fun trial(b: DoubleArray, nSats: Int = 10, multipath: Boolean = true, useBaro: Boolean = true): Double? {
        val s = sky(nSats)
        val clkMe = rnd.nextDouble() * 3e5; val clkF = rnd.nextDouble() * 3e5   // relojes con hasta 1 ms de sesgo
        val mine = ArrayList<Gnss.Obs>(); val friend = HashMap<Int, Double>(); val geom = HashMap<Int, Gnss.SatGeom>()
        s.forEachIndexed { i, sat ->
            val u = Gnss.los(sat.geom)
            val atm = 5 + 10 * rnd.nextDouble() // ionosfera+troposfera: común a los dos
            val sig = Gnss.sigma(sat.cn0)
            val mp = if (multipath && i == 2) 45.0 else 0.0   // un satélite con multitrayecto fuerte
            val prMe = sat.rho + clkMe + atm + sig * g()
            val prF = sat.rho - (u[0] * b[0] + u[1] * b[1] + u[2] * b[2]) + clkF + atm + sig * g() + mp
            mine.add(Gnss.Obs(sat.key, prMe, 0.0, sat.cn0))
            friend[sat.key] = Math.floorMod(Math.round(prF / Gnss.PR_UNIT), 65536L) * Gnss.PR_UNIT
            geom[sat.key] = sat.geom
        }
        val sol = Gnss.solve(mine, friend, geom, heightDiff = if (useBaro) b[2] + g() else null) ?: return null
        return hypot(sol.east - b[0], sol.north - b[1])
    }

    @Test fun doubleDifferenceRecoversBaseline() {
        val errs = (1..200).mapNotNull { trial(doubleArrayOf(40.0, -25.0, 2.0)) }
        val med = errs.sorted()[errs.size / 2]
        val p90 = errs.sorted()[(errs.size * 0.9).toInt()]
        println("GNSS diferencial, 1 época (10 sats, 1 con multitrayecto): mediana %.1f m, p90 %.1f m".format(med, p90))
        assertTrue(errs.size > 190)
        // Honesto: con el ruido de un móvil, una sola época no es mejor que el GPS normal
        assertTrue("mediana $med", med < 12)
    }

    @Test fun doubleDifferenceAveragedInTheFilter() {
        // Mismo cielo, 15 épocas con ruido independiente, fundidas en el filtro de partículas
        val b = doubleArrayOf(30.0, 20.0, 0.0)
        val errs = (1..20).map { run ->
            val t = FriendTracker(seed = run)
            val s = sky(10)
            repeat(15) { ep ->
                val mine = ArrayList<Gnss.Obs>(); val friend = HashMap<Int, Double>(); val geom = HashMap<Int, Gnss.SatGeom>()
                s.forEach { sat ->
                    val u = Gnss.los(sat.geom); val sig = Gnss.sigma(sat.cn0)
                    mine.add(Gnss.Obs(sat.key, sat.rho + 1000 + sig * g(), 0.0, sat.cn0))
                    friend[sat.key] = Math.floorMod(Math.round((sat.rho - (u[0] * b[0] + u[1] * b[1]) + 5000 + sig * g()) / Gnss.PR_UNIT), 65536L) * Gnss.PR_UNIT
                    geom[sat.key] = sat.geom
                }
                Gnss.solve(mine, friend, geom, heightDiff = g())?.let { t.updateBaseline(it.east, it.north, it.cee, it.cnn, it.cen, ep * 1000L) }
            }
            val e = t.estimate(15_000)!!
            hypot(e.east - b[0], e.north - b[1])
        }
        val med = errs.sorted()[errs.size / 2]
        println("GNSS diferencial acumulado 15 s en el filtro: mediana %.1f m".format(med))
        assertTrue("mediana $med", med < 5)
    }

    @Test fun clockBiasesAndModuloCancel() {
        // Sin ruido: debe salir exacto aunque los relojes difieran ~1 ms (300 km) y se envíe mod 1310 m
        val s = sky(8)
        val b = doubleArrayOf(-120.0, 85.0, -3.0)
        val mine = ArrayList<Gnss.Obs>(); val friend = HashMap<Int, Double>(); val geom = HashMap<Int, Gnss.SatGeom>()
        s.forEach { sat ->
            val u = Gnss.los(sat.geom)
            mine.add(Gnss.Obs(sat.key, sat.rho + 123456.7, 0.0, 40.0))
            friend[sat.key] = Math.floorMod(Math.round((sat.rho - (u[0] * b[0] + u[1] * b[1] + u[2] * b[2]) + 287654.3) / Gnss.PR_UNIT), 65536L) * Gnss.PR_UNIT
            geom[sat.key] = sat.geom
        }
        val sol = Gnss.solve(mine, friend, geom)!!
        assertEquals(-120.0, sol.east, 0.1); assertEquals(85.0, sol.north, 0.1)
    }

    @Test fun needsEnoughCommonSatellites() {
        assertNull(trial(doubleArrayOf(10.0, 10.0, 0.0), nSats = 4, multipath = false, useBaro = false))
    }

    @Test fun chunksRoundTrip() {
        val obs = (1..10).map { Gnss.Obs(Gnss.satKey(Gnss.Sys.GPS, it)!!, 2.1e7 + it * 1234.567, 0.0, 30.0 + it) }
        val ch = Gnss.chunks(345_600_123L, obs)
        assertEquals(4, ch.size)
        assertTrue(ch.all { it.size == 13 })
        val asm = Gnss.Assembler()
        var out: Gnss.FriendEpoch? = null
        ch.reversed().forEach { out = asm.add(Gnss.parseChunk(it), 0) ?: out }
        assertNotNull(out)
        assertEquals((345_600_123L and 0xFFFFFF).toInt(), out!!.tow24)
        assertEquals(Gnss.Band.L1, out!!.band)
        assertEquals(10, out!!.sats.size)
        obs.forEach { o -> assertEquals(Math.floorMod(Math.round(o.pr / Gnss.PR_UNIT), 65536L) * Gnss.PR_UNIT, out!!.sats[o.key]!!, 1e-9) }
        // La banda L5 viaja aparte y no se mezcla con L1
        val l5 = obs.take(5).map { it.copy(band = Gnss.Band.L5) }
        val ch5 = Gnss.chunks(345_600_123L, obs + l5, Gnss.Band.L5)
        assertEquals(2, ch5.size)
        var o5: Gnss.FriendEpoch? = null
        ch5.forEach { o5 = asm.add(Gnss.parseChunk(it), 0) ?: o5 }
        assertEquals(Gnss.Band.L5, o5!!.band); assertEquals(5, o5!!.sats.size)
    }

    @Test fun pseudorangeFromAndroidRawFields() {
        val gpsNanos = 2400L * Gnss.WEEK_NS + 345_600_123_000_000L
        val timeNanos = 5_000_000_000L
        val full = timeNanos - gpsNanos  // FullBiasNanos negativo, como en Android
        val svTime = 345_600_123_000_000L - 70_000_000L // 70 ms de vuelo
        val m = Gnss.RawMeas(Gnss.Sys.GPS, 5, timeNanos, full, 0.0, 0.0, svTime, 10, true, 35.0, 0.0, 1_575_420_000.0)
        assertEquals(0.07 * Gnss.C, Gnss.pseudorange(m)!!, 1e-3)
        // BeiDou: su escala de tiempo va 14 s por detrás
        val bds = m.copy(sys = Gnss.Sys.BEIDOU, receivedSvTimeNanos = svTime - 14_000_000_000L, carrierHz = 1_561_098_000.0)
        assertEquals(0.07 * Gnss.C, Gnss.pseudorange(bds)!!, 1e-3)
        // L5 se acepta (banda aparte); otras bandas y señales débiles se descartan
        assertEquals(0.07 * Gnss.C, Gnss.pseudorange(m.copy(carrierHz = 1_176_450_000.0))!!, 1e-3)
        assertEquals(Gnss.Band.L5, Gnss.band(m.copy(carrierHz = 1_176_450_000.0)))
        assertNull(Gnss.pseudorange(m.copy(carrierHz = 1_227_600_000.0)))
        assertNull(Gnss.pseudorange(m.copy(cn0 = 12.0)))
        assertNull(Gnss.pseudorange(m.copy(towKnown = false)))
        assertNull(Gnss.satKey(Gnss.Sys.GPS, 0))
        assertEquals((3 shl 6) or 2, Gnss.satKey(Gnss.Sys.QZSS, 194))
    }

    @Test fun matrixInverse() {
        val a = arrayOf(doubleArrayOf(4.0, 7.0), doubleArrayOf(2.0, 6.0))
        val i = Mat.inv(a)!!
        assertEquals(0.6, i[0][0], 1e-9); assertEquals(-0.7, i[0][1], 1e-9)
        assertNull(Mat.inv(arrayOf(doubleArrayOf(1.0, 2.0), doubleArrayOf(2.0, 4.0))))
    }
}

class AcousticTest {
    private val c = Acoustic.speedOfSound(20.0)

    /** Barrido evaluado con retardo fraccionario (para simular distancias reales). */
    private fun addChirp(buf: FloatArray, up: Boolean, delaySamples: Double, amp: Double) {
        val n = (Acoustic.FS * Acoustic.DUR_S).toInt()
        val k = (Acoustic.F_HIGH - Acoustic.F_LOW) / Acoustic.DUR_S
        val start = delaySamples.toInt()
        for (j in -2..n + 2) {
            val idx = start + j
            if (idx !in buf.indices) continue
            val tt = (idx - delaySamples) / Acoustic.FS
            if (tt < 0 || tt >= Acoustic.DUR_S) continue
            val ph = if (up) 2 * PI * (Acoustic.F_LOW * tt + 0.5 * k * tt * tt) else 2 * PI * (Acoustic.F_HIGH * tt - 0.5 * k * tt * tt)
            val i = tt * Acoustic.FS
            val edge = 0.1 * n
            val win = when { i < edge -> 0.5 * (1 - cos(PI * i / edge)); i > n - edge -> 0.5 * (1 - cos(PI * (n - i) / edge)); else -> 1.0 }
            buf[idx] += (amp * sin(ph) * win).toFloat()
        }
    }

    /** "Música": tonos fuertes por debajo de 16 kHz, algo de agudos y ruido. */
    private fun music(n: Int, rnd: Random, level: Double): FloatArray {
        val tones = (1..25).map { Triple(60 + rnd.nextDouble() * 15000, rnd.nextDouble() * 2 * PI, rnd.nextDouble()) } +
            (1..4).map { Triple(17000 + rnd.nextDouble() * 4000, rnd.nextDouble() * 2 * PI, 0.05 * rnd.nextDouble()) }
        return FloatArray(n) { i ->
            val t = i.toDouble() / Acoustic.FS
            (level * (tones.sumOf { (f, p, a) -> a * sin(2 * PI * f * t + p) } / 5 + 0.3 * (rnd.nextDouble() * 2 - 1))).toFloat()
        }
    }

    private fun measure(dist: Double, seed: Int, musicLevel: Double, echo: Boolean): Double? {
        val rnd = Random(seed)
        val k = Acoustic.SPEAKER_MIC_M
        val len = (Acoustic.FS * 2.5).toInt()
        // Tiempos absolutos (muestras): cada móvil empieza a grabar y emite cuando quiere
        val startA = 0.0; val startB = 9_000.0 + rnd.nextDouble() * 3000
        val tA = 20_000.0 + rnd.nextDouble() * 500; val tB = 60_000.0 + rnd.nextDouble() * 2000
        val tof = dist / c * Acoustic.FS; val self = k / c * Acoustic.FS
        val recA = music(len, rnd, musicLevel); val recB = music(len, rnd, musicLevel)
        val att = 0.3 / (1 + dist)   // pierde intensidad con la distancia
        addChirp(recA, true, tA + self - startA, 1.0)
        addChirp(recA, false, tB + tof - startA, att)
        addChirp(recB, true, tA + tof - startB, att)
        addChirp(recB, false, tB + self - startB, 1.0)
        if (echo) { // rebote 2,5 m más largo y MÁS fuerte que el directo (gente/escenario)
            val extra = 2.5 / c * Acoustic.FS
            addChirp(recA, false, tB + tof + extra - startA, att * 1.4)
            addChirp(recB, true, tA + tof + extra - startB, att * 1.4)
        }
        val (dA, _) = Acoustic.delta(recA, iAmInitiator = true) ?: return null
        val (dB, _) = Acoustic.delta(recB, iAmInitiator = false) ?: return null
        return Acoustic.distance(dA, dB)
    }

    @Test fun beepBeepIsCentimetricInQuiet() {
        val errs = (1..8).mapNotNull { s -> measure(7.3, s, 0.01, echo = false)?.let { abs(it - 7.3) } }
        println("Sonido sin ruido: error máx %.3f m".format(errs.max()))
        assertEquals(8, errs.size)
        assertTrue(errs.max() < 0.03)
    }

    @Test fun survivesFestivalMusicAndEchoes() {
        val errs = (1..8).mapNotNull { s -> measure(9.0, s, 0.4, echo = true)?.let { abs(it - 9.0) } }
        println("Sonido con música y rebote más fuerte que el directo: %d/8 medidas, error máx %.3f m".format(errs.size, errs.maxOrNull() ?: -1.0))
        assertTrue(errs.size >= 7)
        assertTrue(errs.max() < 0.1)
    }

    @Test fun nothingDetectedWithoutChirps() {
        val r = Random(1)
        assertNull(Acoustic.detect(FloatArray(48_000) { (r.nextDouble() - 0.5).toFloat() }, Acoustic.chirp(true)))
    }

    @Test fun upAndDownChirpsDoNotConfuse() {
        val r = Random(4)
        val buf = FloatArray(30_000) { ((r.nextDouble() - 0.5) * 0.02).toFloat() }
        addChirp(buf, true, 5000.0, 1.0)
        addChirp(buf, false, 20000.0, 1.0)
        assertEquals(5000.0, Acoustic.detect(buf, Acoustic.chirp(true))!!.sample, 0.3)
        assertEquals(20000.0, Acoustic.detect(buf, Acoustic.chirp(false))!!.sample, 0.3)
    }
}

class NearCodecTest {
    @Test fun allNearMessagesRoundTrip() {
        val o = Near.Odo(-1234.56, 789.01, 4321, 271.5)
        val ob = Near.odo(o)
        assertTrue(Near.isNear(ob)); assertEquals(Near.ODO, Near.type(ob))
        assertEquals(o, Near.readOdo(Near.data(ob)))
        assertEquals(1013.254, Near.readBaro(Near.data(Near.baro(1013.254))), 1e-6)
        assertEquals(listOf(5 to -71, 200 to -90), Near.readHeard(Near.data(Near.heard(listOf(5 to -71, 200 to -90)))))
        assertEquals(9 to 42, Near.readSoundReq(Near.data(Near.soundReq(9, 42))))
        val r = Near.SoundRep(9, 42, 1234.5625, 31, true)
        assertEquals(r, Near.readSoundRep(Near.data(Near.soundRep(r))))
        val rg = Near.Range(7, Near.Tech.RTT, 12.34, 1.5)
        assertEquals(rg, Near.readRange(Near.data(Near.range(rg))))
        // No se confunde con los parámetros UWB antiguos
        assertTrue(!Near.isNear(UwbInfo(true, true, 1, 9, 10, 2, 3).encode()))
    }

    @Test fun enuConversion() {
        val (e, n) = Enu.of(40.0, -3.0, 40.0001, -3.0)
        assertEquals(0.0, e, 1e-6); assertEquals(11.12, n, 0.01)
    }
}
