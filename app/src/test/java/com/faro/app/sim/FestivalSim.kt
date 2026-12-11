package com.faro.app.sim

import com.faro.app.core.Acoustic
import com.faro.app.core.Enu
import com.faro.app.core.Friend
import com.faro.app.core.Geo
import com.faro.app.core.Gnss
import com.faro.app.core.Near
import com.faro.app.core.PairCalibration
import com.faro.app.data.MyFix
import com.faro.app.data.NearFusion
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Simulador de festival. Dos personas (yo busco, el amigo espera o deambula) en un recinto
 * con multitud, escenarios y estructuras metálicas. Cada sensor de cada móvil se simula con
 * parámetros publicados, y TODO lo que mide pasa por el código real de la app: NearFusion
 * (filtro de partículas), los mensajes de campo cercano en bytes (Near.*), el GNSS bruto con
 * CodeSmoother + trozos de 13 bytes + doble diferencia, la calibración de pareja y el DSP del
 * sonido con audio sintetizado a 48 kHz.
 *
 * La persona que busca sigue la flecha de la app tal y como la vería (con el error de SU
 * brújula), anda más despacio cuanto más gente hay, y "encuentra" al amigo a < 2 m o si le
 * ve con los ojos (más difícil cuanta más gente).
 *
 * Parámetros principales y de dónde salen:
 *  - GPS de móvil: error correlado (τ ≈ 30 s), 3–5 m a cielo abierto, 8–12 m entre gente y
 *    estructuras, saltos por reflexión (NLOS).                    [GPS World 2021; Zangenehnejad 2021]
 *  - Bluetooth: pérdida log-distancia n ≈ 2,2, 3–5 dB por cuerpo, desvanecimiento σ 5 dB,
 *    ±5 dB de diferencia entre modelos de móvil, colisiones con multitud.  [Faragher & Harle 2015]
 *  - Wi‑Fi RTT 802.11mc: σ ≈ 1 m, sesgo de chip 0–2 m, +1–5 m sin visión directa. [Ibrahim 2018]
 *  - Channel Sounding: σ ≈ 0,3 m, +0,1–0,6 m por cuerpo.          [Bluetooth SIG CS 2024]
 *  - UWB: σ ≈ 0,1 m, ángulo ±8°, < 12 m.                           [FiRa; Google UWB]
 *  - Pasos: 6 % de error de escala, rumbo afectado por el metal.   [Harle 2013]
 *  - Brújula: ±6° de base, hasta ±25° cerca de estructuras metálicas.
 *  - GNSS bruto: σ según C/N0 (como Gnss.sigma), multitrayecto correlado τ ≈ 15 s, fase con
 *    ruido de mm y saltos de ciclo, saltos del reloj del receptor.  [Geng 2019; Peng 2023]
 *  - Sonido 19 kHz: absorción del aire 0,3 dB/m, 5 dB por cuerpo, música del escenario,
 *    ecos, saturación del micrófono.                               [Peng 2007 BeepBeep; ISO 9613-1]
 *  - Baliza de luz: probabilidad de detección según distancia medida con el detector real
 *    (LightBeaconTest) y probabilidad de línea de vista por encima de la multitud.
 */
object FestivalSim {

    // ================================================================== escenarios

    data class Scenario(
        val name: String,
        /** personas/m² en el punto. */
        val density: (Double, Double) -> Double,
        val gpsSigma: Double,
        /** probabilidad por segundo de empezar un tramo de GPS reflejado (NLOS). */
        val gpsJumpRate: Double,
        val structures: List<Pair<Double, Double>>,
        /** Música: nivel en graves (0–1 de fondo de escala del micro) según el punto. */
        val musicLevel: (Double, Double) -> Double,
        val startRange: ClosedFloatingPointRange<Double>,
        val friendMoves: Boolean = false,
        /** El amigo puede levantar el móvil con la baliza (no si está dentro de una tienda). */
        val lightPossible: Boolean = true,
        /** Atenuación extra de radio por obstáculos que no son personas (tiendas, vallas), dB/10 m. */
        val clutterDbPer10m: Double = 0.0,
        val friendHeight: Double = 0.0,
        /** Sin Bluetooth, cada cuánto llega su posición por otros caminos (malla/relevo/SMS) y con qué probabilidad. */
        val meshEvery: Int = 20,
        val meshP: Double = 0.7,
        val maxS: Int = 300,
    )

