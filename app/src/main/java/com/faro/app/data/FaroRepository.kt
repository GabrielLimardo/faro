package com.faro.app.data

import android.content.Context
import com.faro.app.core.AckPayload
import com.faro.app.core.Channel
import com.faro.app.core.ChatMessage
import com.faro.app.core.Outbox
import com.faro.app.core.TextPayload
import com.faro.app.core.UwbInfo
import com.faro.app.core.Friend
import com.faro.app.core.FriendBook
import com.faro.app.core.GroupKeys
import com.faro.app.core.MeshRelay
import com.faro.app.core.Mode
import com.faro.app.core.NamePayload
import com.faro.app.core.PacketKind
import com.faro.app.core.PacketSealer
import com.faro.app.core.PositionPayload
import com.faro.app.core.PowerPolicy
import com.faro.app.core.Protocol
import com.faro.app.core.RawPacket
import com.faro.app.core.RssiTracker
import com.faro.app.core.Spot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

data class MyFix(val lat: Double, val lon: Double, val accuracy: Float, val epochSeconds: Long, val speed: Float, val bearing: Float?)

data class LinkStatus(
    val serviceRunning: Boolean = false,
    val bluetoothOn: Boolean = false,
    val advertising: Boolean = false,
    val scanning: Boolean = false,
    val relayLastOkMs: Long = 0,
    val relayLastError: String? = null,
    val smsLastSentMs: Long = 0,
    val packetsHeard: Int = 0,
    val packetsRelayed: Int = 0,
    val strangersNearby: Int = 0,
    val battery: Int = -1,
    val charging: Boolean = false,
    val temperatureC: Float = 0f,
    val awareOn: Boolean = false,
    val awarePeers: Int = 0,
    val loraConnected: Boolean = false,
    val loraSent: Int = 0,
    val uwbActive: Boolean = false,
    /** Veces que el bucle del servicio se paró más de 5 s, y duración del último hueco (ms). */
    val tickGaps: Int = 0,
    val lastGapMs: Long = 0,
    /** Fallos del chip Bluetooth al anunciar / escanear y último código de error. */
    val bleAdvErrors: Int = 0,
    val bleScanErrors: Int = 0,
    val bleLastErrorCode: Int = 0,
)

/** Fuente única de verdad, compartida por el servicio, la interfaz y el receptor de SMS. */
class FaroRepository(context: Context) {
    val prefs = Prefs(context.applicationContext)

    private val book = FriendBook()
    private val trackers = HashMap<Int, RssiTracker>()
    val mesh = MeshRelay()

    private val _friends = MutableStateFlow<List<Friend>>(emptyList())
    val friends: StateFlow<List<Friend>> = _friends.asStateFlow()

    private val _spots = MutableStateFlow(prefs.spots)
    val spots: StateFlow<List<Spot>> = _spots.asStateFlow()

    private val _myFix = MutableStateFlow<MyFix?>(null)
    val myFix: StateFlow<MyFix?> = _myFix.asStateFlow()

    private val _mode = MutableStateFlow(Mode.REST)
    val mode: StateFlow<Mode> = _mode.asStateFlow()
    var searchUntilMs = 0L
        private set

    private val _status = MutableStateFlow(LinkStatus())
    val status: StateFlow<LinkStatus> = _status.asStateFlow()

    private val _group = MutableStateFlow(prefs.group)
    val group: StateFlow<Group?> = _group.asStateFlow()

    private val _messages = MutableStateFlow(prefs.messages)
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private val _incomingMessage = MutableStateFlow<ChatMessage?>(null)
    val incomingMessage: StateFlow<ChatMessage?> = _incomingMessage.asStateFlow()
    val outbox = Outbox()
    val fest = FestStore(context.applicationContext, { code, data, display -> sendSystemSeq(code, data, display) }, { prefs.memberId })
    private val ackBox = Outbox(ttlMs = 2 * 60_000L)

    /** Amigo con el que la pantalla de búsqueda quiere medir por UWB (null = nadie). */
    private val _uwbTarget = MutableStateFlow<Int?>(null)
    val uwbTarget: StateFlow<Int?> = _uwbTarget.asStateFlow()
    private val uwbPeers = HashMap<Int, Pair<UwbInfo, Long>>()

    /** Cada lectura Bluetooth directa de un amigo (miembro, RSSI): para "Gira para localizar". */
    val rssiSamples = kotlinx.coroutines.flow.MutableSharedFlow<Pair<Int, Int>>(extraBufferCapacity = 256)

    /** Evento para avisar "X te está buscando". */
    private val _alerts = MutableStateFlow<Friend?>(null)
    val alerts: StateFlow<Friend?> = _alerts.asStateFlow()

