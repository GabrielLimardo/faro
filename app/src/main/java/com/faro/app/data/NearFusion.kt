package com.faro.app.data

import com.faro.app.core.BaroCalibrator
import com.faro.app.core.Enu
import com.faro.app.core.Friend
import com.faro.app.core.FriendTracker
import com.faro.app.core.Gnss
import com.faro.app.core.Near
import com.faro.app.core.PairCalibration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** Lo que la interfaz necesita de la estimación fusionada de un amigo. */
data class FusedInfo(
    val estimate: FriendTracker.Estimate,
    /** Metros que el amigo está por encima (+) o por debajo (−); null si no hay barómetros. */
    val heightDiff: Double?,
    val heightCalibrated: Boolean,
    val updatedMs: Long,
    /** Esta pareja de móviles ya está calibrada (RSSI/RTT aprendidos al encontraros). */
    val pairCalibrated: Boolean = false,
)

/**
 * Orquesta la fusión de todas las señales por amigo. Recibe medidas de cualquier hilo
 * (todas las funciones están sincronizadas) y publica [estimates] para la interfaz.
 */
class NearFusion {
    private val trackers = HashMap<Int, FriendTracker>()
    private val lastOdo = HashMap<Int, Pair<Near.Odo, Long>>()
    private val usedOdo = HashMap<Int, Near.Odo>()
    private val friendBaro = HashMap<Int, Pair<Double, Long>>()
    private val baroCal = HashMap<Int, BaroCalibrator>()
    private val assemblers = HashMap<Int, Gnss.Assembler>()
    private val lastRssiMs = HashMap<Int, Long>()
    private val lastAbsMs = HashMap<Int, Long>()
    private val lastDd = HashMap<Int, Long>()
    private val myEpochs = ArrayDeque<Triple<Long, List<Gnss.Obs>, Map<Int, Gnss.SatGeom>>>()
    private var myLastOdo: Near.Odo? = null
    private var lastPredictMs = 0L
    @Volatile var myBaroHpa: Double? = null
    @Volatile var myHeading: Double = 0.0

    // ------------------------------------------------------------------ grabación (modo registro)
    /** Recibe TODO lo que entra al filtro, para poder reproducirlo luego exactamente igual. */
    fun interface Tap { fun event(type: String, nowMs: Long, fields: Map<String, Any?>) }
    @Volatile var tap: Tap? = null
    /** Lo que se ha visto del GNSS de este móvil (null = aún no hay datos brutos). */
    @Volatile var seenL5: Boolean? = null; private set
    @Volatile var seenCarrier: Boolean? = null; private set
    private var depth = 0

    /** Solo se graban las llamadas de fuera (no las internas, p. ej. onUwb → onRange). */
    private inline fun <T> entry(type: String, nowMs: Long, fields: () -> Map<String, Any?>, body: () -> T): T {
        val top = depth == 0
        depth++
        try {
            if (top) tap?.let { t -> runCatching { t.event(type, nowMs, fields()) } }
            return body()
        } finally { depth-- }
    }

    private val _estimates = MutableStateFlow<Map<Int, FusedInfo>>(emptyMap())
    val estimates: StateFlow<Map<Int, FusedInfo>> = _estimates.asStateFlow()

    private fun tracker(id: Int) = trackers.getOrPut(id) { FriendTracker(seed = id) }

    // ------------------------------------------------------------------ calibración por pareja
    private val cal = HashMap<Int, PairCalibration>()
    private val lastAutoCal = HashMap<Int, Long>()
    /** Carga la calibración guardada de un amigo (la pone el repositorio). */
    @Volatile var calStore: ((Int) -> PairCalibration?)? = null
    /** Se llama cuando cambia la calibración de un amigo, para guardarla. */
    @Volatile var onCalibrated: ((Int, PairCalibration) -> Unit)? = null

    fun calibration(id: Int): PairCalibration = synchronized(this) { cal.getOrPut(id) { calStore?.invoke(id) ?: PairCalibration() } }

