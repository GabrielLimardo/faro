package com.faro.app.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * GNSS diferencial entre dos móviles a partir de las medidas brutas de Android
 * (GnssMeasurement). Cada móvil comparte sus pseudodistancias; la doble diferencia
 * (entre móviles y entre satélites) anula los relojes de satélites y receptores y casi
 * todo el error atmosférico, que es común a dos móviles a pocos cientos de metros.
 * No hace falta efemérides: la geometría sale del acimut/elevación que ya da Android.
 */
object Gnss {
    const val C = 299_792_458.0
    const val WEEK_NS = 604_800L * 1_000_000_000L
    /** Resolución y módulo con que se envían las pseudodistancias (2 cm, 2 bytes). */
    const val PR_UNIT = 0.02
    const val PR_MOD = 65536 * PR_UNIT

    enum class Sys(val code: Int) { GPS(0), GALILEO(1), BEIDOU(2), QZSS(3) }

    /**
     * Banda. L5/E5a/B2a (1176,45 MHz) tiene un chip 10 veces más corto que L1: mucho menos
     * multitrayecto. Los móviles de doble frecuencia (Pixel 4+, Galaxy S2x+, Xiaomi Mi 8+…)
     * la dan; los sesgos entre bandas no se mezclan porque cada banda se resuelve aparte.
     */
    enum class Band(val code: Int, val noise: Double) { L1(0, 1.0), L5(1, 0.5) }

    /** Clave de satélite en 1 byte: sistema (2 bits) + número (6 bits). */
    fun satKey(sys: Sys, svid: Int): Int? {
        val s = if (sys == Sys.QZSS) svid - 192 else svid
        if (s !in 1..63) return null
        return (sys.code shl 6) or s
    }

    data class RawMeas(
        val sys: Sys,
        val svid: Int,
        val timeNanos: Long,
        val fullBiasNanos: Long,
        val biasNanos: Double,
        val timeOffsetNanos: Double,
        val receivedSvTimeNanos: Long,
        val receivedSvTimeUncNanos: Long,
        val towKnown: Boolean,
        val cn0: Double,
        val prRateMps: Double,
        val carrierHz: Double?,
        /** Fase acumulada (ADR) en metros y si es válida sin saltos de ciclo. */
        val adrM: Double? = null,
        val adrOk: Boolean = false,
    )

    data class Obs(
        val key: Int, val pr: Double, val prRate: Double, val cn0: Double,
        val band: Band = Band.L1,
        val adr: Double? = null,
        /** σ (m) de esta pseudodistancia; baja al suavizar con la fase o el Doppler. */
        val sigma: Double = sigma(cn0) * band.noise,
        /** Épocas acumuladas en el suavizado (1 = sin suavizar). */
        val smoothN: Int = 1,
        /** Suavizado con la fase de la portadora (el bueno), no solo con el Doppler. */
        val carrier: Boolean = false,
    )

    fun band(m: RawMeas): Band? {
        val f = m.carrierHz ?: return Band.L1
        return when {
            abs(f - 1_575_420_000.0) < 5e6 -> Band.L1
            m.sys == Sys.BEIDOU && abs(f - 1_561_098_000.0) < 5e6 -> Band.L1
            abs(f - 1_176_450_000.0) < 5e6 -> Band.L5
            else -> null
        }
    }

    /**
     * Tiempo de la medida dentro de la semana GPS (ns). Se calcula con enteros: en Double,
     * 2400 semanas en ns pierden ~250 ns de precisión (¡75 m de error en la distancia!).
     */
    fun rxWeekNanos(m: RawMeas): Double =
        Math.floorMod(m.timeNanos - m.fullBiasNanos, WEEK_NS).toDouble() + m.timeOffsetNanos - m.biasNanos

