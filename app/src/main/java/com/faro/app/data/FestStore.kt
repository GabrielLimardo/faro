package com.faro.app.data

import android.content.Context
import androidx.core.content.edit
import com.faro.app.core.Expense
import com.faro.app.core.Lineup
import com.faro.app.core.LineupParser
import com.faro.app.core.Poll
import com.faro.app.core.PoiType
import com.faro.app.core.Places
import com.faro.app.core.Spot
import com.faro.app.core.SystemMsg
import com.faro.app.core.Track
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class CheckItem(val id: String, val text: String, val owner: Int? = null, val done: Boolean = false)
data class WalletEntry(val id: String, val cents: Long, val desc: String, val atMs: Long)
data class Memory(val id: String, val path: String, val lat: Double?, val lon: Double?, val atMs: Long, val note: String = "")
data class SosState(val lat: Double?, val lon: Double?, val atMs: Long)
data class MedicalCard(
    val name: String = "", val allergies: String = "", val meds: String = "", val blood: String = "",
    val iceName: String = "", val icePhone: String = "", val notes: String = "", val onLockScreen: Boolean = false,
) {
    val isEmpty get() = listOf(name, allergies, meds, blood, iceName, icePhone, notes).all { it.isBlank() }
}

/**
 * Todo lo "de festival": cartel, horarios, gastos, lista, votaciones, SOS, fotos y recorrido.
 * Lo que es del grupo viaja como mensajes de sistema por los mismos canales que la posición
 * (con confirmación de entrega), así funciona sin cobertura.
 */
/**
 * [send] envía un mensaje de sistema y devuelve su número de secuencia (−1 si no se pudo):
 * sirve para referirse a un gasto desde otros mensajes (participantes, borrado).
 */
class FestStore(private val context: Context, private val send: (Int, ByteArray, String?) -> Int, private val myId: () -> Int) {
    private val sp = context.getSharedPreferences("fest", Context.MODE_PRIVATE)
    private val lineupFile = File(context.filesDir, "lineup.json")
    private val trackFile = File(context.filesDir, "track.csv")

    private val _lineup = MutableStateFlow(loadLineup())
    val lineup: StateFlow<Lineup?> = _lineup.asStateFlow()

    private val _favs = MutableStateFlow(readIntSet("favs"))
    val favs: StateFlow<Set<Int>> = _favs.asStateFlow()

    /** actId → miembros del grupo que lo han marcado. */
    private val _groupFavs = MutableStateFlow(readGroupFavs())
    val groupFavs: StateFlow<Map<Int, Set<Int>>> = _groupFavs.asStateFlow()

    private val _going = MutableStateFlow<Map<Int, Pair<Int, Long>>>(emptyMap())
    val going: StateFlow<Map<Int, Pair<Int, Long>>> = _going.asStateFlow()

    private val _expenses = MutableStateFlow(readExpenses())
    val expenses: StateFlow<List<Expense>> = _expenses.asStateFlow()

    private val _checklist = MutableStateFlow(readChecklist())
    val checklist: StateFlow<List<CheckItem>> = _checklist.asStateFlow()

    private val _wallet = MutableStateFlow(readWallet())
    val wallet: StateFlow<List<WalletEntry>> = _wallet.asStateFlow()

    private val _polls = MutableStateFlow(readPolls())
    val polls: StateFlow<List<Poll>> = _polls.asStateFlow()

    private val _sos = MutableStateFlow<Map<Int, SosState>>(emptyMap())
    val sos: StateFlow<Map<Int, SosState>> = _sos.asStateFlow()
    val sosAlerts = MutableSharedFlow<Int>(extraBufferCapacity = 8)

    private val _mySos = MutableStateFlow(false)
    val mySos: StateFlow<Boolean> = _mySos.asStateFlow()

    private val _arrived = MutableStateFlow<Map<Int, Long>>(emptyMap())
    val arrived: StateFlow<Map<Int, Long>> = _arrived.asStateFlow()