    /** "¡Lo encontré!": estáis juntos (~0,8 m). Calibra barómetro, RSSI y RTT de la pareja. */
    @Synchronized fun foundTogether(member: Int, nowMs: Long = System.currentTimeMillis()) = entry("found", nowMs, { mapOf("m" to member, "baro" to myBaroHpa) }) {
        calibrateBaro(member)
        val c = calibration(member)
        if (c.calibrateAt(0.8, nowMs)) onCalibrated?.invoke(member, c)
    }

    @Synchronized fun reset() {
        trackers.clear(); lastOdo.clear(); usedOdo.clear(); friendBaro.clear(); assemblers.clear(); myEpochs.clear()
        _estimates.value = emptyMap()
    }

    // ------------------------------------------------------------------ mis propias señales

    @Synchronized fun onMyEpoch(towMs: Long, obs: List<Gnss.Obs>, geom: Map<Int, Gnss.SatGeom>) = entry("epoch", towMs, { mapOf("obs" to obs, "geom" to geom) }) {
        if (obs.any { it.band == Gnss.Band.L5 }) seenL5 = true else if (seenL5 == null) seenL5 = false
        if (obs.any { it.adr != null }) seenCarrier = true else if (seenCarrier == null) seenCarrier = false
        myEpochs.addLast(Triple(towMs, obs, geom))
        while (myEpochs.size > 12) myEpochs.removeFirst()
    }

    fun latestMyEpoch() = synchronized(this) { myEpochs.lastOrNull() }

    /**
     * Paso de tiempo: mueve las partículas con mis pasos y los del amigo, y añade la
     * diferencia de posiciones GPS. Llamar ~1 vez por segundo mientras se busca.
     */
    @Synchronized fun tick(nowMs: Long, myFix: MyFix?, friends: List<Friend>, myOdo: Near.Odo?) = entry("tick", nowMs, {
        mapOf("fix" to myFix, "friends" to friends.filter { it.hasFix }, "odo" to myOdo, "hdg" to myHeading, "baro" to myBaroHpa)
    }) {
        val dt = if (lastPredictMs == 0L) 1.0 else (nowMs - lastPredictMs) / 1000.0
        lastPredictMs = nowMs
        val myMove = myOdo?.let { o -> myLastOdo?.let { p -> o.eastM - p.eastM to o.northM - p.northM } }
        myLastOdo = myOdo
        for ((id, t) in trackers) {
            val fo = lastOdo[id]?.takeIf { nowMs - it.second < 5_000 }?.first
            val fMove = fo?.let { o -> usedOdo[id]?.let { p -> o.eastM - p.eastM to o.northM - p.northM } }
            if (fo != null) usedOdo[id] = fo
            t.predict(dt.coerceIn(0.05, 10.0), myMove, fMove)
        }
        // GPS absoluto de ambos (cada ~2 s, con la incertidumbre inflada: su error está correlado en el tiempo)
        if (myFix != null) for (f in friends) {
            if (!f.hasFix || nowMs - (lastAbsMs[f.memberId] ?: -100_000) < 8_000) continue
            val age = (nowMs / 1000 - f.fixEpochSeconds).coerceAtLeast(0)
            if (age > 600) continue
            lastAbsMs[f.memberId] = nowMs
            val (e, n) = Enu.of(myFix.lat, myFix.lon, f.lat!!, f.lon!!)
            if (hypot(e, n) > 2_000) continue
            // El error del GPS cambia despacio (τ ≈ 30 s): medidas cada 2 s NO son independientes
            // y el filtro acababa "seguro" (±5 m) de una posición 10 m desviada (lo destapó el
            // simulador delante del escenario). Una cada 8 s: ~4 por tiempo de correlación.
            val sigma = 1.5 * sqrt(myFix.accuracy.toDouble().let { it * it } + f.accuracyM.toDouble().let { it * it }) + 0.3 * age
            tracker(f.memberId).updatePosition(e, n, max(sigma, 4.0), nowMs)
        }
        publish(nowMs)
    }

    // ------------------------------------------------------------------ medidas

    @Synchronized fun onRssi(member: Int, rssi: Int, nowMs: Long) = entry("rssi", nowMs, { mapOf("m" to member, "v" to rssi) }) {
        if (nowMs - (lastRssiMs[member] ?: 0) < 700) return
        lastRssiMs[member] = nowMs
        val c = calibration(member)
        c.onRssi(rssi.toDouble(), nowMs)
        tracker(member).updateRssi(rssi.toDouble(), nowMs, txAt1m = c.txAt1m)
    }