    /**
     * Pseudodistancia en metros, o null si la medida no sirve.
     * Bandas L1/E1/B1 y L5/E5a/B2a; sin GLONASS (sus satélites usan frecuencias distintas:
     * sesgos entre canales).
     */
    fun pseudorange(m: RawMeas): Double? {
        if (!m.towKnown || m.cn0 < 18 || m.receivedSvTimeUncNanos > 500) return null
        if (band(m) == null) return null
        var tRxSys = rxWeekNanos(m)
        if (m.sys == Sys.BEIDOU) tRxSys -= 14e9 // BDT = GPST − 14 s
        var dt = tRxSys - m.receivedSvTimeNanos
        if (dt < -WEEK_NS / 2) dt += WEEK_NS
        if (dt > WEEK_NS / 2) dt -= WEEK_NS
        val pr = dt * 1e-9 * C
        return if (pr in 1.5e7..4.5e7) pr else null
    }

    /** Une las medidas de un instante en observaciones referidas al ms entero más cercano. */
    fun epoch(meas: List<RawMeas>): Pair<Long, List<Obs>>? {
        if (meas.isEmpty()) return null
        val tRx = rxWeekNanos(meas.first())
        val towMs = (tRx / 1e6).roundToLong()
        val shiftS = (towMs * 1e6 - tRx) / 1e9
        val obs = meas.mapNotNull { m ->
            val key = satKey(m.sys, m.svid) ?: return@mapNotNull null
            val pr = pseudorange(m) ?: return@mapNotNull null
            val b = band(m) ?: return@mapNotNull null
            Obs(key, pr + m.prRateMps * shiftS, m.prRateMps, m.cn0, b,
                if (m.adrOk) m.adrM?.let { it + m.prRateMps * shiftS } else null)
        }.distinctBy { it.key * 2 + it.band.code }
        return if (obs.size >= 4) towMs to obs else null
    }

    // ---------------------------------------------------------------- suavizado

    /**
     * Suavizado de código por satélite y banda (filtro de Hatch).
     *  - Con fase (ADR) válida: la variación de la fase es casi exacta (mm), así que el ruido
     *    y parte del multitrayecto del código se promedian hasta 100 épocas sin retraso.
     *  - Sin fase (muchos móviles no la dan, o se pierde): se usa el Doppler, menos preciso
     *    pero casi siempre disponible (Peng et al. 2023: −26 a −37 % de error).
     * Detecta saltos de ciclo comparando fase con Doppler, y saltos comunes de reloj del
     * receptor (aparecen igual en todos los satélites: se restan con la mediana, idea del
     * filtro TT‑SD de Geng et al. 2019, que llega a 0,6 m en estático).
     */
    class CodeSmoother(private val maxAdr: Int = 100, private val maxDoppler: Int = 30) {
        private class St(var smoothed: Double, var adr: Double?, var rate: Double, var n: Int, var tMs: Long, var carrier: Boolean)
        private val st = HashMap<Int, St>()
        private var lastDisc = Int.MIN_VALUE
        var carrierEpochs = 0; private set
        var dopplerEpochs = 0; private set

        fun reset() = st.clear()

