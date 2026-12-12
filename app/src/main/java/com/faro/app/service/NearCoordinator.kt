package com.faro.app.service

import android.content.Context
import com.faro.app.core.Acoustic
import com.faro.app.core.Crypto
import com.faro.app.core.Enu
import com.faro.app.core.Gnss
import com.faro.app.core.Mode
import com.faro.app.core.Near
import com.faro.app.core.RawPacket
import com.faro.app.data.FaroRepository
import kotlin.math.hypot

/**
 * Búsqueda fina: enciende los sensores caros solo cuando hace falta y reparte por radio
 * lo que el amigo necesita para localizarte (pasos, presión, pseudodistancias, RSSI…).
 *
 *  - Modo Buscar: pasos + barómetro (consumo bajo).
 *  - Pantalla Buscar abierta y amigo a < 300 m: además GNSS bruto con seguimiento completo,
 *    Wi‑Fi RTT y anuncios Bluetooth cada 300 ms.
 */
class NearCoordinator(context: Context, private val repo: FaroRepository, private val aware: AwareEngine) {
    private val gnss = GnssRawEngine(context) { tow, obs, geom ->
        repo.fusion.onMyEpoch(tow, obs, geom)
        pendingEpoch = tow to obs
    }
    val pdr = PdrEngine(context)
    private val baro = BaroEngine(context)
    private val sound = AcousticEngine(context)
    val ranging = RangingEngine(context, { enqueue(it, front = true) }) { member, tech, d, s ->
        repo.fusion.onRange(member, tech, d, s, System.currentTimeMillis())
    }.also { it.probe() }
    /** Capacidades que anuncia cada amigo ([Near.CAP_RANGING], [Near.CAP_LIGHT]). */
    val friendCaps = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private var lastCaps = 0L

    private val queue = ArrayDeque<RawPacket>()
    @Volatile private var pendingEpoch: Pair<Long, List<Gnss.Obs>>? = null
    private var lastOdo = 0L; private var lastBaro = 0L; private var lastHeard = 0L; private var lastGnss = 0L
    private var lastTick = 0L; private var lastRtt = 0L; private var gnssRound = 0

    /** true si estamos en búsqueda fina (rotación de anuncios rápida). */
    var fine = false
        private set

    fun tick(now: Long, mode: Mode) {
        // En modo registro completo se encienden todos los sensores para grabarlo todo; en "solo batería" no
        val recording = repo.recorder.forcesSensors
        val searching = mode == Mode.SEARCH || recording
        if (searching) { pdr.start(); baro.start() } else { pdr.stop(); baro.stop() }
        repo.fusion.myHeading = pdr.deviceHeading
        repo.fusion.myBaroHpa = baro.hPa
        repo.fusion.myId = repo.memberId

        val target = repo.uwbTarget.value
        val fix = repo.myFix.value
        val friend = target?.let { id -> repo.friends.value.firstOrNull { it.memberId == id } }
        val nearByGps = friend?.hasFix == true && fix != null && Enu.of(fix.lat, fix.lon, friend.lat!!, friend.lon!!).let { hypot(it.first, it.second) } < 300
        val heard = friend != null && now - friend.bleSeenAtMs < 20_000
        fine = target != null && (nearByGps || heard)
        if (fine || recording) gnss.start() else gnss.stop()
        if (!fine) ranging.stop()

        if (now - lastTick >= 1_000) {
            lastTick = now
            repo.fusion.tick(now, fix, repo.friends.value, if (searching) pdr.odo() else null)
        }
        if (!searching) { queue.clear(); return }

        // Lo que mando al grupo (todo cifrado, solo directo)
        if (now - lastOdo >= 1_000) { lastOdo = now; enqueue(Near.odo(pdr.odo())) }
        if (now - lastBaro >= 5_000) { lastBaro = now; baro.hPa?.let { enqueue(Near.baro(it)) } }
        if (now - lastHeard >= 2_000) {
            lastHeard = now
            val list = repo.rssiSmoothed.entries.sortedByDescending { it.value }.take(6).map { it.key to it.value.toInt() }
            if (list.isNotEmpty()) enqueue(Near.heard(list))
        }
        if (fine && now - lastGnss >= 2_000) {
            pendingEpoch?.let { (tow, obs) ->
                lastGnss = now; gnssRound++
                Gnss.chunks(tow, obs, Gnss.Band.L1, 15).forEach { enqueue(Near.wrap(Near.GNSS, it)) }
                // L5 cada 4 s (no todos los móviles la tienen; así no saturamos el canal)
                if (gnssRound % 2 == 0) Gnss.chunks(tow, obs, Gnss.Band.L5, 9).forEach { enqueue(Near.wrap(Near.GNSS, it)) }
            }
        }
        // Le digo al amigo qué sé hacer; si los dos tenemos el módulo Ranging, arrancamos sesión
        if (now - lastCaps >= 10_000) {
            lastCaps = now
            enqueue(Near.caps((if (ranging.supported) Near.CAP_RANGING else 0) or Near.CAP_LIGHT))
        }
        if (fine && target != null && ranging.supported && (friendCaps[target] ?: 0) and Near.CAP_RANGING != 0) ranging.ensure(target, repo.memberId)
        // Wi‑Fi RTT al amigo que busco
        if (fine && target != null && now - lastRtt >= 1_500) {
            lastRtt = now
            aware.rangeTo(target) { d, s ->
                val t = System.currentTimeMillis()
                repo.fusion.onRange(target, Near.Tech.RTT, d, s, t)
                enqueue(Near.range(Near.Range(target, Near.Tech.RTT, d, s)))
            }
        }
        while (queue.size > 24) queue.removeFirst()
    }