    @Synchronized fun onRange(member: Int, tech: Near.Tech, meters: Double, sigma: Double, nowMs: Long) = entry("range", nowMs, {
        mapOf("m" to member, "tech" to tech.name, "d" to meters, "s" to sigma)
    }) {
        val c = calibration(member)
        var m = meters; var s = sigma
        if (tech == Near.Tech.RTT) {
            c.onRtt(meters, nowMs)
            m = c.correctRtt(meters)
            if (c.rttCalibrated) s *= 0.8
        }
        val nlos = when (tech) { Near.Tech.UWB -> 0.6; Near.Tech.RTT -> if (c.rttCalibrated) 2.0 else 3.0; Near.Tech.SOUND -> 0.8; Near.Tech.CS -> 1.0 }
        tracker(member).updateRange(m, s, nowMs, tech.label, nlos)
        // Una distancia muy precisa (UWB/sonido) sirve de "verdad" para afinar RSSI y RTT
        if (tech != Near.Tech.RTT && sigma < 0.3 && meters < 15 && nowMs - (lastAutoCal[member] ?: 0) > 10_000) {
            lastAutoCal[member] = nowMs
            if (c.calibrateAt(meters, nowMs, weight = 0.5)) onCalibrated?.invoke(member, c)
        }
        // Si estamos a menos de 2 m, aprovechamos para calibrar los barómetros
        if (meters < 2 && sigma < 0.5) calibrateBaro(member)
        publish(nowMs)
    }

    /** UWB con ángulo: el acimut es relativo al móvil; con mi rumbo lo hago absoluto. */
    @Synchronized fun onUwb(member: Int, distance: Double?, azimuthDeg: Double?, nowMs: Long) = entry("uwb", nowMs, {
        mapOf("m" to member, "d" to distance, "az" to azimuthDeg, "hdg" to myHeading)
    }) {
        distance?.let { onRange(member, Near.Tech.UWB, it, 0.15, nowMs) }
        azimuthDeg?.let { tracker(member).updateBearing((myHeading + it + 360) % 360, 15.0, nowMs, "UWB") }
        publish(nowMs)
    }

    @Synchronized fun onBearing(member: Int, bearing: Double, sigma: Double, tag: String, nowMs: Long) = entry("bearing", nowMs, {
        mapOf("m" to member, "b" to bearing, "s" to sigma, "tag" to tag)
    }) {
        tracker(member).updateBearing(bearing, sigma, nowMs, tag)
        publish(nowMs)
    }

    @Synchronized fun calibrateBaro(member: Int) = entry("calbaro", -1, { mapOf("m" to member, "baro" to myBaroHpa) }) {
        val me = myBaroHpa ?: return
        val fr = friendBaro[member]?.first ?: return
        baroCal.getOrPut(member) { BaroCalibrator() }.calibrate(me, fr)
    }

    /** Mensajes de campo cercano del amigo. Devuelve una distancia compartida si la hubo. */
    @Synchronized fun onNear(member: Int, type: Int, data: ByteArray, myFix: MyFix?, friendFix: Friend?, nowMs: Long) = entry("near", nowMs, {
        mapOf("m" to member, "type" to type, "data" to data, "fix" to myFix, "friend" to friendFix?.takeIf { it.hasFix })
    }) {
        when (type) {
            Near.ODO -> lastOdo[member] = Near.readOdo(data) to nowMs
            Near.BARO -> friendBaro[member] = Near.readBaro(data) to nowMs
            Near.HEARD -> Near.readHeard(data).firstOrNull { it.first == myId }?.let { (_, r) -> onRssi(member, r, nowMs) }
            Near.RANGE -> Near.readRange(data)?.takeIf { it.target == myId }?.let { onRange(member, it.tech, it.meters, it.sigma, nowMs) }
            Near.GNSS -> {
                val asm = assemblers.getOrPut(member) { Gnss.Assembler() }
                val done = listOfNotNull(asm.add(Gnss.parseChunk(data), nowMs)) + asm.flushStale(nowMs)
                done.forEach { ep -> solveBaseline(member, ep, myFix, friendFix, nowMs) }
            }
        }
        publish(nowMs)
    }