    val OPEN_FIELD = Scenario(
        "Campo abierto de noche", { _, _ -> 0.6 }, 3.5, 0.0, emptyList(), { _, _ -> 0.08 }, 60.0..150.0,
    )
    val MAIN_STAGE = Scenario(
        "Delante del escenario principal", { _, y -> if (y > 60) 4.0 else 2.0 }, 8.0, 0.01,
        listOf(-20.0 to 120.0, 0.0 to 120.0, 20.0 to 120.0, -30.0 to 70.0), { _, y -> (0.25 + 0.6 * ((y - 20) / 100).coerceIn(0.0, 1.0)) }, 30.0..80.0,
    )
    val STRUCTURES = Scenario(
        "Entre barras, torres y vallas", { _, _ -> 1.5 }, 10.0, 0.03,
        listOf(0.0 to 0.0, 30.0 to 25.0, -25.0 to 40.0, 10.0 to 60.0, -40.0 to -10.0, 45.0 to -20.0), { _, _ -> 0.2 }, 40.0..100.0,
        friendMoves = true, friendHeight = 3.0,
    )
    val CAMPING = Scenario(
        "Zona de acampada (amigo en su tienda)", { _, _ -> 0.2 }, 4.0, 0.0, emptyList(), { _, _ -> 0.03 }, 80.0..200.0,
        lightPossible = false, clutterDbPer10m = 2.0,
    )
    val FAR = Scenario(
        "Lejos y sin cobertura (400–700 m)", { _, _ -> 1.0 }, 5.0, 0.005, emptyList(), { _, _ -> 0.15 }, 400.0..700.0,
        meshEvery = 180, meshP = 0.5, maxS = 900,   // sin datos ni otros usuarios cerca: solo SMS, que llegan tarde
    )
    val ALL = listOf(OPEN_FIELD, MAIN_STAGE, STRUCTURES, CAMPING)

    /** Cosas que se pueden comprar (para el asesor de compras). */
    enum class Hw { SELFIE, EXT_GNSS, LORA }

    // ================================================================== móviles y versiones

    data class Phones(val name: String, val rtt: Boolean, val uwb: Boolean, val cs: Boolean, val l5: Boolean, val adr: Boolean)
    val TYPICAL = Phones("gama media", rtt = false, uwb = false, cs = false, l5 = false, adr = false)
    val FLAGSHIP = Phones("gama alta 2025+", rtt = true, uwb = true, cs = true, l5 = true, adr = true)

    data class Config(
        val name: String,
        val phones: Phones = TYPICAL,
        /** false = la app 1.x: flecha con la diferencia de GPS y nada más. */
        val fusion: Boolean = true,
        val gnss: Boolean = true,
        val smoothing: Boolean = true,
        val pairCal: Boolean = true,
        val light: Boolean = true,
        val sound: Boolean = true,
        val rangingModule: Boolean = true,   // Channel Sounding vía Android 16
        val ble: Boolean = true,
        val steps: Boolean = true,
        val hw: Set<Hw> = emptySet(),
    )

    val V1 = Config("1.x solo GPS", fusion = false, gnss = false, smoothing = false, pairCal = false, light = false, sound = false, rangingModule = false)
    val V30 = Config("3.0 (fusión)", smoothing = false, pairCal = false, light = false, rangingModule = false)
    val V31 = Config("3.1 gama media")
    val V31_TOP = Config("3.1 gama alta", phones = FLAGSHIP)

    // ================================================================== resultado

    @JvmStatic var debug = false
    data class Run(val found: Boolean, val seconds: Int, val startDist: Double, val estErrNear: Double?, val walked: Double, val lightLocks: Int, val soundOk: Int, val soundTries: Int)

    private const val MEMBER = 7
    private const val MAX_S = 300
    private const val TOW0 = 345_600_000L

    // ================================================================== utilidades

    private class R(seed: Long) {
        val r = Random(seed)
        fun g() = r.nextGaussian()
        fun u() = r.nextDouble()
        fun u(a: Double, b: Double) = a + (b - a) * r.nextDouble()
    }

    /** Error AR(1): cambia despacio, como el multitrayecto. */
    private class Ar(private val rnd: R, private val sigma: Double, tau: Double) {
        private val a = exp(-1.0 / tau)
        var v = rnd.g() * sigma
        fun step(): Double { v = a * v + sqrt(1 - a * a) * sigma * rnd.g(); return v }
    }

    private fun bearingTo(e: Double, n: Double) = (Math.toDegrees(atan2(e, n)) + 360) % 360

    /** Personas que se cruzan en la línea entre dos puntos (cuerpos de 0,4 m). */
    private fun bodies(sc: Scenario, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val d = hypot(bx - ax, by - ay)
        val rho = (sc.density(ax, ay) + sc.density(bx, by)) / 2
        return min(12.0, rho * d * 0.4 * 0.5)   // la mitad de la gente está por debajo de la línea móvil–móvil
    }