    @Volatile private var sealer: PacketSealer? = prefs.group?.let { PacketSealer(GroupKeys(it.key)) }
    @Volatile var lastHeardMs = 0L
        private set

    /** Paquetes que sello yo: distingue mis ecos de otro móvil con mi mismo número de miembro. */
    private val collisions = com.faro.app.core.CollisionDetector(System.currentTimeMillis() / 1000)

    /** Aviso para la interfaz: mi número de miembro cambió porque otro móvil del grupo tenía el mismo. */
    val idChangedNotice = MutableStateFlow(false)

    private fun ownSeal(s: PacketSealer, kind: PacketKind, seq: Int, payload: ByteArray, ttl: Int = Protocol.MAX_TTL): RawPacket =
        s.seal(prefs.memberId, kind, seq, payload, ttl).also { collisions.recordOwn(it) }

    /** Cambia mi número de miembro a uno libre. Devuelve true si lo cambió (como mucho 1 vez por minuto). */
    internal fun resolveIdCollision(nowMs: Long): Boolean {
        if (!collisions.mayReroll(nowMs)) return false
        val avoid = _friends.value.map { it.memberId }.toSet() + prefs.memberId
        val newId = prefs.rerollMemberId(avoid)
        fusion.myId = newId
        publishFriends()
        recorder.takeIf { it.active }?.log("id_collision", mapOf("new" to newId))
        idChangedNotice.value = true
        return true
    }
    private val strangers = HashMap<Long, Long>()

    init {
        prefs.friendNames.forEach { (id, n) -> book.rename(id, n) }
        publishFriends()
    }

    val keys: GroupKeys? get() = _group.value?.let { GroupKeys(it.key) }
    val memberId: Int get() = prefs.memberId

    // ---------- Grupo ----------

    fun createGroup(name: String) = joinGroup(name.ifBlank { "Mi grupo" }, com.faro.app.core.Crypto.randomBytes(32))

    fun joinGroup(name: String, key: ByteArray) {
        runCatching { fusion.reset() }
        val g = Group(name, key)
        prefs.group = g
        _group.value = g
        sealer = PacketSealer(GroupKeys(key))
        book.clear(); trackers.clear()
        publishFriends()
    }

    fun leaveGroup() {
        prefs.group = null
        _group.value = null
        sealer = null
        book.clear(); trackers.clear()
        publishFriends()
        setMode(Mode.REST)
    }

    /**
     * «Borrar todos mis datos»: vacía ajustes, mensajes, puntos, recorrido, fotos, grabaciones, ficha médica y
     * demás, en memoria y en disco. El servicio debe pararse antes (la interfaz lo hace).
     */
    fun wipeAll(context: Context) {
        runCatching { if (recorder.active) recorder.stop() }
        leaveGroup()
        runCatching { fusion.reset() }
        _messages.value = emptyList(); _spots.value = emptyList(); _incomingMessage.value = null; _alerts.value = null
        outbox.clear(); ackBox.clear()
        fest.wipe()
        prefs.wipe()
        com.faro.app.core.DataWipe.clearDir(context.applicationContext.filesDir)
        com.faro.app.core.DataWipe.clearDir(context.applicationContext.cacheDir)
        fusion.myId = prefs.memberId
        idChangedNotice.value = false
        publishFriends()
    }

    fun renameFriend(id: Int, name: String) {
        book.rename(id, name)
        prefs.friendNames = prefs.friendNames + (id to name)
        publishFriends()
    }

    // ---------- Modo ----------

    fun setMode(m: Mode) {
        searchUntilMs = if (m == Mode.SEARCH) System.currentTimeMillis() + PowerPolicy.SEARCH_TIMEOUT_MS else 0
        _mode.value = m
    }

    fun expireSearchIfNeeded(nowMs: Long) {
        if (_mode.value == Mode.SEARCH && nowMs > searchUntilMs) setMode(Mode.REST)
    }

    fun dismissAlert() { _alerts.value = null }
    fun dismissIncomingMessage() { _incomingMessage.value = null }

    // ---------- Mensajes cortos ----------

    fun sendText(code: Int, free: String): Boolean {
        val s = sealer ?: return false
        val seq = prefs.nextSeq()
        val p = ownSeal(s, PacketKind.TEXT, seq, TextPayload.encode(code, free))
        val now = System.currentTimeMillis()
        outbox.add(p, seq, now)
        mesh.markSeen(p, now)
        addMessage(ChatMessage(0, code = code, free = TextPayload.decode(TextPayload.encode(code, free)).second, seq = seq, atMs = now))
        return true
    }