    private val _medical = MutableStateFlow(readMedical())
    val medical: StateFlow<MedicalCard> = _medical.asStateFlow()

    private val _memories = MutableStateFlow(readMemories())
    val memories: StateFlow<List<Memory>> = _memories.asStateFlow()

    private val _walked = MutableStateFlow(sp.getFloat("walked", 0f).toDouble())
    val walked: StateFlow<Double> = _walked.asStateFlow()

    /** Miembros conocidos (para repartir gastos a partes iguales). */
    var members: Set<Int>
        get() = readIntSet("members")
        set(v) = writeIntSet("members", v)

    /** Contactos de emergencia (nombre, teléfono): reciben SMS con tu ubicación si activas el SOS. */
    var emergencyContacts: List<Pair<String, String>>
        get() = readArr("ice") { o -> o.getString("n") to o.getString("p") }
        set(v) = sp.edit { putString("ice", JSONArray().apply { v.forEach { (n, p) -> put(JSONObject().apply { put("n", n); put("p", p) }) } }.toString()) }

    var hydrationReminders: Boolean
        get() = sp.getBoolean("hydrate", true)
        set(v) = sp.edit { putBoolean("hydrate", v) }

    var reminderMinutes: Int
        get() = sp.getInt("rem_min", 15)
        set(v) = sp.edit { putInt("rem_min", v) }

    var lastHydrateMs: Long
        get() = sp.getLong("last_hydrate", 0)
        set(v) = sp.edit { putLong("last_hydrate", v) }

    // ----------------------------------------------------------------- cartel

    fun setLineup(l: Lineup?) {
        if (l == null) lineupFile.delete() else lineupFile.writeText(LineupParser.toJson(l))
        _lineup.value = l
        Reminders.schedule(context, this)
    }

    private fun loadLineup(): Lineup? = runCatching { if (lineupFile.exists()) LineupParser.fromJson(lineupFile.readText()) else null }.getOrNull()

    fun exportLineupFile(): File? {
        val l = _lineup.value ?: return null
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val name = l.festival.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').ifEmpty { "cartel" }
        return File(dir, "faro_cartel_$name.json").apply { writeText(LineupParser.toJson(l)) }
    }

    fun toggleFav(actId: Int) {
        val add = actId !in _favs.value
        _favs.value = if (add) _favs.value + actId else _favs.value - actId
        writeIntSet("favs", _favs.value)
        updateGroupFav(myId(), actId, add)
        send(if (add) SystemMsg.FAV_ADD else SystemMsg.FAV_DEL, SystemMsg.act(actId), null)
        Reminders.schedule(context, this)
    }

    fun announceGoing(actId: Int) {
        val act = _lineup.value?.byId(actId) ?: return
        _going.value = _going.value + (myId() to (actId to System.currentTimeMillis()))
        send(SystemMsg.GOING, SystemMsg.act(actId), "🎶 Voy a ver ${act.artist} (${act.stage})")
    }

    private fun updateGroupFav(member: Int, actId: Int, add: Boolean) {
        val cur = _groupFavs.value[actId].orEmpty()
        val next = if (add) cur + member else cur - member
        _groupFavs.value = (_groupFavs.value - actId).let { if (next.isEmpty()) it else it + (actId to next) }
        writeGroupFavs(_groupFavs.value)
    }

    // ----------------------------------------------------------------- lugares

    fun targets(spots: List<Spot>): List<Places.Target> =
        spots.map { s -> Places.Target(s.id, s.label, s.emoji, s.lat, s.lon, PoiType.entries.firstOrNull { it.emoji == s.emoji } ?: PoiType.OTHER) } +
            _lineup.value?.pois.orEmpty().map { p -> Places.Target(p.id, p.name.ifBlank { p.type.label }, p.type.emoji, p.lat, p.lon, p.type) }

    // ----------------------------------------------------------------- gastos, lista, pulsera