        fun process(towMs: Long, obs: List<Obs>, discontinuity: Int = 0): List<Obs> {
            if (discontinuity != lastDisc) { st.clear(); lastDisc = discontinuity }
            // Predicciones con fase o Doppler
            data class P(val o: Obs, val s: St?, val pred: Double?, val carrier: Boolean)
            val ps = obs.map { o ->
                val s = st[o.key * 2 + o.band.code]
                val dt = s?.let { (towMs - it.tMs) / 1000.0 }
                if (s == null || dt == null || dt <= 0 || dt > 1.6) return@map P(o, null, null, false)
                val dop = (o.prRate + s.rate) / 2 * dt
                val prevAdr = s.adr
                val dPhi = if (o.adr != null && prevAdr != null) o.adr - prevAdr else null
                val useCarrier = dPhi != null && abs(dPhi - dop) < 1.0 + 0.5 * dt
                P(o, s, s.smoothed + (if (useCarrier) dPhi!! else dop), useCarrier)
            }
            // Parte común a todos los satélites = reloj del receptor (saltos, deriva que el móvil
            // va corrigiendo en FullBias…). Se quita siempre: así el suavizado no "arrastra" el
            // reloj y los satélites recién llegados no quedan desfasados de los veteranos.
            val innov = ps.filter { it.pred != null }.map { it.o.pr - it.pred!! }.sorted()
            val common = if (innov.size >= 3) innov[innov.size / 2] else 0.0
            val trust = innov.size >= 3
            return ps.map { p ->
                val key = p.o.key * 2 + p.o.band.code
                val pred = if (trust) p.pred?.plus(common) else null
                val ok = pred != null && abs(p.o.pr - pred) < (if (p.carrier) 25.0 else 40.0)
                val s = if (ok) p.s!! else St(p.o.pr, p.o.adr, p.o.prRate, 0, towMs, false).also { st[key] = it }
                val max = if (p.carrier) maxAdr else maxDoppler
                s.n = (s.n + 1).coerceAtMost(max)
                s.smoothed = if (ok) pred!! + (p.o.pr - pred) / s.n else p.o.pr
                s.adr = p.o.adr; s.rate = p.o.prRate; s.tMs = towMs; s.carrier = p.carrier
                if (ok) { if (p.carrier) carrierEpochs++ else dopplerEpochs++ }
                val raw = sigma(p.o.cn0) * p.o.band.noise
                // El multitrayecto está correlado en el tiempo: el promedio no baja de un suelo
                val floor = raw * (if (p.carrier) 0.3 else 0.5)
                val sig = sqrt(raw * raw / s.n + if (s.n > 1) floor * floor else 0.0).coerceAtLeast(0.5)
                p.o.copy(pr = s.smoothed, sigma = if (s.n > 1) sig else raw, smoothN = s.n, carrier = ok && p.carrier)
            }
        }
    }

    // ---------------------------------------------------------------- envío compacto

    /**
     * Trozo de 13 bytes: tow(3) + índice(3 bits)|banda(1)|total(4) + 3 × (satélite 1 +
     * pseudodistancia mod 1310 m en 2 cm). Se mandan primero los satélites mejor suavizados.
     */
    fun chunks(towMs: Long, obs: List<Obs>, band: Band = Band.L1, maxSats: Int = 15): List<ByteArray> {
        val sorted = obs.filter { it.band == band }.sortedBy { it.sigma }.take(maxSats.coerceAtMost(24))
        val parts = sorted.chunked(3)
        return parts.mapIndexed { idx, part ->
            val b = ByteArray(13)
            val t = (towMs and 0xFFFFFF).toInt()
            b[0] = (t shr 16).toByte(); b[1] = (t shr 8).toByte(); b[2] = t.toByte()
            b[3] = ((idx shl 5) or (band.code shl 4) or (parts.size and 0xF)).toByte()
            part.forEachIndexed { k, o ->
                val v = (Math.floorMod((o.pr / PR_UNIT).roundToLong(), 65536L)).toInt()
                b[4 + k * 3] = o.key.toByte()
                b[5 + k * 3] = (v shr 8).toByte(); b[6 + k * 3] = v.toByte()
            }
            b
        }
    }

    data class Chunk(val tow24: Int, val idx: Int, val count: Int, val sats: List<Pair<Int, Double>>, val band: Band = Band.L1)

    fun parseChunk(b: ByteArray): Chunk {
        val tow = ((b[0].toInt() and 0xFF) shl 16) or ((b[1].toInt() and 0xFF) shl 8) or (b[2].toInt() and 0xFF)
        val idx = (b[3].toInt() and 0xFF) shr 5; val cnt = b[3].toInt() and 0xF
        val band = if ((b[3].toInt() shr 4) and 1 == 1) Band.L5 else Band.L1
        val sats = (0 until 3).mapNotNull { k ->
            val key = b[4 + k * 3].toInt() and 0xFF
            if (key == 0) null else key to ((((b[5 + k * 3].toInt() and 0xFF) shl 8) or (b[6 + k * 3].toInt() and 0xFF)) * PR_UNIT)
        }
        return Chunk(tow, idx, cnt, sats, band)
    }

