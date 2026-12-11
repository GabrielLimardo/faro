package com.faro.app.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Validación con DATOS REALES de un móvil Android (no simulados): registro público de
 * Google (gps-measurement-tools, Apache 2.0) grabado con un Nexus en un punto medido
 * (Charleston Park, 37.422578, −122.081678), más las efemérides GPS de ese día (NASA CDDIS).
 *
 * 1) Posición absoluta con NUESTRAS pseudodistancias: si la conversión de los campos
 *    brutos de Android estuviera mal, el error sería de kilómetros.
 * 2) "Línea de base cero" real: se parte el registro en dos mitades independientes y se
 *    trata la segunda como si fuera "el amigo" en el mismo sitio. Lo que sale de la doble
 *    diferencia es ruido y multitrayecto reales de un móvil, sin y con suavizado.
 */
class RealGnssLogTest {
    private val truthLat = 37.422578; private val truthLon = -122.081678; private val truthH = -28.0

    // ------------------------------------------------------------------ efemérides GPS (RINEX 2)
    private class Eph(
        val prn: Int, val toc: Double, val af0: Double, val af1: Double, val af2: Double,
        val crs: Double, val dn: Double, val m0: Double, val cuc: Double, val e: Double, val cus: Double, val sqrtA: Double,
        val toe: Double, val cic: Double, val omg0: Double, val cis: Double, val i0: Double, val crc: Double, val w: Double,
        val omgDot: Double, val idot: Double, val health: Double, val tgd: Double,
    )

    private fun res(name: String) = javaClass.classLoader!!.getResourceAsStream("gnss/$name")!!.bufferedReader().readLines()

    private fun d(s: String) = s.trim().replace('D', 'E').toDouble()

    private fun sow(y: Int, mo: Int, dd: Int, h: Int, mi: Int, sec: Double): Double {
        val t = LocalDateTime.of(y, mo, dd, h, mi).toEpochSecond(ZoneOffset.UTC) - LocalDateTime.of(1980, 1, 6, 0, 0).toEpochSecond(ZoneOffset.UTC)
        return Math.floorMod(t, 604_800L) + sec
    }

    private fun loadEph(): List<Eph> {
        val l = res("hour2350.16n")
        val start = l.indexOfFirst { it.contains("END OF HEADER") } + 1
        val out = ArrayList<Eph>()
        var i = start
        while (i + 7 < l.size) {
            val h = l[i]
            val prn = h.substring(0, 2).trim().toInt()
            val yy = h.substring(2, 5).trim().toInt(); val mo = h.substring(5, 8).trim().toInt(); val dd = h.substring(8, 11).trim().toInt()
            val hh = h.substring(11, 14).trim().toInt(); val mi = h.substring(14, 17).trim().toInt(); val ss = h.substring(17, 22).trim().toDouble()
            val v = ArrayList<Double>()
            v += d(h.substring(22, 41)); v += d(h.substring(41, 60)); v += d(h.substring(60, 79))
            for (k in 1..7) { val r = l[i + k].padEnd(80); for (c in 0 until 4) { val f = r.substring(3 + 19 * c, 22 + 19 * c); v += if (f.isBlank()) 0.0 else d(f) } }
            // v: af0 af1 af2 | IODE crs dn m0 | cuc e cus sqrtA | toe cic omg0 cis | i0 crc w omgDot | idot … | acc health tgd iodc | …
            out += Eph(prn, sow(2000 + yy, mo, dd, hh, mi, ss), v[0], v[1], v[2], v[4], v[5], v[6], v[7], v[8], v[9], v[10],
                v[11], v[12], v[13], v[14], v[15], v[16], v[17], v[18], v[19], v[24], v[25])
            i += 8
        }
        return out
    }