    /**
     * Añade un gasto pagado por mí. [participants] usa 0 para "yo" (por defecto: todo el grupo).
     * Se envían el importe y la lista explícita de participantes, así todos los móviles
     * calculan lo mismo aunque no conozcan a los mismos miembros.
     */
    fun addExpense(cents: Long, desc: String, participants: Set<Int>? = null) {
        val parts = (participants ?: (members.map { it } + 0).toSet()).ifEmpty { setOf(0) }
        val ids = parts.map { if (it == 0) myId() else it }
        val seq = send(SystemMsg.EXPENSE, SystemMsg.expense(cents, ids.size, desc), "💶 Pagué ${com.faro.app.core.Expenses.format(cents)} · $desc (entre ${parts.size})")
        ids.chunked(11).forEach { send(SystemMsg.EXPENSE_PARTS, SystemMsg.expenseParts(seq, it), null) }
        val e = Expense("0:$seq:${System.currentTimeMillis()}", 0, cents, desc.take(9), parts, System.currentTimeMillis())
        saveExpenses(_expenses.value + e)
    }

    /** "Ya le he pagado": una transferencia es un gasto mío cuyo único participante es él. */
    fun markPaid(to: Int, cents: Long, toName: String) = addExpense(cents, "Pago ${toName.take(4)}", setOf(to))

    fun removeExpense(id: String) {
        val e = _expenses.value.firstOrNull { it.id == id } ?: return
        if (e.payer == 0) id.split(":").getOrNull(1)?.toIntOrNull()?.let { send(SystemMsg.EXPENSE_DEL, SystemMsg.expenseDel(it), null) }
        saveExpenses(_expenses.value.filterNot { it.id == id })
    }

    private val pendingParts = HashMap<String, MutableSet<Int>>()

    private fun saveExpenses(l: List<Expense>) {
        _expenses.value = l
        sp.edit {
            putString("expenses", JSONArray().apply {
                l.forEach { e -> put(JSONObject().apply { put("id", e.id); put("payer", e.payer); put("cents", e.cents); put("desc", e.desc); put("parts", JSONArray(e.participants.toList())); put("at", e.atMs) }) }
            }.toString())
        }
    }

    private fun readExpenses(): List<Expense> = readArr("expenses") { o ->
        val parts = o.getJSONArray("parts")
        Expense(o.getString("id"), o.getInt("payer"), o.getLong("cents"), o.getString("desc"), (0 until parts.length()).map { parts.getInt(it) }.toSet(), o.getLong("at"))
    }

    fun setChecklist(l: List<CheckItem>) {
        _checklist.value = l
        sp.edit {
            putString("check", JSONArray().apply {
                l.forEach { c -> put(JSONObject().apply { put("id", c.id); put("text", c.text); put("owner", c.owner ?: -1); put("done", c.done) }) }
            }.toString())
        }
    }

    private fun readChecklist(): List<CheckItem> = readArr("check") { o ->
        CheckItem(o.getString("id"), o.getString("text"), o.getInt("owner").takeIf { it >= 0 }, o.getBoolean("done"))
    }.ifEmpty { DEFAULT_CHECKLIST.map { CheckItem(UUID.randomUUID().toString(), it) } }

    fun addWallet(cents: Long, desc: String) {
        val l = _wallet.value + WalletEntry(UUID.randomUUID().toString(), cents, desc, System.currentTimeMillis())
        _wallet.value = l
        sp.edit { putString("wallet", JSONArray().apply { l.forEach { w -> put(JSONObject().apply { put("id", w.id); put("c", w.cents); put("d", w.desc); put("t", w.atMs) }) } }.toString()) }
    }

    private fun readWallet(): List<WalletEntry> = readArr("wallet") { o -> WalletEntry(o.getString("id"), o.getLong("c"), o.getString("d"), o.getLong("t")) }

    // ----------------------------------------------------------------- votaciones