    /** Mensaje de sistema del festival (favoritos, SOS, gastos…): entrega fiable como un mensaje. */
    fun sendSystem(code: Int, data: ByteArray, display: String?): Boolean = sendSystemSeq(code, data, display) >= 0

    fun sendSystemSeq(code: Int, data: ByteArray, display: String?): Int {
        val s = sealer ?: return -1
        val seq = prefs.nextSeq()
        val p = ownSeal(s, PacketKind.TEXT, seq, TextPayload.encodeRaw(code, data))
        val now = System.currentTimeMillis()
        outbox.add(p, seq, now)
        mesh.markSeen(p, now)
        if (display != null) addMessage(ChatMessage(0, code = code, free = display, seq = seq, atMs = now))
        return seq
    }

    /** Paquetes de mensajes y confirmaciones que hay que seguir repitiendo. */
    fun pendingOutgoing(nowMs: Long): List<RawPacket> =
        outbox.pending(nowMs, _friends.value.map { it.memberId }.toSet()) + ackBox.pending(nowMs, emptySet())

    private fun addMessage(m: ChatMessage) {
        val list = (_messages.value + m).takeLast(60)
        _messages.value = list
        prefs.messages = list
    }

    // ---------- UWB ----------

    fun setUwbTarget(id: Int?) { _uwbTarget.value = id }

    fun uwbPeer(id: Int, maxAgeMs: Long = 20_000): UwbInfo? =
        uwbPeers[id]?.takeIf { System.currentTimeMillis() - it.second < maxAgeMs }?.first

    fun buildUwbPacket(info: UwbInfo): RawPacket? =
        sealer?.let { ownSeal(it, PacketKind.UWB, prefs.nextSeq(), info.encode(), ttl = 0) }

    fun setUwbResult(id: Int, distance: Double?, azimuth: Double?) {
        book.setUwb(id, distance, azimuth, System.currentTimeMillis())
        if (distance != null) fusion.onUwb(id, distance, azimuth, System.currentTimeMillis())
        publishFriends()
    }

    // ---------- Búsqueda fina (campo cercano) ----------

    /** Fusión de todas las señales por amigo (filtro de partículas). */
    val fusion = NearFusion().also { f ->
        f.myId = prefs.memberId
        f.calStore = { id -> com.faro.app.core.PairCalibration.decode(prefs.pairCalibration(id)) }
        f.onCalibrated = { id, c -> prefs.setPairCalibration(id, c.encode()) }
    }
    /** Modo registro (graba todo para reproducirlo y mejorar la app). */
    val recorder by lazy { Recorder(context, this) }

    /** Intensidad Bluetooth suavizada con la que oigo a cada amigo (para compartirla). */
    val rssiSmoothed = java.util.concurrent.ConcurrentHashMap<Int, Double>()

    /** Mensajes de sonido (propuesta/resultado) para el coordinador del servicio. */
    /** Un amigo me pide que encienda la baliza de luz: (amigo, cuándo). */
    val lightRequest = MutableStateFlow<Pair<Int, Long>?>(null)
    val nearEvents = kotlinx.coroutines.flow.MutableSharedFlow<Triple<Int, Int, ByteArray>>(extraBufferCapacity = 16)

    /** Último resultado de "Medir con sonido": (miembro, metros) o null. */
    val soundResult = MutableStateFlow<Pair<Int, Double>?>(null)
    val soundStatus = MutableStateFlow<String?>(null)

    fun buildNearPacket(payload: ByteArray): RawPacket? =
        sealer?.let { ownSeal(it, PacketKind.UWB, prefs.nextSeq(), payload, ttl = 0) }

    // ---------- Estado ----------

    /** El bucle del servicio estuvo parado [gapMs] ms (más de 5 s entre dos vueltas). */
    fun noteTickGap(gapMs: Long) {
        _status.update { it.copy(tickGaps = it.tickGaps + 1, lastGapMs = gapMs) }
        recorder.log("gap", mapOf("ms" to gapMs))
    }

    /** Fallo del chip Bluetooth: [kind] = "adv" o "scan"; [code] = código de error de Android (-1 = excepción). */
    fun noteBleError(kind: String, code: Int) {
        _status.update {
            if (kind == "adv") it.copy(bleAdvErrors = it.bleAdvErrors + 1, bleLastErrorCode = code)
            else it.copy(bleScanErrors = it.bleScanErrors + 1, bleLastErrorCode = code)
        }
        recorder.log("ble_err", mapOf("kind" to kind, "code" to code))
    }