    /** Posición ECEF del satélite y corrección de su reloj (s) en el instante de emisión t (s de la semana). */
    private fun satPos(e: Eph, t: Double): Pair<DoubleArray, Double> {
        val mu = 3.986005e14; val we = 7.2921151467e-5
        val a = e.sqrtA * e.sqrtA
        var tk = t - e.toe; if (tk > 302400) tk -= 604800; if (tk < -302400) tk += 604800
        val n = sqrt(mu / (a * a * a)) + e.dn
        val m = e.m0 + n * tk
        var ek = m; repeat(10) { ek = m + e.e * sin(ek) }
        val nu = atan2(sqrt(1 - e.e * e.e) * sin(ek), cos(ek) - e.e)
        val phi = nu + e.w
        val u = phi + e.cus * sin(2 * phi) + e.cuc * cos(2 * phi)
        val r = a * (1 - e.e * cos(ek)) + e.crs * sin(2 * phi) + e.crc * cos(2 * phi)
        val inc = e.i0 + e.idot * tk + e.cis * sin(2 * phi) + e.cic * cos(2 * phi)
        val om = e.omg0 + (e.omgDot - we) * tk - we * e.toe
        val x = r * cos(u); val y = r * sin(u)
        val pos = doubleArrayOf(x * cos(om) - y * cos(inc) * sin(om), x * sin(om) + y * cos(inc) * cos(om), y * sin(inc))
        var dtc = t - e.toc; if (dtc > 302400) dtc -= 604800; if (dtc < -302400) dtc += 604800
        val rel = -4.442807633e-10 * e.e * e.sqrtA * sin(ek)
        return pos to (e.af0 + e.af1 * dtc + e.af2 * dtc * dtc + rel - e.tgd)
    }

    private fun ecef(lat: Double, lon: Double, h: Double): DoubleArray {
        val a = 6378137.0; val f = 1 / 298.257223563; val e2 = f * (2 - f)
        val la = Math.toRadians(lat); val lo = Math.toRadians(lon)
        val nn = a / sqrt(1 - e2 * sin(la) * sin(la))
        return doubleArrayOf((nn + h) * cos(la) * cos(lo), (nn + h) * cos(la) * sin(lo), (nn * (1 - e2) + h) * sin(la))
    }

    private fun enuOf(ref: DoubleArray, lat: Double, lon: Double, p: DoubleArray): DoubleArray {
        val la = Math.toRadians(lat); val lo = Math.toRadians(lon)
        val dx = p[0] - ref[0]; val dy = p[1] - ref[1]; val dz = p[2] - ref[2]
        return doubleArrayOf(-sin(lo) * dx + cos(lo) * dy,
            -sin(la) * cos(lo) * dx - sin(la) * sin(lo) * dy + cos(la) * dz,
            cos(la) * cos(lo) * dx + cos(la) * sin(lo) * dy + sin(la) * dz)
    }

    // ------------------------------------------------------------------ registro del móvil
    private fun loadEpochs(): List<Pair<Long, List<Gnss.Obs>>> {
        val byTime = LinkedHashMap<Long, MutableList<Gnss.RawMeas>>()
        for (line in res("pseudoranges_log_2016_08_22_14_45_50.txt")) {
            if (!line.startsWith("Raw,")) continue
            val c = line.split(",")
            if (c[28].trim() != "1") continue   // solo GPS: hay efemérides para GPS
            fun dbl(i: Int) = c[i].trim().takeIf { it.isNotEmpty() }?.toDouble()
            val state = c[13].trim().toInt(); val adrSt = c[19].trim().toInt()
            val m = Gnss.RawMeas(
                Gnss.Sys.GPS, c[11].trim().toInt(), c[2].trim().toLong(), c[5].trim().toLong(), dbl(6) ?: 0.0, dbl(12) ?: 0.0,
                c[14].trim().toLong(), c[15].trim().toLong(), (state and 1) != 0 && (state and 8) != 0, dbl(16)!!, dbl(17)!!, dbl(22),
                dbl(20), (adrSt and 1) != 0 && (adrSt and 6) == 0,
            )
            byTime.getOrPut(m.timeNanos) { ArrayList() } += m
        }
        return byTime.values.mapNotNull { Gnss.epoch(it) }
    }

    private class Model(val geomRange: Map<Int, Double>, val satClk: Map<Int, Double>, val azel: Map<Int, Gnss.SatGeom>, val iono: Map<Int, Double>)