    fun createPoll(a: String, b: String, actA: Int? = null, actB: Int? = null) {
        val id = (sp.getInt("poll_seq", 0) + 1) % 250
        sp.edit { putInt("poll_seq", id) }
        val p = Poll(0, id, a, b, actA, actB, System.currentTimeMillis())
        savePolls(_polls.value.filterNot { it.key == p.key } + p)
        if (actA != null && actB != null) send(SystemMsg.POLL_ACTS, SystemMsg.pollActs(id, actA, actB), "📊 ¿$a o $b?")
        else send(SystemMsg.POLL, SystemMsg.poll(id, a, b), "📊 ¿$a o $b?")
    }

    fun vote(p: Poll, choice: Int) {
        savePolls(_polls.value.map { if (it.key == p.key) it.copy(votes = it.votes + (0 to choice)) else it })
        val creator = if (p.creator == 0) myId() else p.creator
        send(SystemMsg.VOTE, SystemMsg.vote(creator, p.pollId, choice), null)
    }

    private fun savePolls(l: List<Poll>) {
        val keep = l.sortedBy { it.atMs }.takeLast(20)
        _polls.value = keep
        sp.edit {
            putString("polls", JSONArray().apply {
                keep.forEach { p ->
                    put(JSONObject().apply {
                        put("c", p.creator); put("id", p.pollId); put("a", p.a); put("b", p.b); put("aa", p.actA ?: 0); put("ab", p.actB ?: 0)
                        put("acts", p.actA != null); put("t", p.atMs)
                        put("v", JSONObject(p.votes.mapKeys { it.key.toString() }))
                    })
                }
            }.toString())
        }
    }

    private fun readPolls(): List<Poll> = readArr("polls") { o ->
        val v = o.getJSONObject("v")
        val acts = o.optBoolean("acts")
        Poll(o.getInt("c"), o.getInt("id"), o.getString("a"), o.getString("b"), if (acts) o.getInt("aa") else null, if (acts) o.getInt("ab") else null,
            o.getLong("t"), v.keys().asSequence().associate { it.toInt() to v.getInt(it) })
    }

    // ----------------------------------------------------------------- seguridad

    fun triggerSos(lat: Double?, lon: Double?) {
        _mySos.value = true
        send(SystemMsg.SOS, if (lat != null && lon != null) SystemMsg.position(lat, lon) else ByteArray(13), "🆘 ¡NECESITO AYUDA!")
    }

    fun cancelSos() {
        _mySos.value = false
        send(SystemMsg.SAFE, ByteArray(13), "✅ Falsa alarma / ya estoy bien")
    }

    fun arrived() = send(SystemMsg.ARRIVED, ByteArray(13), "🏠 He llegado bien")

    fun clearSos(member: Int) { _sos.value = _sos.value - member }

    fun setMedical(m: MedicalCard) {
        _medical.value = m
        sp.edit {
            putString("medical", JSONObject().apply {
                put("n", m.name); put("a", m.allergies); put("m", m.meds); put("b", m.blood); put("in", m.iceName); put("ip", m.icePhone); put("x", m.notes); put("l", m.onLockScreen)
            }.toString())
        }
    }

    private fun readMedical(): MedicalCard = runCatching {
        val o = JSONObject(sp.getString("medical", "{}") ?: "{}")
        MedicalCard(o.optString("n"), o.optString("a"), o.optString("m"), o.optString("b"), o.optString("in"), o.optString("ip"), o.optString("x"), o.optBoolean("l"))
    }.getOrDefault(MedicalCard())

    // ----------------------------------------------------------------- recuerdos y recorrido

    fun addMemory(path: String, lat: Double?, lon: Double?) {
        val l = _memories.value + Memory(UUID.randomUUID().toString(), path, lat, lon, System.currentTimeMillis())
        _memories.value = l
        sp.edit {
            putString("memories", JSONArray().apply {
                l.forEach { m -> put(JSONObject().apply { put("id", m.id); put("p", m.path); put("la", m.lat ?: 999.0); put("lo", m.lon ?: 999.0); put("t", m.atMs) }) }
            }.toString())
        }
    }