    /** Error de la brújula en un punto (metal de escenarios y torres). */
    private fun compassField(sc: Scenario, x: Double, y: Double): Double =
        sc.structures.sumOf { (sx, sy) ->
            val d = hypot(x - sx, y - sy)
            25.0 * exp(-d / 12) * sin(0.3 * x + 0.17 * y + sx)
        }

    // ================================================================== GNSS bruto simulado

    private class Sat(val key: Int, val az: Double, val el: Double, val r0: Double, val rate: Double, val l5: Boolean, val atm: Double)

    private class PhoneGnss(val rnd: R, val sky: List<Sat>, val adr: Boolean, val l5: Boolean, val crowd: () -> Double) {
        val mp = sky.associate { it.key to Ar(rnd, 1.0, 15.0) }
        val mp5 = sky.associate { it.key to Ar(rnd, 1.0, 15.0) }
        val amb = sky.associate { it.key to rnd.u(-1e5, 1e5) }
        var clk = rnd.u(-2e5, 2e5); var drift = rnd.g() * 50
        val smoother = Gnss.CodeSmoother()
        val slips = HashMap<Int, Double>()

        fun epoch(t: Int, e: Double, n: Double, ve: Double, vn: Double, smooth: Boolean): Pair<Long, List<Gnss.Obs>> {
            clk += drift; if (rnd.u() < 0.005) clk += rnd.u(-3e4, 3e4)   // el móvil reajusta su reloj
            val rho = crowd()
            val obs = ArrayList<Gnss.Obs>()
            for (s in sky) {
                val u = Gnss.los(Gnss.SatGeom(s.az, s.el))
                // Cuerpos tapan los satélites bajos: −8 dB a menudo entre la gente
                val block = if (s.el < 35 && rnd.u() < min(0.8, 0.15 * rho)) 8.0 else 0.0
                val cn0 = 30 + 12 * sin(Math.toRadians(s.el)) - block + rnd.g()
                if (cn0 < 20) continue
                val sig = Gnss.sigma(cn0)
                val geo = s.r0 + s.rate * t - (u[0] * e + u[1] * n)
                val rate = s.rate - (u[0] * ve + u[1] * vn) + drift
                fun one(band: Gnss.Band, mpS: Double, noiseK: Double) {
                    val pr = geo + clk + s.atm + mpS * sig * 0.85 + noiseK * sig * 0.5 * rnd.g()
                    if (rnd.u() < 0.01 * (1 + rho)) slips[s.key * 2 + band.code] = (slips[s.key * 2 + band.code] ?: 0.0) + 0.19 * (1 + rnd.r.nextInt(20))
                    val adrV = if (adr) geo + clk + amb[s.key]!! + (slips[s.key * 2 + band.code] ?: 0.0) + 0.003 * rnd.g() + 0.01 * mpS else null
                    obs += Gnss.Obs(s.key, pr, rate + 0.1 * rnd.g(), if (band == Gnss.Band.L5) cn0 - 3 else cn0, band, adrV)
                }
                one(Gnss.Band.L1, mp[s.key]!!.step(), 1.0)
                if (l5 && s.l5) one(Gnss.Band.L5, 0.4 * mp5[s.key]!!.step(), 0.5)
            }
            val tow = TOW0 + t * 1000L
            return tow to if (smooth) smoother.process(tow, obs) else obs
        }
    }

    private fun sky(rnd: R): List<Sat> = (1..14).map { i ->
        val gal = i > 9
        Sat(
            Gnss.satKey(if (gal) Gnss.Sys.GALILEO else Gnss.Sys.GPS, if (gal) i - 9 else i)!!,
            rnd.u(0.0, 360.0), rnd.u(12.0, 85.0), rnd.u(2.0e7, 2.5e7), rnd.u(-800.0, 800.0),
            l5 = gal || rnd.u() < 0.6, atm = rnd.u(3.0, 15.0),
        )
    }

    // ================================================================== sonido (DSP real)

    private fun addChirp(buf: FloatArray, up: Boolean, delay: Double, amp: Double) {
        val n = (Acoustic.FS * Acoustic.DUR_S).toInt()
        val k = (Acoustic.F_HIGH - Acoustic.F_LOW) / Acoustic.DUR_S
        val start = delay.toInt()
        for (j in -2..n + 2) {
            val idx = start + j
            if (idx !in buf.indices) continue
            val tt = (idx - delay) / Acoustic.FS
            if (tt < 0 || tt >= Acoustic.DUR_S) continue
            val ph = if (up) 2 * PI * (Acoustic.F_LOW * tt + 0.5 * k * tt * tt) else 2 * PI * (Acoustic.F_HIGH * tt - 0.5 * k * tt * tt)
            val i = tt * Acoustic.FS; val edge = 0.1 * n
            val win = when { i < edge -> 0.5 * (1 - cos(PI * i / edge)); i > n - edge -> 0.5 * (1 - cos(PI * (n - i) / edge)); else -> 1.0 }
            buf[idx] += (amp * sin(ph) * win).toFloat()
        }
    }