    /** Distancia geométrica (con Sagnac) + reloj del satélite, y acimut/elevación, vistos desde la verdad. */
    private fun model(eph: List<Eph>, towMs: Long, obs: List<Gnss.Obs>): Model {
        val rx = ecef(truthLat, truthLon, truthH)
        val g = HashMap<Int, Double>(); val clk = HashMap<Int, Double>(); val ae = HashMap<Int, Gnss.SatGeom>(); val io = HashMap<Int, Double>()
        val tRx = towMs / 1000.0
        for (o in obs) {
            val prn = o.key and 0x3F
            val e = eph.filter { it.prn == prn && it.health == 0.0 }.minByOrNull { abs(it.toe - tRx) } ?: continue
            var tau = 0.075
            var p = DoubleArray(3); var dts = 0.0
            repeat(3) {
                val (pp, dc) = satPos(e, tRx - tau); dts = dc
                val th = 7.2921151467e-5 * tau
                p = doubleArrayOf(pp[0] * cos(th) + pp[1] * sin(th), -pp[0] * sin(th) + pp[1] * cos(th), pp[2])
                tau = sqrt((p[0] - rx[0]).let { it * it } + (p[1] - rx[1]).let { it * it } + (p[2] - rx[2]).let { it * it }) / Gnss.C
            }
            val enu = enuOf(rx, truthLat, truthLon, p)
            val rng = sqrt(enu[0] * enu[0] + enu[1] * enu[1] + enu[2] * enu[2])
            val el = Math.toDegrees(asin(enu[2] / rng)); val az = (Math.toDegrees(atan2(enu[0], enu[1])) + 360) % 360
            g[o.key] = rng; clk[o.key] = dts * Gnss.C; ae[o.key] = Gnss.SatGeom(az, el)
            io[o.key] = 2.3 / sin(Math.toRadians(el + 2.5)) + 5.0 / sqrt(1 - (cos(Math.toRadians(el)) * 0.95).let { it * it }) // tropo + iono aprox.
        }
        return Model(g, clk, ae, io)
    }

    /** Posición por mínimos cuadrados (este, norte respecto a la verdad). */
    private fun spp(obs: List<Gnss.Obs>, m: Model): Pair<Double, Double>? {
        val use = obs.filter { it.key in m.geomRange && m.azel[it.key]!!.elDeg > 10 }
        if (use.size < 5) return null
        // Linealizo alrededor de la verdad: residuo = pr − (ρ − reloj sat + atm) = u·Δx + c·dt
        val a = Array(use.size) { DoubleArray(4) }; val z = DoubleArray(use.size); val w = DoubleArray(use.size)
        use.forEachIndexed { i, o ->
            val u = Gnss.los(m.azel[o.key]!!)
            a[i][0] = -u[0]; a[i][1] = -u[1]; a[i][2] = -u[2]; a[i][3] = 1.0
            z[i] = o.pr - (m.geomRange[o.key]!! - m.satClk[o.key]!! + m.iono[o.key]!!)
            w[i] = 1 / (o.sigma * o.sigma)
        }
        var keep = use.indices.toMutableList()
        repeat(3) {
            val aa = keep.map { a[it] }.toTypedArray(); val zz = keep.map { z[it] }.toDoubleArray(); val ww = keep.map { w[it] }
            val atw = Array(4) { r -> DoubleArray(aa.size) { c -> aa[c][r] * ww[c] } }
            val ni = Mat.inv(Mat.mul(atw, aa)) ?: return null
            val x = Mat.mulVec(ni, Mat.mulVec(atw, zz))
            val resid = keep.map { i -> abs(z[i] - (a[i][0] * x[0] + a[i][1] * x[1] + a[i][2] * x[2] + x[3])) * sqrt(w[i]) }
            val worst = resid.indices.maxBy { resid[it] }
            if (resid[worst] > 4 && keep.size > 6) keep.removeAt(worst) else return x[0] to x[1]
        }
        return null
    }

    private fun med(v: List<Double>) = v.sorted()[v.size / 2]
    private fun p90(v: List<Double>) = v.sorted()[(v.size * 0.9).toInt().coerceAtMost(v.size - 1)]