    private fun readMemories(): List<Memory> = readArr("memories") { o ->
        Memory(o.getString("id"), o.getString("p"), o.getDouble("la").takeIf { it < 900 }, o.getDouble("lo").takeIf { it < 900 }, o.getLong("t"))
    }

    private var lastTrack: Triple<Double, Double, Long>? = null

    /** Añade un punto al recorrido (solo si te has movido de verdad) y acumula los km andados. */
    fun recordTrack(lat: Double, lon: Double, epochSeconds: Long) {
        val p = Triple(lat, lon, epochSeconds)
        val l = lastTrack
        if (l != null) {
            val add = Track.walkedMeters(listOf(l, p))
            if (add == 0.0 && com.faro.app.core.Geo.distance(l.first, l.second, lat, lon) < 5) return
            if (add > 0) {
                _walked.value += add
                sp.edit { putFloat("walked", _walked.value.toFloat()) }
            } else if (com.faro.app.core.Geo.distance(l.first, l.second, lat, lon) / (epochSeconds - l.third).coerceAtLeast(1) > 4.2) return
        }
        lastTrack = p
        runCatching { trackFile.appendText("%.6f,%.6f,%d\n".format(java.util.Locale.ROOT, lat, lon, epochSeconds)) }
    }

    fun track(): List<Triple<Double, Double, Long>> = runCatching {
        trackFile.readLines().mapNotNull { line -> line.split(",").takeIf { it.size == 3 }?.let { Triple(it[0].toDouble(), it[1].toDouble(), it[2].toLong()) } }
    }.getOrDefault(emptyList())

    /** Borra todo lo de festival (memoria y disco de este almacén). Los archivos los vacía [com.faro.app.core.DataWipe]. */
    fun wipe() {
        _lineup.value = null; _favs.value = emptySet(); _groupFavs.value = emptyMap(); _going.value = emptyMap()
        _expenses.value = emptyList(); _checklist.value = emptyList(); _wallet.value = emptyList(); _polls.value = emptyList()
        _sos.value = emptyMap(); _mySos.value = false; _arrived.value = emptyMap()
        _medical.value = MedicalCard(); _memories.value = emptyList(); _walked.value = 0.0
        lastTrack = null
        sp.edit(commit = true) { clear() }
        lineupFile.delete(); trackFile.delete()
    }

    fun resetStats() {
        trackFile.delete(); _walked.value = 0.0; sp.edit { putFloat("walked", 0f) }; lastTrack = null
    }

    // ----------------------------------------------------------------- entrada desde la red