    fun updateFix(f: MyFix) { _myFix.value = f }
    fun updateStatus(block: (LinkStatus) -> LinkStatus) = _status.update(block)

    // ---------- Puntos guardados ----------

    fun addSpot(label: String, emoji: String, lat: Double, lon: Double, deadline: Long = 0) {
        val s = Spot(UUID.randomUUID().toString(), label, emoji, lat, lon, System.currentTimeMillis() / 1000, deadline)
        val list = _spots.value.filterNot { it.label == label && label == "Punto de encuentro" } + s
        prefs.spots = list
        _spots.value = list
    }

    fun removeSpot(id: String) {
        val list = _spots.value.filterNot { it.id == id }
        prefs.spots = list
        _spots.value = list
    }

    // ---------- Paquetes ----------

    /** Crea mi paquete actual (o null si no tengo grupo o posición). */
    fun buildOwnPacket(kind: PacketKind, battery: Int): RawPacket? {
        val s = sealer ?: return null
        val payload = if (kind == PacketKind.NAME) {
            val n = prefs.nickname.ifBlank { return null }
            NamePayload.encode(n)
        } else {
            val f = _myFix.value
            val now = System.currentTimeMillis() / 1000
            if (f == null) PositionPayload(0, 0, now, battery, 0).encode()
            else PositionPayload.of(f.lat, f.lon, f.epochSeconds, battery, f.accuracy).encode()
        }
        return ownSeal(s, kind, prefs.nextSeq(), payload)
    }

    fun ownKindForMode(): PacketKind = if (_mode.value == Mode.SEARCH) PacketKind.SEARCHING else PacketKind.POSITION

    /**
     * Procesa un paquete recibido por cualquier canal. Devuelve true si era de mi grupo.
     * Los paquetes nuevos (de cualquier grupo) se ofrecen a la malla para reenviarlos.
     */
    fun ingest(p: RawPacket, via: Channel, rssi: Int? = null): Boolean = ingestFrom(p, via, rssi) != NOT_GROUP

    /** Como [ingest] pero devuelve el miembro que lo envió (0 = yo, [NOT_GROUP] = otro grupo). */
    fun ingestFrom(p: RawPacket, via: Channel, rssi: Int? = null): Int {
        val now = System.currentTimeMillis()
        val first = mesh.markSeen(p, now)
        val s = sealer
        val opened = s?.open(p)
        // Eco de un paquete que sellé yo (aunque fuera con un número que ya he cambiado)
        if (opened != null && collisions.isOwn(p)) return 0
        val mine = opened != null && opened.memberId == prefs.memberId
        if (mine) {
            // Abre con mi número pero no lo sellé yo: ¿otro móvil del grupo con el mismo número?
            if (first && collisions.isCollision(p, opened!!, prefs.nickname)) {
                if (recorder.active) recorder.log("id_collision_seen", mapOf("kind" to opened.kind.name, "seq" to opened.seq))
                resolveIdCollision(now)
            }
            return 0
        }
        if (opened != null && recorder.active) recorder.log("pkt", mapOf("m" to opened.memberId, "ch" to via.name, "rssi" to rssi, "kind" to opened.kind.name, "ttl" to p.ttl, "seq" to opened.seq))

        // En BLE, un TTL intacto significa que lo oímos directamente del emisor. Los paquetes
        // de búsqueda fina (TTL 0) nunca se reenvían, así que también son directos.
        val directNear = p.ttl == 0 && p.kindCode == PacketKind.UWB.code
        val channel = if (via == Channel.BLE && p.ttl < Protocol.MAX_TTL && !directNear) Channel.MESH else via

        if (first) {
            _status.update { it.copy(packetsHeard = it.packetsHeard + 1) }
            if (prefs.meshRelay && via != Channel.SMS && mesh.offer(p, now)) {
                _status.update { it.copy(packetsRelayed = it.packetsRelayed + 1) }
            }
        }

        if (opened == null) {
            if (via == Channel.BLE && first) noteStranger(p.dedupKey shr 24, now)
            return NOT_GROUP
        }
        val tracker = trackers.getOrPut(opened.memberId) { RssiTracker() }
        if (channel == Channel.BLE && rssi != null) {
            rssiSamples.tryEmit(opened.memberId to rssi)
            fusion.onRssi(opened.memberId, rssi, now)
            rssiSmoothed[opened.memberId] = rssiSmoothed[opened.memberId]?.let { 0.8 * it + 0.2 * rssi } ?: rssi.toDouble()
        }
        // Mi amigo pulsó "¡Lo encontré!" y le oigo directo: estamos juntos, calibro la pareja
        if (first && channel == Channel.BLE && opened.kind == PacketKind.FOUND) fusion.foundTogether(opened.memberId, now)
        val before = book.get(opened.memberId)
        val updated = if (first) {
            book.apply(opened, channel, now, rssi, tracker)
        } else if (channel == Channel.BLE && rssi != null) {
            // Repetición del mismo anuncio: solo sirve para afinar la distancia.
            book.apply(opened, channel, now, rssi, tracker)
        } else null

        if (first) handleSpecial(opened, now)

        if (updated != null) {
            lastHeardMs = now
            if (updated.searchingMe && before?.searchingMe != true) {
                _alerts.value = updated
                if (_mode.value != Mode.SEARCH) setMode(Mode.SEARCH)
            }
            if (opened.kind == PacketKind.NAME) prefs.friendNames = prefs.friendNames + (updated.memberId to updated.name)
            publishFriends()
        }
        return opened.memberId
    }