    @Volatile var myId: Int = 0

    private fun solveBaseline(member: Int, ep: Gnss.FriendEpoch, myFix: MyFix?, friendFix: Friend?, nowMs: Long) {
        val tow24 = ep.tow24; val friend = ep.sats
        // Mi época más cercana (las épocas van en ms de la semana GPS; el amigo manda 24 bits)
        val mine = myEpochs.minByOrNull { Math.floorMod((it.first and 0xFFFFFF) - tow24, 1L shl 24).let { d -> minOf(d, (1L shl 24) - d) } } ?: return
        val dtMs = ((tow24 - (mine.first and 0xFFFFFF)).let { if (it > (1 shl 23)) it - (1 shl 24) else if (it < -(1 shl 23)) it + (1 shl 24) else it })
        if (kotlin.math.abs(dtMs) > 600) return
        // Llevo mis pseudodistancias al mismo instante que las del amigo
        val aligned = mine.second.filter { it.band == ep.band }.map { it.copy(pr = it.pr + it.prRate * dtMs / 1000.0) }
        // Solo con código suavizado por la FASE (≥ 20 s) en al menos 6 satélites. Con código
        // bruto o suavizado solo con Doppler, entre la gente el multitrayecto sesga la doble
        // diferencia y el simulador mostró que empeoraba la búsqueda (40 % encontrados frente
        // a 87 % sin ella delante del escenario). Mejor no usarla que usarla mal.
        if (aligned.count { it.carrier && it.smoothN >= 20 } < 6) return
        val hd = heightDiffRaw(member, nowMs)
        val sol = Gnss.solve(aligned, friend, mine.third, heightDiff = hd, heightSigma = if (baroCal[member]?.calibrated == true) 1.5 else 4.0) ?: return
        // Comprobación de cordura con el GPS normal: la doble diferencia solo es fiable < ~300 m
        if (myFix != null && friendFix?.hasFix == true) {
            val (e, n) = Enu.of(myFix.lat, myFix.lon, friendFix.lat!!, friendFix.lon!!)
            val tol = 3 * sqrt(myFix.accuracy.toDouble().let { it * it } + friendFix.accuracyM.toDouble().let { it * it }) + 30
            if (hypot(e, n) > 280 || hypot(sol.east - e, sol.north - n) > tol) return
        }
        // Pocos satélites o residuos grandes (gente tapando el cielo, reflejos): mejor no usarla
        if (sol.sats < 6 || sol.rms > 10) return
        // El multitrayecto cambia despacio (τ ≈ 15–30 s): épocas seguidas NO son independientes.
        // Usarlas como si lo fueran hace al filtro creérselo demasiado (el simulador lo
        // demostró: empeoraba delante del escenario). Una cada 4 s por banda, con varianza ×4.
        val key = member * 2 + ep.band.code
        if (nowMs - (lastDd[key] ?: Long.MIN_VALUE / 2) < 4_000) return
        lastDd[key] = nowMs
        val infl = (1 + sol.rms / 5).let { it * it } * 4.0 * (if (ep.band == Gnss.Band.L5) 1.3 else 1.0)
        tracker(member).updateBaseline(sol.east, sol.north, sol.cee * infl, sol.cnn * infl, sol.cen * infl, nowMs)
    }

    private fun heightDiffRaw(member: Int, nowMs: Long): Double? {
        val me = myBaroHpa ?: return null
        val fr = friendBaro[member]?.takeIf { nowMs - it.second < 60_000 }?.first ?: return null
        return baroCal.getOrPut(member) { BaroCalibrator() }.heightDiff(me, fr)
    }

    private fun publish(nowMs: Long) {
        _estimates.value = trackers.mapNotNull { (id, t) ->
            if (nowMs - t.lastUpdateMs > 5 * 60_000) return@mapNotNull null
            t.estimate(nowMs)?.let { est ->
                val hd = heightDiffRaw(id, nowMs)
                val c = cal[id]
                id to FusedInfo(est, hd, baroCal[id]?.calibrated == true, t.lastUpdateMs, c != null && (c.rssiCalibrated || c.rttCalibrated))
            }
        }.toMap()
    }
}