    fun onFix(f: com.faro.app.data.MyFix) = pdr.onFix(f)

    private fun enqueue(payload: ByteArray, front: Boolean = false) {
        val p = repo.buildNearPacket(payload) ?: return
        if (front) queue.addFirst(p) else queue.addLast(p)
    }

    fun poll(): RawPacket? = queue.removeFirstOrNull()
    fun snapshot(max: Int = 9): List<RawPacket> = queue.take(max)

    // ------------------------------------------------------------------ medir con sonido

    private data class Session(val id: Int, val peer: Int, val initiator: Boolean, var mine: Double? = null, var theirs: Double? = null, var snr: Double = 0.0)
    private var session: Session? = null

    fun soundAvailable() = sound.available()

    /** Pido al amigo que encienda la baliza de luz (voy a buscarle con la cámara). */
    fun requestLight(peer: Int) = repeat(3) { enqueue(Near.lightReq(peer), front = true) }

    /** El usuario pulsa "Medir con sonido". */
    fun startSound(peer: Int) {
        if (sound.busy) return
        val id = (Crypto.randomBytes(1)[0].toInt() and 0xFF).coerceAtLeast(1)
        session = Session(id, peer, true)
        repeat(3) { enqueue(Near.soundReq(id, peer), front = true) }
        repo.soundStatus.value = "Escuchando… (los dos móviles pitarán)"
        sound.run(initiator = true) { res -> onMine(id, res) }
    }

    /** Llega una propuesta o un resultado del amigo. */
    fun onEvent(from: Int, type: Int, data: ByteArray) {
        when (type) {
            Near.CAPS -> friendCaps[from] = Near.readCaps(data)
            Near.OOB -> ranging.onOob(from, repo.memberId, data)
            Near.SOUND_REQ -> {
                val (id, target) = Near.readSoundReq(data)
                if (target != repo.memberId || sound.busy || session?.id == id) return
                session = Session(id, from, false)
                repo.soundStatus.value = "Tu amigo está midiendo con sonido…"
                sound.run(initiator = false) { res -> onMine(id, res) }
            }
            Near.SOUND_REP -> {
                val r = Near.readSoundRep(data)
                val s = session ?: return
                if (r.session != s.id || from != s.peer) return
                s.theirs = r.delta
                finish(s)
            }
        }
    }

    private fun onMine(id: Int, res: Pair<Double, Double>?) {
        val s = session ?: return
        if (s.id != id) return
        if (res == null) {
            repo.soundStatus.value = "No se oyó el pitido: acercaos, subid el volumen y apartaos de los altavoces"
            session = null
            return
        }
        s.mine = res.first; s.snr = res.second
        repeat(3) { enqueue(Near.soundRep(Near.SoundRep(s.id, s.peer, res.first, res.second.toInt(), s.initiator)), front = true) }
        finish(s)
    }

    private fun finish(s: Session) {
        val mine = s.mine ?: return
        val theirs = s.theirs ?: return
        val d = if (s.initiator) Acoustic.distance(mine, theirs) else Acoustic.distance(theirs, mine)
        session = null
        if (d !in 0.0..40.0) { repo.soundStatus.value = "Medida no válida, prueba otra vez"; return }
        val sigma = if (s.snr > 25) 0.05 else 0.15
        repo.fusion.onRange(s.peer, Near.Tech.SOUND, d, sigma, System.currentTimeMillis())
        repo.soundResult.value = s.peer to d
        repo.soundStatus.value = null
        enqueue(Near.range(Near.Range(s.peer, Near.Tech.SOUND, d, sigma)))
    }

    fun stop() { gnss.stop(); pdr.stop(); baro.stop(); ranging.stop() }
}