    private fun handleSpecial(o: com.faro.app.core.OpenedPacket, now: Long) {
        when (o.kind) {
            PacketKind.TEXT -> {
                val (code, free) = TextPayload.decode(o.payload)
                if (com.faro.app.core.SystemMsg.isSystem(code)) {
                    val display = fest.onSystem(o.memberId, code, TextPayload.raw(o.payload), now, o.seq)
                    if (code == com.faro.app.core.SystemMsg.SOS && _mode.value != Mode.SEARCH) setMode(Mode.SEARCH)
                    if (display != null && _messages.value.none { it.fromMember == o.memberId && it.seq == o.seq }) {
                        val m = ChatMessage(o.memberId, code = code, free = display, seq = o.seq, atMs = now)
                        addMessage(m)
                        if (code != com.faro.app.core.SystemMsg.SOS) _incomingMessage.value = m
                    }
                } else if (_messages.value.none { it.fromMember == o.memberId && it.seq == o.seq }) {
                    val m = ChatMessage(o.memberId, code = code, free = free, seq = o.seq, atMs = now)
                    addMessage(m)
                    _incomingMessage.value = m
                }
                // Confirmo siempre (aunque sea repetido): puede que mi ACK anterior se perdiera.
                sealer?.let { s ->
                    val seq = prefs.nextSeq()
                    ackBox.add(ownSeal(s, PacketKind.ACK, seq, AckPayload.encode(o.memberId, o.seq)), seq, now)
                }
            }
            PacketKind.ACK -> {
                val (to, seq) = AckPayload.decode(o.payload)
                if (to == prefs.memberId && outbox.ack(seq, o.memberId)) {
                    val list = _messages.value.map { if (it.mine && it.seq == seq) it.copy(ackedBy = it.ackedBy + o.memberId) else it }
                    _messages.value = list
                    prefs.messages = list
                }
            }
            PacketKind.UWB -> if (com.faro.app.core.Near.isNear(o.payload)) {
                val type = com.faro.app.core.Near.type(o.payload)
                val data = com.faro.app.core.Near.data(o.payload)
                if (type == com.faro.app.core.Near.LIGHT_REQ) {
                    if (com.faro.app.core.Near.readLightReq(data) == prefs.memberId) lightRequest.value = o.memberId to now
                } else if (type in NEAR_EVENT_TYPES) nearEvents.tryEmit(Triple(o.memberId, type, data))
                else fusion.onNear(o.memberId, type, data, _myFix.value, book.get(o.memberId), now)
            } else uwbPeers[o.memberId] = UwbInfo.decode(o.payload) to now
            else -> Unit
        }
    }

    private fun noteStranger(id: Long, now: Long) {
        strangers[id] = now
        strangers.entries.removeAll { now - it.value > 120_000 }
        _status.update { it.copy(strangersNearby = strangers.size) }
    }

    fun markFound(id: Int) {
        book.clearSearching(id)
        publishFriends()
    }

    private fun publishFriends() {
        _friends.value = book.snapshot().filter { it.memberId != prefs.memberId }.sortedBy { it.name }
    }

    companion object {
        const val NOT_GROUP = -1
        private val NEAR_EVENT_TYPES = setOf(
            com.faro.app.core.Near.SOUND_REQ, com.faro.app.core.Near.SOUND_REP,
            com.faro.app.core.Near.OOB, com.faro.app.core.Near.CAPS,
        )
        @Volatile private var instance: FaroRepository? = null
        fun get(context: Context): FaroRepository =
            instance ?: synchronized(this) { instance ?: FaroRepository(context).also { instance = it } }

        @androidx.annotation.VisibleForTesting
        fun resetForTests() { instance = null }
    }
}