    /** Música de festival: graves y medios fuertes, algo de agudos, ruido de la gente. */
    private fun music(n: Int, rnd: R, level: Double): FloatArray {
        val tones = (1..10).map { Triple(rnd.u(40.0, 9000.0), rnd.u(0.0, 2 * PI), rnd.u()) }
        val hi = (1..4).map { Triple(rnd.u(16500.0, 20500.0), rnd.u(0.0, 2 * PI), rnd.u()) }
        return FloatArray(n) { i ->
            val t = i.toDouble() / Acoustic.FS
            var v = 0.0
            for ((f, p, a) in tones) v += a * sin(2 * PI * f * t + p)
            var h = 0.0
            for ((f, p, a) in hi) h += a * sin(2 * PI * f * t + p)
            (level * (v / 4 + 0.04 * h + 0.15 * (rnd.u() * 2 - 1))).toFloat()
        }
    }

    /** Una medición BeepBeep completa entre los dos móviles; null si no se oye. */
    private fun soundMeasure(rnd: R, d: Double, level: Double, nBodies: Double): Double? {
        val c = Acoustic.speedOfSound(20.0)
        val k = Acoustic.SPEAKER_MIC_M
        val len = (Acoustic.FS * 2.5).toInt()
        val startB = rnd.u(9_000.0, 12_000.0)
        val tA = rnd.u(20_000.0, 20_500.0); val tB = rnd.u(60_000.0, 62_000.0)
        val tof = d / c * Acoustic.FS; val self = k / c * Acoustic.FS
        // Nivel a 1 m = 0,25 del fondo de escala; 1/d, aire 0,3 dB/m, cuerpos 5 dB (19 kHz no rodea a la gente)
        val att = 0.25 / max(d, 0.5) * 10.0.pow(-(0.3 * d + 5 * nBodies) / 20)
        val recA = music(len, rnd, level); val recB = music(len, rnd, level)
        addChirp(recA, true, tA + self, 0.9); addChirp(recA, false, tB + tof - 0.0, att)
        addChirp(recB, true, tA + tof - startB, att); addChirp(recB, false, tB + self - startB, 0.9)
        if (rnd.u() < 0.6) { // eco en la gente o el escenario, a veces más fuerte que el directo tapado
            val extra = rnd.u(1.0, 5.0) / c * Acoustic.FS; val ea = att * rnd.u(0.4, 1.5)
            addChirp(recA, false, tB + tof + extra, ea); addChirp(recB, true, tA + tof + extra - startB, ea)
        }
        // El micrófono satura
        for (b in listOf(recA, recB)) for (i in b.indices) b[i] = b[i].coerceIn(-1f, 1f)
        val (dA, _) = Acoustic.delta(recA, iAmInitiator = true) ?: return null
        val (dB, _) = Acoustic.delta(recB, iAmInitiator = false) ?: return null
        return Acoustic.distance(dA, dB).takeIf { it in 0.0..40.0 }
    }

    // ================================================================== una búsqueda