    /** Procesa un mensaje de sistema de otro miembro. Devuelve el texto a mostrar en el chat (o null). */
    fun onSystem(member: Int, code: Int, raw: ByteArray, nowMs: Long, seq: Int = 0): String? {
        members = members + member
        val l = _lineup.value
        return when (code) {
            SystemMsg.FAV_ADD, SystemMsg.FAV_DEL -> { updateGroupFav(member, SystemMsg.readInt(raw, 0), code == SystemMsg.FAV_ADD); null }
            SystemMsg.GOING -> {
                val id = SystemMsg.readInt(raw, 0)
                _going.value = _going.value + (member to (id to nowMs))
                l?.byId(id)?.let { "🎶 Va a ver ${it.artist} (${it.stage}, ${it.start.toLocalTime()})" } ?: "🎶 Va a un concierto (no está en tu cartel)"
            }
            SystemMsg.EXPENSE -> {
                val ex = SystemMsg.readExpense(raw)
                val key = "$member:$seq"
                val parts = pendingParts.remove(key).orEmpty().map { if (it == myId()) 0 else it }.toSet()
                if (_expenses.value.none { it.id.startsWith("$key:") }) {
                    saveExpenses(_expenses.value + Expense("$key:${ex.parts}", member, ex.cents, ex.desc, parts, nowMs))
                }
                "💶 Pagó ${com.faro.app.core.Expenses.format(ex.cents)} · ${ex.desc} (entre ${ex.parts})"
            }
            SystemMsg.EXPENSE_PARTS -> {
                val (ref, ids) = SystemMsg.readExpenseParts(raw)
                val key = "$member:$ref"
                val local = ids.map { if (it == myId()) 0 else it }
                val existing = _expenses.value.firstOrNull { it.id.startsWith("$key:") }
                if (existing != null) saveExpenses(_expenses.value.map { if (it === existing) it.copy(participants = it.participants + local) else it })
                else pendingParts.getOrPut(key) { HashSet() }.addAll(ids)
                null
            }
            SystemMsg.EXPENSE_DEL -> {
                val key = "$member:${SystemMsg.readRef(raw)}:"
                saveExpenses(_expenses.value.filterNot { it.id.startsWith(key) })
                "🗑 Borró un gasto"
            }
            SystemMsg.POLL -> {
                val (id, a, b) = SystemMsg.readPoll(raw)
                savePolls(_polls.value.filterNot { it.creator == member && it.pollId == id } + Poll(member, id, a, b, atMs = nowMs))
                "📊 ¿$a o $b? (vota en Mensajes)"
            }
            SystemMsg.POLL_ACTS -> {
                val (id, aa, ab) = SystemMsg.readPollActs(raw)
                val a = l?.byId(aa)?.artist ?: "Opción A"; val b = l?.byId(ab)?.artist ?: "Opción B"
                savePolls(_polls.value.filterNot { it.creator == member && it.pollId == id } + Poll(member, id, a, b, aa, ab, nowMs))
                "📊 ¿$a o $b?"
            }
            SystemMsg.VOTE -> {
                val (creator, id, choice) = SystemMsg.readVote(raw)
                val c = if (creator == myId()) 0 else creator
                savePolls(_polls.value.map { if (it.creator == c && it.pollId == id) it.copy(votes = it.votes + (member to choice)) else it })
                null
            }
            SystemMsg.SOS -> {
                val pos = SystemMsg.readPosition(raw)
                _sos.value = _sos.value + (member to SosState(pos?.first, pos?.second, nowMs))
                sosAlerts.tryEmit(member)
                "🆘 ¡NECESITA AYUDA!"
            }
            SystemMsg.SAFE -> { _sos.value = _sos.value - member; "✅ Está bien (SOS cancelado)" }
            SystemMsg.ARRIVED -> { _arrived.value = _arrived.value + (member to nowMs); "🏠 Ha llegado bien" }
            else -> null
        }
    }

    // ----------------------------------------------------------------- utilidades de almacenamiento

    private fun readIntSet(key: String): Set<Int> = runCatching {
        val a = JSONArray(sp.getString(key, "[]")); (0 until a.length()).map { a.getInt(it) }.toSet()
    }.getOrDefault(emptySet())

    private fun writeIntSet(key: String, v: Set<Int>) = sp.edit { putString(key, JSONArray(v.toList()).toString()) }

    private fun readGroupFavs(): Map<Int, Set<Int>> = runCatching {
        val o = JSONObject(sp.getString("gfavs", "{}") ?: "{}")
        o.keys().asSequence().associate { k -> val a = o.getJSONArray(k); k.toInt() to (0 until a.length()).map { a.getInt(it) }.toSet() }
    }.getOrDefault(emptyMap())

    private fun writeGroupFavs(m: Map<Int, Set<Int>>) =
        sp.edit { putString("gfavs", JSONObject().apply { m.forEach { (k, v) -> put(k.toString(), JSONArray(v.toList())) } }.toString()) }

    private fun <T> readArr(key: String, f: (JSONObject) -> T): List<T> = runCatching {
        val a = JSONArray(sp.getString(key, "[]") ?: "[]"); (0 until a.length()).map { f(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    companion object {
        val DEFAULT_CHECKLIST = listOf(
            "Entradas / pulsera", "DNI", "Powerbank y cable", "Crema solar", "Tapones para los oídos", "Chubasquero",
            "Gorra / gafas de sol", "Botella de agua vacía", "Efectivo de emergencia", "Medicación", "Coche: plazas y hora de salida",
        )
    }
}