    data class FriendEpoch(val tow24: Int, val band: Band, val sats: Map<Int, Double>)

    /** Reensambla los trozos de un amigo para una época y banda. */
    class Assembler {
        private val pending = HashMap<Int, MutableMap<Int, Chunk>>()
        private val firstSeen = HashMap<Int, Long>()

        /** Devuelve la época cuando está completa (o con [flushStale] si lleva > 1,5 s esperando). */
        fun add(c: Chunk, nowMs: Long): FriendEpoch? {
            val id = c.tow24 or (c.band.code shl 24)
            val m = pending.getOrPut(id) { HashMap() }
            firstSeen.putIfAbsent(id, nowMs)
            m[c.idx] = c
            pending.keys.filter { nowMs - (firstSeen[it] ?: nowMs) > 5_000 }.forEach { pending.remove(it); firstSeen.remove(it) }
            return if (m.size >= c.count) take(id) else null
        }

        fun flushStale(nowMs: Long): List<FriendEpoch> =
            pending.keys.filter { nowMs - (firstSeen[it] ?: nowMs) > 1_500 }.mapNotNull { take(it) }

        private fun take(id: Int): FriendEpoch? {
            val m = pending.remove(id) ?: return null
            firstSeen.remove(id)
            val sats = m.values.flatMap { it.sats }.toMap()
            val band = if ((id shr 24) and 1 == 1) Band.L5 else Band.L1
            return if (sats.size >= 4) FriendEpoch(id and 0xFFFFFF, band, sats) else null
        }
    }

    // ---------------------------------------------------------------- doble diferencia

    data class SatGeom(val azDeg: Double, val elDeg: Double)

    data class Baseline(val east: Double, val north: Double, val up: Double, val cee: Double, val cnn: Double, val cen: Double, val sats: Int, val rms: Double)

    /** Dirección (este, norte, arriba) desde el receptor hacia el satélite. */
    fun los(g: SatGeom): DoubleArray {
        val az = Math.toRadians(g.azDeg); val el = Math.toRadians(g.elDeg)
        return doubleArrayOf(cos(el) * sin(az), cos(el) * cos(az), sin(el))
    }

    /** σ de la pseudodistancia de un móvil según C/N0 (señal débil = mucho multitrayecto). */
    fun sigma(cn0: Double): Double = (3.0 * 10.0.pow((40 - cn0) / 20)).coerceIn(2.0, 40.0)