    @Test fun realPhoneDataAbsoluteAndZeroBaseline() {
        val eph = loadEph()
        val epochs = loadEpochs()
        assertTrue("épocas ${epochs.size}", epochs.size > 150)
        val sm = Gnss.CodeSmoother()
        val smoothed = epochs.map { (t, o) -> t to sm.process(t, o) }
        val models = epochs.map { (t, o) -> model(eph, t, o) }

        // 1) Posición absoluta
        val rawErr = epochs.indices.mapNotNull { i -> spp(epochs[i].second, models[i])?.let { hypot(it.first, it.second) } }
        val smErr = epochs.indices.drop(30).mapNotNull { i -> spp(smoothed[i].second, models[i])?.let { hypot(it.first, it.second) } }
        println("DATOS REALES (Nexus, Google): posición absoluta GPS con nuestras pseudodistancias")
        println("  bruto:    mediana %.1f m, p90 %.1f m (%d épocas)".format(med(rawErr), p90(rawErr), rawErr.size))
        println("  suavizado: mediana %.1f m, p90 %.1f m · épocas con fase %d, con Doppler %d".format(med(smErr), p90(smErr), sm.carrierEpochs, sm.dopplerEpochs))
        assertTrue("las pseudodistancias deben ser coherentes (mediana ${med(rawErr)})", med(rawErr) < 25)

        // 2) Línea de base cero con ruido real: primera mitad = yo, segunda mitad = "amigo"
        val half = epochs.size / 2
        fun zeroBaseline(series: (Int) -> List<Gnss.Obs>, start: Int): List<Double> = (start until half).mapNotNull { i ->
            val j = i + half
            if (j >= epochs.size) return@mapNotNull null
            val mine = series(i); val m1 = models[i]; val m2 = models[j]
            val friend = series(j).filter { it.key in m1.geomRange && it.key in m2.geomRange }.associate { o ->
                // Quito el cambio geométrico y del reloj del satélite entre los dos instantes
                val corrected = o.pr - ((m2.geomRange[o.key]!! - m2.satClk[o.key]!!) - (m1.geomRange[o.key]!! - m1.satClk[o.key]!!))
                o.key to Math.floorMod(Math.round(corrected / Gnss.PR_UNIT), 65536L) * Gnss.PR_UNIT
            }
            Gnss.solve(mine, friend, m1.azel, heightDiff = 0.0, heightSigma = 1.5)?.let { hypot(it.east, it.north) }
        }
        // Suavizadores independientes para cada mitad (como dos móviles distintos)
        val smA = Gnss.CodeSmoother(); val smB = Gnss.CodeSmoother()
        val sA = epochs.take(half).map { (t, o) -> smA.process(t, o) }
        val sB = epochs.drop(half).map { (t, o) -> smB.process(t, o) }
        val rawZ = zeroBaseline({ epochs[it].second }, 0)
        val smZ = zeroBaseline({ if (it < half) sA[it] else sB[it - half] }, 40)
        println("DATOS REALES: doble diferencia, línea de base cero (lo ideal es 0 m)")
        println("  bruto:     mediana %.1f m, p90 %.1f m".format(med(rawZ), p90(rawZ)))
        println("  suavizado: mediana %.1f m, p90 %.1f m".format(med(smZ), p90(smZ)))
        assertTrue(rawZ.size > 50 && smZ.size > 30)
        assertTrue("el suavizado debe mejorar la doble diferencia real", med(smZ) < med(rawZ))
    }
}

class CodeSmootherTest {
    @Test fun survivesClockJumpsAndCycleSlips() {
        val rnd = java.util.Random(3)
        val sm = Gnss.CodeSmoother()
        val keys = (1..7).map { Gnss.satKey(Gnss.Sys.GPS, it)!! }
        val rates = keys.associateWith { rnd.nextDouble() * 1600 - 800 }
        var clock = 0.0
        val errs = ArrayList<Double>()
        for (t in 0 until 120) {
            if (t == 50) clock += 30_000.0                 // el móvil reajusta su reloj: salto común de 30 km
            val obs = keys.map { k ->
                val rho = 2.2e7 + rates[k]!! * t
                val slip = if (k == keys[2] && t >= 80) 0.19 * 37 else 0.0   // salto de ciclo en un satélite
                Gnss.Obs(k, rho + clock + 5 * rnd.nextGaussian(), rates[k]!!, 30.0, adr = rho + clock + slip + 0.003 * rnd.nextGaussian())
            }
            val out = sm.process(t * 1000L, obs)
            if (t > 30) {
                // El error común (reloj) no importa: miro la diferencia entre satélites
                val e = out.map { o -> o.pr - (2.2e7 + rates[o.key]!! * t) }
                errs += e.map { it - e[0] }.drop(1).map { abs(it) }.max()
            }
        }
        val med = errs.sorted()[errs.size / 2]
        println("Suavizado sintético (σ código 5 m, salto de reloj y de ciclo): mediana %.2f m".format(med))
        assertTrue("mediana $med", med < 2.0)
        assertTrue(sm.carrierEpochs > 500)
    }
}