    /**
     * [record]: si no es null, se graba la búsqueda en el formato del modo registro (lo que
     * entra al filtro, su estimación cada segundo y la distancia real cada 10 s como marca).
     */
    fun run(sc: Scenario, cfg: Config, seed: Long, record: MutableList<String>? = null): Run {
        val rnd = R(seed)
        // Segunda fuente de azar para las medidas que solo usa la fusión: así todas las versiones
        // viven EXACTAMENTE el mismo festival (mismas posiciones, mismo GPS, mismos pasos)
        val rs = R(seed * 7919 + 13)
        // …y una por sensor, para que quitar uno no cambie el azar de los demás (ablación limpia)
        val rsG = R(seed * 104_729 + 1); val rsL = R(seed * 1_299_709 + 2); val rsS = R(seed * 15_485_863 + 3)
        val lat0 = 41.39; val lon0 = 2.15
        fun toLatLon(e: Double, n: Double) = (lat0 + n / 111_320.0) to (lon0 + e / (111_320.0 * cos(Math.toRadians(lat0))))

        // Posiciones iniciales
        val startD = rnd.u(sc.startRange.start, sc.startRange.endInclusive)
        val ang = rnd.u(0.0, 2 * PI)
        var fx = rnd.u(-30.0, 30.0); var fy = rnd.u(60.0, 110.0)
        if (sc == MAIN_STAGE) fy = rnd.u(85.0, 110.0)
        var mx = fx + startD * sin(ang); var my = fy + startD * cos(ang)
        if (sc == MAIN_STAGE) { my = min(my, fy - 20); mx = fx + (mx - fx) }
        val startDist = hypot(fx - mx, fy - my)

        // Diferencias entre los dos móviles (lo que aprende la calibración de pareja)
        val txPair = -59.0 + 5 * rnd.g()
        val rttBias = rnd.u(0.0, 2.0)
        val myBaroBias = 0.4 * rnd.g(); val frBaroBias = 0.4 * rnd.g()
        val myCompassBias = 6 * rnd.g(); val frCompassBias = 6 * rnd.g()
        val myStepScale = 1 + 0.06 * rnd.g(); val frStepScale = 1 + 0.06 * rnd.g()
        val frPocket = rnd.u() < 0.5   // el amigo lleva el móvil en el bolsillo (−8 dB)

        // Receptor GNSS externo en el hombro/gorra: antena mejor y sin el cuerpo tapando
        val ext = Hw.EXT_GNSS in cfg.hw
        val gpsSigma = if (ext) max(1.8, sc.gpsSigma * 0.55) else sc.gpsSigma
        val jumpRate = if (ext) sc.gpsJumpRate * 0.5 else sc.gpsJumpRate
        val myGps = Ar(rnd, gpsSigma, 30.0) to Ar(rnd, gpsSigma, 30.0)
        val frGps = Ar(rnd, gpsSigma, 30.0) to Ar(rnd, gpsSigma, 30.0)
        var myJump = 0 to (0.0 to 0.0); var frJump = 0 to (0.0 to 0.0)

        fun bleRssi(d: Double, nb: Double, z: R = rnd): Double? {
            val r = txPair - 10 * 2.2 * log10(max(d, 0.3)) - 4 * nb - sc.clutterDbPer10m * d / 10 - (if (frPocket) 8.0 else 0.0) + 5 * z.g()
            val pLoss = min(0.7, 0.15 + 0.1 * sc.density(mx, my))
            return if (r < -97 || z.u() < pLoss) null else r
        }

        // ------------------------------------------------------------- calibración previa
        var stored: PairCalibration? = null
        if (cfg.fusion && cfg.pairCal) {
            // Al entrar al festival estuvieron juntos un rato (~0,8 m) y uno pulsó "¡Lo encontré!"
            val pre = NearFusion().also { it.myId = 1; it.onCalibrated = { _, c -> stored = c } }
            val rc = R(seed * 53 + 9)
            for (k in 0 until 12) {
                bleRssi(0.8, 0.0, rc)?.let { pre.onRssi(MEMBER, it.toInt(), k * 400L) }
                if (cfg.phones.rtt) pre.onRange(MEMBER, Near.Tech.RTT, 0.8 + rttBias + rc.g(), 1.0, k * 400L)
            }
            pre.foundTogether(MEMBER, 5_000)
        }
        // Como en la app: la calibración se guarda como texto y se vuelve a leer
        val storedText = stored?.encode()
        val fusion = NearFusion().also { f -> f.myId = 1; f.calStore = { PairCalibration.decode(storedText) } }
        if (record != null) {
            record += com.faro.app.data.Recording.line("header", 0, 0, mapOf("v" to 1, "model" to "simulador", "member" to 1,
                "cal" to (if (storedText != null) mapOf(MEMBER.toString() to storedText) else emptyMap<String, String>())))
            fusion.tap = NearFusion.Tap { type, nowMs, fields -> record += com.faro.app.data.Recording.line(type, nowMs, nowMs, fields) }
        }

        // GNSS
        val skyNow = sky(rsG)
        val geom = skyNow.associate { it.key to Gnss.SatGeom(it.az, it.el) }
        val myG = PhoneGnss(R(seed * 31 + 5), skyNow, cfg.phones.adr, cfg.phones.l5 && cfg.smoothing) { sc.density(mx, my) }
        val frG = PhoneGnss(R(seed * 37 + 6), skyNow, cfg.phones.adr, cfg.phones.l5 && cfg.smoothing) { sc.density(fx, fy) }

        // Estado
        var myOdoE = 0.0; var myOdoN = 0.0; var mySteps = 0
        var frOdoE = 0.0; var frOdoN = 0.0; var frSteps = 0
        var frHeading = rnd.u(0.0, 360.0)
        var walkHeading = rnd.u(0.0, 360.0)
        var explore = 0.0                  // metros andados en la "L" para triangular
        var squareLeg = 0; var squareLeft = 3.0
        var zig = true
        var lastFriendFix: Friend? = null
        var lightRequestedAt = -1; var lightOnAt = -1; var lightLockUntil = -1; var nextLightTry = 0
        var lightLocks = 0
        var nextSound = 0; var soundOk = 0; var soundTries = 0
        var walked = 0.0
        val errs = ArrayList<Double>()
        var lastBleMs = -100_000L

        for (t in 0 until sc.maxS) {
            val now = t * 1000L
            val d = hypot(fx - mx, fy - my)
            val nb = bodies(sc, mx, my, fx, fy)
            val rhoMe = sc.density(mx, my)

            // ---------------------------------------------------- ¿lo he encontrado?
            val seeProb = if (d < 8) exp(-rhoMe * d / 2.5) * 0.6 else 0.0
            if (d < 2.0 || rnd.u() < seeProb) return Run(true, t, startDist, errs.takeIf { it.isNotEmpty() }?.sorted()?.get(errs.size / 2), walked, lightLocks, soundOk, soundTries)

            // ---------------------------------------------------- el amigo
            var fve = 0.0; var fvn = 0.0
            if (sc.friendMoves) {
                frHeading += 15 * rnd.g()
                val v = 0.35
                fve = v * sin(Math.toRadians(frHeading)); fvn = v * cos(Math.toRadians(frHeading))
                fx += fve; fy += fvn
                val hErr = frCompassBias * 0.5 + 0.6 * compassField(sc, fx, fy) + 5 * rnd.g()
                val h = Math.toRadians(frHeading + hErr)
                frOdoE += v * frStepScale * sin(h); frOdoN += v * frStepScale * cos(h); frSteps++
            }

            // ---------------------------------------------------- GPS de los dos
            fun gpsFix(x: Double, y: Double, ar: Pair<Ar, Ar>, jump: Pair<Int, Pair<Double, Double>>): Triple<Double, Double, Pair<Int, Pair<Double, Double>>> {
                var j = jump
                if (j.first <= 0 && rnd.u() < jumpRate) { val a = rnd.u(0.0, 2 * PI); val m = rnd.u(10.0, 30.0); j = 20 to (m * sin(a) to m * cos(a)) }
                val (je, jn) = if (j.first > 0) j.second else 0.0 to 0.0
                return Triple(x + ar.first.step() + je, y + ar.second.step() + jn, (j.first - 1) to j.second)
            }
            val (gme, gmn, mj) = gpsFix(mx, my, myGps, myJump); myJump = mj
            val (gfe, gfn, fj) = gpsFix(fx, fy, frGps, frJump); frJump = fj
            val accMe = (gpsSigma * rnd.u(0.7, 1.4)).toFloat()
            val accFr = (gpsSigma * rnd.u(0.7, 1.4)).toFloat()
            val (mlat, mlon) = toLatLon(gme, gmn)
            val myFix = MyFix(mlat, mlon, accMe, now / 1000, 0f, null)

            // ¿Me llegan sus paquetes? Directo por Bluetooth si está cerca; si no, por la malla cada ~20 s
            val rssi = if (cfg.ble && d < 90) bleRssi(d, nb) else null
            val link = rssi != null
            if (link) lastBleMs = now
            // Con nodos LoRa (Meshtastic) su posición llega cada ~30 s hasta 1–2 km aunque no haya datos
            val (every, p) = if (Hw.LORA in cfg.hw) 30 to 0.9 else sc.meshEvery to sc.meshP
            val other = rnd.u()
            if (link || (t % every == 0 && other < p)) {
                val (flat, flon) = toLatLon(gfe, gfn)
                lastFriendFix = Friend(MEMBER, lat = flat, lon = flon, accuracyM = accFr.toInt(), fixEpochSeconds = now / 1000, bleSeenAtMs = if (link) now else lastBleMs)
            }

            // ---------------------------------------------------- lo que ve la app
            var arrowBearing: Double? = null
            var directionKnown = false
            var estDist: Double? = null
            // Como la app (FindScreen): la estimación fusionada solo se usa si aporta algo más
            // que el GPS; si no, flecha del GPS como en la 1.x
            val fusedNow = fusion.estimates.value[MEMBER]?.estimate
            val gpsArrow = !cfg.fusion || fusedNow == null || !fusedNow.betterThanGps
            if (cfg.fusion) {
                // (las medidas se procesan más abajo; esta primera decisión usa la estimación anterior)
            }
            if (gpsArrow) {
                lastFriendFix?.let { f ->
                    val (e, n) = Enu.of(myFix.lat, myFix.lon, f.lat!!, f.lon!!)
                    estDist = hypot(e, n)
                    if (d < 30) errs += hypot(e - (fx - mx), n - (fy - my))
                    if (estDist!! > 4) { arrowBearing = bearingTo(e, n); directionKnown = true }
                }
            }
            if (cfg.fusion) {
                // Señales al filtro (código real)
                val myOdo = Near.Odo(myOdoE, myOdoN, mySteps, 0.0)
                fusion.myHeading = (walkHeading + myCompassBias + compassField(sc, mx, my) + 360) % 360
                fusion.myBaroHpa = 1013.0 + myBaroBias
                fusion.tick(now, myFix, listOfNotNull(lastFriendFix), if (cfg.steps) myOdo else null)
                if (link) {
                    repeat(3) { k -> bleRssi(d, nb, rs)?.let { fusion.onRssi(MEMBER, it.toInt(), now + k * 330L) } }
                    if (cfg.steps) fusion.onNear(MEMBER, Near.ODO, Near.data(Near.odo(Near.Odo(frOdoE, frOdoN, frSteps, frHeading))), myFix, lastFriendFix, now)
                    if (t % 5 == 0) fusion.onNear(MEMBER, Near.BARO, Near.data(Near.baro(1013.0 + frBaroBias - sc.friendHeight / 8.3)), myFix, lastFriendFix, now)
                }
                // Wi‑Fi RTT (los dos móviles deben tenerlo)
                if (cfg.phones.rtt && d < 50 && t % 3 != 2 && rs.u() < 0.8) {
                    val nlos = if (rs.u() < min(0.9, nb / 4)) rs.u(1.0, 5.0) else 0.0
                    fusion.onRange(MEMBER, Near.Tech.RTT, max(0.0, d + rttBias + rs.g() + nlos), 1.5, now)
                }
                // Channel Sounding (módulo Ranging de Android 16)
                if (cfg.rangingModule && cfg.phones.cs && d < 40 && link) {
                    val nlos = nb * rs.u(0.1, 0.6)
                    fusion.onRange(MEMBER, Near.Tech.CS, max(0.0, d + 0.3 * rs.g() + nlos), 0.3, now)
                }
                // UWB con ángulo
                if (cfg.phones.uwb && d < 12 && nb < 3) {
                    val trueB = bearingTo(fx - mx, fy - my)
                    val az = Geo.relativeAngle(trueB, walkHeading) + 8 * rs.g()
                    fusion.onUwb(MEMBER, d + 0.1 * rs.g() + nb * 0.2, az, now)
                }
                // GNSS bruto: a < 300 m, chunks cada 2 s
                if (cfg.gnss && d < 300) {
                    val (tow, mine) = myG.epoch(t, mx, my, 0.0, 0.0, cfg.smoothing)
                    fusion.onMyEpoch(tow, mine, geom)
                    val (ftow, theirs) = frG.epoch(t, fx, fy, fve, fvn, cfg.smoothing)
                    if (link && t % 2 == 0) {
                        val chunks = Gnss.chunks(ftow, theirs, Gnss.Band.L1, 15) +
                            (if (t % 4 == 0) Gnss.chunks(ftow, theirs, Gnss.Band.L5, 9) else emptyList())
                        chunks.forEach { c -> if (rsG.u() > 0.2) fusion.onNear(MEMBER, Near.GNSS, c, myFix, lastFriendFix, now + 300) }
                    }
                }
                // Sonido: el usuario pulsa "Medir con sonido" cuando la app lo ofrece (cerca y oyéndole)
                val est = fusion.estimates.value[MEMBER]?.estimate
                if (cfg.sound && est != null && est.distance < 15 && link && t >= nextSound) {
                    nextSound = t + 20; soundTries++
                    soundMeasure(rsS, d, sc.musicLevel(mx, my), nb)?.let { m ->
                        soundOk++
                        fusion.onRange(MEMBER, Near.Tech.SOUND, m, 0.1, now)
                    }
                }
                val e = fusion.estimates.value[MEMBER]?.estimate
                if (e != null && !gpsArrow) {
                    estDist = e.distance
                    directionKnown = e.showArrow
                    arrowBearing = e.bearing
                    if (d < 30) errs += hypot(e.east - (fx - mx), e.north - (fy - my))
                }
            }

            if (record != null) {
                fusion.estimates.value[MEMBER]?.estimate?.let { e -> record += com.faro.app.data.Recording.line("est", now, now, mapOf("m" to MEMBER, "dist" to e.distance)) }
                if (t % 10 == 0) record += com.faro.app.data.Recording.line("mark", now, now, mapOf("m" to MEMBER, "dist" to d, "label" to "verdad"))
            }
            // ---------------------------------------------------- baliza de luz
            if (cfg.light && sc.lightPossible && (estDist ?: 999.0) < 60 && d < 120) {
                if (lightRequestedAt < 0) {
                    lightRequestedAt = t
                    lightOnAt = if (rsL.u() < 0.85) t + rsL.r.nextInt(25) + 5 else Int.MAX_VALUE   // el amigo ve el aviso y levanta el móvil
                }
                if (t >= lightOnAt && t >= nextLightTry && t >= lightLockUntil) {
                    nextLightTry = t + 12                      // una detección tarda ~12 s con el detector real
                    val pDet = when { d < 15 -> 0.85; d < 30 -> 0.85 - (d - 15) / 15 * 0.2; d < 50 -> 0.65 - (d - 30) / 20 * 0.35; else -> 0.15 }
                    val pLos = exp(-(if (Hw.SELFIE in cfg.hw) 0.006 else 0.015) * sc.density(mx, my) * d)   // palo selfie: la luz va por encima de las cabezas
                    if (rsL.u() < pDet * pLos) {
                        lightLocks++
                        lightLockUntil = t + 15
                        val trueB = bearingTo(fx - mx, fy - my)
                        fusion.onBearing(MEMBER, (trueB + myCompassBias + compassField(sc, mx, my) + 3 * rsL.g() + 360) % 360, 5.0, "Luz", now)
                    }
                }
            }

            if (debug && t % 20 == 0) println("t=%3d d=%.1f est=%s dir=%s arrow=%s trueB=%.0f mode=%s".format(t, d, estDist?.let { "%.1f".format(it) }, directionKnown, arrowBearing?.let { "%.0f".format(it) }, bearingTo(fx - mx, fy - my),
                fusion.estimates.value[MEMBER]?.estimate?.let { "σb=%.0f maj=%.1f src=%s".format(it.bearingSigma, it.major, it.sources) }))
            // ---------------------------------------------------- hacia dónde anda la persona
            val compassErr = myCompassBias + compassField(sc, mx, my)
            if (t < lightLockUntil) {
                // Ve la luz en la pantalla: anda directo hacia ella (sin brújula)
                walkHeading = bearingTo(fx - mx, fy - my) + 4 * rnd.g()
            } else if (arrowBearing != null && directionKnown && (estDist ?: 0.0) > 2.5) {
                // Sigue la flecha: alinea el móvil con lo que marca SU brújula
                walkHeading = arrowBearing!! - compassErr + 8 * rnd.g()
                explore = 0.0
            } else if (estDist != null && (estDist ?: 0.0) > 2.5 && !gpsArrow) {
                // "Sé la distancia pero no la dirección: camina 5–10 m recto y luego gira a un lado"
                // (en zigzag: derecha, izquierda… para no volver al mismo sitio)
                explore += 1.0
                if (explore > 8) { walkHeading += if (zig) 90 else -90; zig = !zig; explore = 0.0 }
            } else {
                // La app dice "está aquí cerca": búsqueda en cuadrado creciente mirando alrededor
                // (lo que haría una persona; mismo comportamiento en todas las versiones)
                squareLeft -= 1.0
                if (squareLeft <= 0) { squareLeg++; squareLeft = 3.0 * ((squareLeg + 1) / 2); walkHeading += 90 }
            }
            if (arrowBearing != null && (estDist ?: 0.0) > 2.5) { squareLeg = 0; squareLeft = 3.0 }
            val v = 1.3 / (1 + 0.5 * rhoMe)
            val h = Math.toRadians(walkHeading)
            mx += v * sin(h); my += v * cos(h); walked += v
            // Sus pasos medidos (rumbo afectado por el metal, aunque la app corrige una parte con el GPS)
            val hm = Math.toRadians(walkHeading + 0.6 * compassErr + 5 * rnd.g())
            myOdoE += v * myStepScale * sin(hm); myOdoN += v * myStepScale * cos(hm); mySteps++
        }
        return Run(false, sc.maxS, startDist, errs.takeIf { it.isNotEmpty() }?.sorted()?.get(errs.size / 2), walked, lightLocks, soundOk, soundTries)
    }

    // ================================================================== campañas

    data class Summary(val cfg: Config, val sc: Scenario, val runs: List<Run>) {
        val foundPct get() = 100.0 * runs.count { it.found } / runs.size
        /** Mediana del tiempo (los no encontrados cuentan como 300 s: es una cota inferior). */
        val medianS get() = runs.map { it.seconds }.sorted()[runs.size / 2]
        val p90S get() = runs.map { it.seconds }.sorted()[(runs.size * 0.9).toInt().coerceAtMost(runs.size - 1)]
        val estErr get() = runs.mapNotNull { it.estErrNear }.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }
        val extraWalk get() = runs.filter { it.found }.map { it.walked / it.startDist }.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }
    }

    fun campaign(sc: Scenario, cfg: Config, n: Int, seed0: Long = 1000): Summary =
        Summary(cfg, sc, (0 until n).map { run(sc, cfg, seed0 + it) })

    fun line(s: Summary) = "%-28s %-22s encontrados %3.0f%%  mediana %3d s  p90 %3d s  error a <30 m %5.1f m  recorrido %.1f×".format(
        s.sc.name.take(28), s.cfg.name, s.foundPct, s.medianS, s.p90S, s.estErr, s.extraWalk,
    )
}