    /**
     * Resuelve la línea de base b = amigo − yo (ENU) con mínimos cuadrados ponderados
     * sobre dobles diferencias, con covarianza correcta (la referencia es común a todas)
     * y rechazo iterativo de satélites con multitrayecto (tipo RAIM).
     *
     * [mine]: mis observaciones a la misma época (de una sola banda); [friend]: pseudodistancias del amigo mod [PR_MOD];
     * [geom]: acimut/elevación de mis satélites; [heightDiff]: pseudo-medida de altura (barómetro).
     */
    fun solve(
        mine: List<Obs>, friend: Map<Int, Double>, geom: Map<Int, SatGeom>,
        heightDiff: Double? = null, heightSigma: Double = 3.0, minElevation: Double = 12.0,
    ): Baseline? {
        var common = mine.distinctBy { it.key }.filter { it.key in friend && geom[it.key]?.let { g -> g.elDeg >= minElevation } == true }
        while (common.size >= 5) {
            val ref = common.maxBy { geom[it.key]!!.elDeg }
            val others = common.filter { it.key != ref.key }
            val sdRef = Math.floorMod(((ref.pr - friend[ref.key]!!) / PR_UNIT).roundToLong(), 65536L) * PR_UNIT
            val uRef = los(geom[ref.key]!!)
            val k = others.size
            val rows = k + (if (heightDiff != null) 1 else 0)
            val a = Array(rows) { DoubleArray(3) }
            val z = DoubleArray(rows)
            // SD_i = u_i · b  ⇒  DD_i = (u_i − u_ref) · b
            others.forEachIndexed { i, o ->
                val sd = Math.floorMod(((o.pr - friend[o.key]!!) / PR_UNIT).roundToLong(), 65536L) * PR_UNIT
                var dd = sd - sdRef
                dd -= PR_MOD * Math.round(dd / PR_MOD) // deshacer el módulo
                val u = los(geom[o.key]!!)
                for (c in 0..2) a[i][c] = u[c] - uRef[c]
                z[i] = dd
            }
            // Covarianza: Q = diag(σi²·2) + σref²·2 en todas las celdas (la referencia es común)
            val q = Array(rows) { DoubleArray(rows) }
            // (σ del amigo ≈ la mía: mismo cielo, mismo tipo de suavizado)
            val sRef2 = 2 * ref.sigma * ref.sigma
            for (i in 0 until k) for (j in 0 until k) q[i][j] = sRef2 + if (i == j) 2 * others[i].sigma * others[i].sigma else 0.0
            if (heightDiff != null) {
                a[k][0] = 0.0; a[k][1] = 0.0; a[k][2] = 1.0
                z[k] = heightDiff
                q[k][k] = heightSigma * heightSigma
            }
            val qi = Mat.inv(q) ?: return null
            val atq = Mat.mul(Mat.t(a), qi)
            val n = Mat.mul(atq, a)
            val ni = Mat.inv(n) ?: return null
            val b = Mat.mulVec(ni, Mat.mulVec(atq, z))
            // Residuos normalizados
            val res = DoubleArray(k) { i -> z[i] - (a[i][0] * b[0] + a[i][1] * b[1] + a[i][2] * b[2]) }
            val norm = res.indices.map { i -> abs(res[i]) / sqrt(q[i][i]) }
            val worst = norm.indices.maxByOrNull { norm[it] }
            if (worst != null && norm[worst] > 3.0 && common.size > 5) {
                common = common.filter { it.key != others[worst].key }
                continue
            }
            val rms = sqrt(res.sumOf { it * it } / max1(k))
            if (b.any { it.isNaN() } || abs(b[0]) > 2000 || abs(b[1]) > 2000) return null
            return Baseline(b[0], b[1], b[2], ni[0][0], ni[1][1], ni[0][1], common.size, rms)
        }
        return null
    }

    private fun max1(k: Int) = if (k < 1) 1 else k
}

/** Álgebra lineal mínima para matrices pequeñas (≤ 40×40). */
object Mat {
    fun t(a: Array<DoubleArray>) = Array(a[0].size) { i -> DoubleArray(a.size) { j -> a[j][i] } }

    fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
        val r = Array(a.size) { DoubleArray(b[0].size) }
        for (i in a.indices) for (k in b.indices) { val v = a[i][k]; if (v != 0.0) for (j in b[0].indices) r[i][j] += v * b[k][j] }
        return r
    }

    fun mulVec(a: Array<DoubleArray>, v: DoubleArray) = DoubleArray(a.size) { i -> var s = 0.0; for (j in v.indices) s += a[i][j] * v[j]; s }

    /** Inversa por Gauss-Jordan con pivote parcial; null si es singular. */
    fun inv(m: Array<DoubleArray>): Array<DoubleArray>? {
        val n = m.size
        val a = Array(n) { i -> DoubleArray(2 * n).also { r -> for (j in 0 until n) r[j] = m[i][j]; r[n + i] = 1.0 } }
        for (c in 0 until n) {
            var p = c
            for (r in c + 1 until n) if (abs(a[r][c]) > abs(a[p][c])) p = r
            if (abs(a[p][c]) < 1e-12) return null
            val tmp = a[p]; a[p] = a[c]; a[c] = tmp
            val d = a[c][c]
            for (j in 0 until 2 * n) a[c][j] /= d
            for (r in 0 until n) if (r != c) {
                val f = a[r][c]
                if (f != 0.0) for (j in 0 until 2 * n) a[r][j] -= f * a[c][j]
            }
        }
        return Array(n) { i -> DoubleArray(n) { j -> a[i][n + j] } }
    }
}
