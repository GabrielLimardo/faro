package com.faro.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.CRC32

// ======================================================================= cartel

/**
 * Un concierto. [day] es el "día de festival" (la noche del viernes incluye las 02:00 del sábado),
 * mientras que [start] y [end] son fechas-hora reales.
 */
data class Act(
    val artist: String,
    val stage: String,
    val day: LocalDate,
    val start: LocalDateTime,
    val end: LocalDateTime,
) {
    /** Identificador estable de 4 bytes: todo el grupo usa el mismo cartel, así que coincide. */
    val id: Int get() = actId(day, stage, artist)

    fun isOnAt(t: LocalDateTime) = !t.isBefore(start) && t.isBefore(end)
    fun overlaps(o: Act) = start.isBefore(o.end) && o.start.isBefore(end)

    companion object {
        fun actId(day: LocalDate, stage: String, artist: String): Int {
            val c = CRC32()
            c.update("$day|${norm(stage)}|${norm(artist)}".toByteArray())
            return c.value.toInt()
        }

        fun norm(s: String): String = Normalizer.normalize(s.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("\\s+"), " ")
    }
}

enum class PoiType(val emoji: String, val label: String) {
    STAGE("🎤", "Escenario"),
    WC("🚻", "Baños"),
    WATER("💧", "Agua"),
    MEDICAL("⛑️", "Puesto médico"),
    BAR("🍺", "Barra"),
    FOOD("🍔", "Comida"),
    ATM("🏧", "Cajero / recarga"),
    LOCKER("🔒", "Consigna"),
    CHARGE("🔌", "Carga de móviles"),
    EXIT("🚪", "Salida"),
    INFO("ℹ️", "Información"),
    CAMPING("⛺", "Camping"),
    PARKING("🚗", "Parking"),
    OTHER("📍", "Otro");

    companion object {
        private val aliases = mapOf(
            "escenario" to STAGE, "stage" to STAGE, "baño" to WC, "baños" to WC, "wc" to WC, "aseos" to WC, "toilet" to WC,
            "agua" to WATER, "water" to WATER, "fuente" to WATER, "medico" to MEDICAL, "médico" to MEDICAL, "medical" to MEDICAL,
            "enfermeria" to MEDICAL, "barra" to BAR, "bar" to BAR, "comida" to FOOD, "food" to FOOD, "cajero" to ATM,
            "atm" to ATM, "recarga" to ATM, "consigna" to LOCKER, "taquilla" to LOCKER, "carga" to CHARGE, "charging" to CHARGE,
            "salida" to EXIT, "exit" to EXIT, "info" to INFO, "informacion" to INFO, "camping" to CAMPING, "parking" to PARKING,
        ).mapKeys { Act.norm(it.key) }

        fun parse(s: String): PoiType = entries.firstOrNull { it.name.equals(s.trim(), true) } ?: aliases[Act.norm(s)] ?: OTHER
    }
}

data class Poi(val id: String, val type: PoiType, val name: String, val lat: Double, val lon: Double)

data class Lineup(val festival: String, val acts: List<Act>, val pois: List<Poi> = emptyList()) {
    val days: List<LocalDate> get() = acts.map { it.day }.distinct().sorted()
    val stages: List<String> get() = acts.map { it.stage }.distinct()
    fun byId(id: Int) = acts.firstOrNull { it.id == id }

    /** Lo que suena ahora y lo siguiente en cada escenario. */
    fun nowAndNext(t: LocalDateTime): List<Triple<String, Act?, Act?>> = stages.map { st ->
        val list = acts.filter { it.stage == st }.sortedBy { it.start }
        Triple(st, list.firstOrNull { it.isOnAt(t) }, list.firstOrNull { it.start.isAfter(t) })
    }

    /** Pares de conciertos marcados que se solapan. */
    fun clashes(favs: Set<Int>): List<Pair<Act, Act>> {
        val mine = acts.filter { it.id in favs }.sortedBy { it.start }
        val out = ArrayList<Pair<Act, Act>>()
        for (i in mine.indices) for (j in i + 1 until mine.size) {
            if (mine[j].start >= mine[i].end) break
            if (mine[i].overlaps(mine[j])) out.add(mine[i] to mine[j])
        }
        return out
    }
}

/**
 * Importación del cartel. Formatos admitidos:
 *  - JSON de Faro (el que se comparte por WhatsApp entre el grupo).
 *  - CSV: día;inicio;fin;escenario;artista (coma o punto y coma).
 *  - Texto libre (pegado o leído de una foto del cartel):
 *        VIERNES 10/07/2026            ← cabecera de día (fecha numérica o "10 julio [2026]")
 *        22:00-23:30 Arctic Monkeys @ Escenario Norte
 *        Escenario Sur                  ← una línea suelta sin hora cambia el escenario actual
 *        01:15 Bicep                    ← sin hora de fin: dura hasta el siguiente (o 1 h)
 */
object LineupParser {
    private val BOM = 0xFEFF.toChar().toString()
    private val timeFmt = DateTimeFormatter.ofPattern("H:mm")

    /** Las horas antes de las 07:00 pertenecen a la noche del día anterior. */
    private const val NIGHT_CUTOFF = 7

    fun at(day: LocalDate, time: LocalTime): LocalDateTime =
        if (time.hour < NIGHT_CUTOFF) day.plusDays(1).atTime(time) else day.atTime(time)

    fun make(artist: String, stage: String, day: LocalDate, start: LocalTime, end: LocalTime?): Act {
        val s = at(day, start)
        var e = end?.let { at(day, it) } ?: s.plusHours(1)
        if (!e.isAfter(s)) e = e.plusDays(1)
        return Act(artist.trim(), stage.trim().ifEmpty { "Principal" }, day, s, e)
    }

    fun parse(text: String, defaultYear: Int = LocalDate.now().year): Lineup? {
        val t = text.trim().removePrefix(BOM)
        if (t.startsWith("{")) return runCatching { fromJson(t) }.getOrNull()
        val csv = fromCsv(t)
        if (csv != null && csv.acts.isNotEmpty()) return csv
        return fromText(t, defaultYear).takeIf { it.acts.isNotEmpty() }
    }

    fun toJson(l: Lineup): String = JSONObject().apply {
        put("faro", 1)
        put("festival", l.festival)
        put("acts", JSONArray().apply {
            l.acts.forEach { a ->
                put(JSONObject().apply {
                    put("artist", a.artist); put("stage", a.stage); put("day", a.day.toString())
                    put("start", a.start.toLocalTime().toString()); put("end", a.end.toLocalTime().toString())
                })
            }
        })
        put("pois", JSONArray().apply {
            l.pois.forEach { p -> put(JSONObject().apply { put("type", p.type.name); put("name", p.name); put("lat", p.lat); put("lon", p.lon) }) }
        })
    }.toString()

    fun fromJson(s: String): Lineup {
        val o = JSONObject(s)
        val acts = o.optJSONArray("acts") ?: JSONArray()
        val list = (0 until acts.length()).map { i ->
            val a = acts.getJSONObject(i)
            make(
                a.getString("artist"), a.optString("stage", "Principal"), LocalDate.parse(a.getString("day")),
                LocalTime.parse(a.getString("start"), timeFmt), a.optString("end").takeIf { it.isNotBlank() }?.let { LocalTime.parse(it, timeFmt) },
            )
        }
        val pois = o.optJSONArray("pois") ?: JSONArray()
        val pl = (0 until pois.length()).map { i ->
            val p = pois.getJSONObject(i)
            Poi("poi-$i", PoiType.parse(p.optString("type", "OTHER")), p.optString("name", ""), p.getDouble("lat"), p.getDouble("lon"))
        }
        return Lineup(o.optString("festival", "Mi festival"), list.sortedBy { it.start }, pl)
    }

    fun fromCsv(s: String): Lineup? {
        val lines = s.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val sep = if (lines.first().count { it == ';' } >= 3) ';' else ','
        if (lines.first().count { it == sep } < 3) return null
        val acts = lines.mapNotNull { line ->
            val c = line.split(sep).map { it.trim().trim('"') }
            if (c.size < 5) return@mapNotNull null
            val day = parseDate(c[0], LocalDate.now().year) ?: return@mapNotNull null
            val st = parseTime(c[1]) ?: return@mapNotNull null
            make(c[4], c[3], day, st, parseTime(c[2]))
        }
        return Lineup("Mi festival", acts.sortedBy { it.start })
    }

    private val timeRange = Regex("""^(\d{1,2})[:.h](\d{2})\s*(?:[-–—a]\s*(\d{1,2})[:.h](\d{2}))?\s+(.+)$""")
    private val stageSep = Regex("""\s+(?:@|\||—|–|-|·|en)\s+""")

    fun fromText(s: String, defaultYear: Int): Lineup {
        var day: LocalDate? = null
        var stage = "Principal"
        val pending = ArrayList<Triple<String, String, Pair<LocalTime, LocalTime?>>>()
        val acts = ArrayList<Act>()
        var festival = "Mi festival"
        fun flush() {
            val d = day ?: return
            // Sin hora de fin: hasta el siguiente concierto del mismo escenario
            pending.forEachIndexed { i, (artist, st, times) ->
                val next = pending.drop(i + 1).firstOrNull { it.second == st }?.third?.first
                acts.add(make(artist, st, d, times.first, times.second ?: next?.takeIf { it != times.first }))
            }
            pending.clear()
        }
        s.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { idx, line ->
            val d = parseDate(line, defaultYear)
            val m = timeRange.find(line)
            when {
                m == null && d != null -> { flush(); day = d }
                m != null -> {
                    val start = LocalTime.of(m.groupValues[1].toInt() % 24, m.groupValues[2].toInt())
                    val end = if (m.groupValues[3].isNotEmpty()) LocalTime.of(m.groupValues[3].toInt() % 24, m.groupValues[4].toInt()) else null
                    val rest = m.groupValues[5].trim()
                    val parts = rest.split(stageSep, limit = 2)
                    val artist = parts[0].trim()
                    val st = parts.getOrNull(1)?.trim() ?: stage
                    if (artist.isNotEmpty()) pending.add(Triple(artist, st, start to end))
                }
                idx == 0 && d == null -> festival = line
                line.length <= 40 -> stage = line.trimEnd(':')
            }
        }
        flush()
        return Lineup(festival, acts.sortedBy { it.start })
    }

    private val months = listOf("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "sep", "oct", "nov", "dic")
    private val numericDate = Regex("""\b(\d{1,2})[/.-](\d{1,2})(?:[/.-](\d{2,4}))?\b""")
    private val isoDate = Regex("""\b(\d{4})-(\d{2})-(\d{2})\b""")
    private val wordDate = Regex("""\b(\d{1,2})\s+(?:de\s+)?([a-záéíóú]{3,})\.?(?:\s+(?:de\s+)?(\d{4}))?""", RegexOption.IGNORE_CASE)

    fun parseDate(s: String, defaultYear: Int): LocalDate? {
        isoDate.find(s)?.let { return runCatching { LocalDate.of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }.getOrNull() }
        if (Regex("""\d{1,2}[:h]\d{2}""").containsMatchIn(s) && !numericDate.containsMatchIn(s.replace(Regex("""\d{1,2}[:h]\d{2}"""), ""))) return null
        numericDate.find(s)?.let {
            val y = it.groupValues[3].takeIf { v -> v.isNotEmpty() }?.toInt()?.let { v -> if (v < 100) 2000 + v else v } ?: defaultYear
            return runCatching { LocalDate.of(y, it.groupValues[2].toInt(), it.groupValues[1].toInt()) }.getOrNull()
        }
        wordDate.find(s)?.let {
            val mi = months.indexOfFirst { m -> Act.norm(it.groupValues[2]).startsWith(m) }
            if (mi < 0) return null
            val y = it.groupValues[3].takeIf { v -> v.isNotEmpty() }?.toInt() ?: defaultYear
            return runCatching { LocalDate.of(y, mi + 1, it.groupValues[1].toInt()) }.getOrNull()
        }
        return null
    }

    fun parseTime(s: String): LocalTime? = Regex("""(\d{1,2})[:.h](\d{2})""").find(s)?.let {
        runCatching { LocalTime.of(it.groupValues[1].toInt() % 24, it.groupValues[2].toInt()) }.getOrNull()
    }

    /** Cartel de ejemplo para probar la app sin tener el real. */
    fun sample(start: LocalDate): Lineup {
        val st = listOf("Principal", "Norte", "Carpa")
        val artists = listOf(
            // Nombres inventados (no usamos artistas reales en el ejemplo)
            listOf("Las Polillas", "Marea Neón", "The Paper Kites Club", "Dj Brisa"),
            listOf("Luna Verbena", "Orquesta Satélite", "Static Hearts", "Kora"),
            listOf("Niña Tormenta", "Los Faros Rotos", "Velvet Comet", "Sub Sonora"),
        )
        val times = listOf("19:00" to "20:15", "20:45" to "22:15", "22:45" to "00:30", "01:00" to "03:00")
        val acts = ArrayList<Act>()
        for (d in 0 until 3) for ((si, stage) in st.withIndex()) for ((ti, tm) in times.withIndex()) {
            val shift = si * 15L
            val a = artists[(d + si) % 3][ti] + if (d > 0) " ${d + 1}" else ""
            acts.add(make(a, stage, start.plusDays(d.toLong()), LocalTime.parse(tm.first).plusMinutes(shift), LocalTime.parse(tm.second).plusMinutes(shift)))
        }
        return Lineup("Festival de ejemplo", acts.sortedBy { it.start })
    }
}

/** Cuánto falta, en texto corto: "en 25 min", "en 2 h 10". */
fun untilText(from: LocalDateTime, to: LocalDateTime): String {
    val m = Duration.between(from, to).toMinutes()
    return when {
        m < 1 -> "ya"
        m < 60 -> "en $m min"
        else -> "en ${m / 60} h ${"%02d".format(m % 60)}"
    }
}

// ======================================================================= lugares

object Places {
    data class Target(val id: String, val label: String, val emoji: String, val lat: Double, val lon: Double, val type: PoiType)

    fun nearest(targets: List<Target>, type: PoiType, lat: Double, lon: Double): Pair<Target, Double>? =
        targets.filter { it.type == type }.map { it to Geo.distance(lat, lon, it.lat, it.lon) }.minByOrNull { it.second }
}

// ======================================================================= gastos

data class Expense(val id: String, val payer: Int, val cents: Long, val desc: String, val participants: Set<Int>, val atMs: Long)

object Expenses {
    /** Saldo de cada uno: positivo = le deben; negativo = debe. */
    fun balances(list: List<Expense>): Map<Int, Long> {
        val b = HashMap<Int, Long>()
        list.forEach { e ->
            val parts = e.participants.ifEmpty { setOf(e.payer) }.sorted()
            val share = e.cents / parts.size
            var rest = e.cents - share * parts.size // céntimos sobrantes: al primero
            b[e.payer] = (b[e.payer] ?: 0) + e.cents
            parts.forEach { p ->
                val extra = if (rest > 0) { rest--; 1 } else 0
                b[p] = (b[p] ?: 0) - share - extra
            }
        }
        return b
    }

    data class Transfer(val from: Int, val to: Int, val cents: Long)

    /** Mínimas transferencias para quedar en paz (voraz: deudor mayor → acreedor mayor). */
    fun settle(balances: Map<Int, Long>): List<Transfer> {
        val debt = balances.filter { it.value < 0 }.map { it.key to -it.value }.sortedByDescending { it.second }.toMutableList()
        val cred = balances.filter { it.value > 0 }.map { it.key to it.value }.sortedByDescending { it.second }.toMutableList()
        val out = ArrayList<Transfer>()
        while (debt.isNotEmpty() && cred.isNotEmpty()) {
            val (d, dv) = debt[0]; val (c, cv) = cred[0]
            val x = minOf(dv, cv)
            out.add(Transfer(d, c, x))
            if (dv == x) debt.removeAt(0) else debt[0] = d to dv - x
            if (cv == x) cred.removeAt(0) else cred[0] = c to cv - x
        }
        return out
    }

    fun format(cents: Long) = "%d,%02d €".format(cents / 100, kotlin.math.abs(cents % 100))

    fun parseAmount(s: String): Long? {
        val t = s.replace("€", "").trim().replace(",", ".")
        val v = t.toDoubleOrNull() ?: return null
        return if (v <= 0 || v > 100_000) null else Math.round(v * 100)
    }
}

// ======================================================================= votaciones

data class Poll(val creator: Int, val pollId: Int, val a: String, val b: String, val actA: Int? = null, val actB: Int? = null, val atMs: Long, val votes: Map<Int, Int> = emptyMap()) {
    val key get() = creator * 1000 + pollId
    fun tally(): Pair<Int, Int> = votes.values.count { it == 0 } to votes.values.count { it == 1 }
}

// ======================================================================= recorrido

object Track {
    /** Distancia andada ignorando saltos imposibles del GPS (> 15 km/h) y ruido (< 5 m). */
    fun walkedMeters(points: List<Triple<Double, Double, Long>>): Double {
        var total = 0.0
        var last: Triple<Double, Double, Long>? = null
        for (p in points) {
            val l = last
            if (l == null) { last = p; continue }
            val d = Geo.distance(l.first, l.second, p.first, p.second)
            val dt = (p.third - l.third).coerceAtLeast(1)
            if (d < 5) continue
            if (d / dt > 4.2) continue // salto imposible del GPS: se descarta el punto
            total += d
            last = p
        }
        return total
    }
}

// ======================================================================= mensajes de sistema

/**
 * Mensajes de sistema que viajan como TEXT con código ≥ 200 (13 bytes de datos).
 * Así reutilizan la entrega fiable (repetición + confirmación) por todos los canales.
 */
object SystemMsg {
    const val FAV_ADD = 200
    const val FAV_DEL = 201
    const val GOING = 202     // "voy a ver X"
    const val EXPENSE = 203
    const val POLL = 204
    const val POLL_ACTS = 205
    const val VOTE = 206
    const val SOS = 250
    const val SAFE = 251      // SOS cancelado / estoy bien
    const val ARRIVED = 252   // llegué bien a casa / tienda
    const val EXPENSE_PARTS = 207 // quiénes participan en un gasto (hasta 11 por mensaje)
    const val EXPENSE_DEL = 208   // borrar un gasto

    fun isSystem(code: Int) = code >= 200

    fun int(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    fun readInt(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    fun pad(b: ByteArray) = b.copyOf(13)

    fun act(id: Int) = pad(int(id))

    /** Gasto: importe (3 bytes, hasta 167.772 €) + nº de participantes + concepto (9 bytes). */
    fun expense(cents: Long, parts: Int, desc: String): ByteArray {
        val c = cents.coerceIn(0, 0xFFFFFF).toInt()
        return pad(byteArrayOf((c shr 16).toByte(), (c shr 8).toByte(), c.toByte(), parts.toByte()) + NamePayload.truncateUtf8(desc, 9))
    }
    data class ExpenseMsg(val cents: Long, val parts: Int, val desc: String)
    fun readExpense(b: ByteArray) = ExpenseMsg(
        (((b[0].toInt() and 0xFF) shl 16) or ((b[1].toInt() and 0xFF) shl 8) or (b[2].toInt() and 0xFF)).toLong(),
        b[3].toInt() and 0xFF, NamePayload.decode(b.copyOfRange(4, 13)),
    )

    /** Participantes del gasto [refSeq]: hasta 11 miembros por mensaje. */
    fun expenseParts(refSeq: Int, ids: List<Int>) = pad(byteArrayOf((refSeq shr 8).toByte(), refSeq.toByte()) + ids.take(11).map { it.toByte() }.toByteArray())
    fun readExpenseParts(b: ByteArray) = (((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)) to (2 until 13).map { b[it].toInt() and 0xFF }.filter { it != 0 }
    fun expenseDel(refSeq: Int) = pad(byteArrayOf((refSeq shr 8).toByte(), refSeq.toByte()))
    fun readRef(b: ByteArray) = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)

    fun poll(id: Int, a: String, b: String) = pad(byteArrayOf(id.toByte()) + NamePayload.truncateUtf8(a, 6).copyOf(6) + NamePayload.truncateUtf8(b, 6).copyOf(6))
    fun readPoll(b: ByteArray) = Triple(b[0].toInt() and 0xFF, NamePayload.decode(b.copyOfRange(1, 7)), NamePayload.decode(b.copyOfRange(7, 13)))

    fun pollActs(id: Int, a: Int, b: Int) = pad(byteArrayOf(id.toByte()) + int(a) + int(b))
    fun readPollActs(b: ByteArray) = Triple(b[0].toInt() and 0xFF, readInt(b, 1), readInt(b, 5))

    fun vote(creator: Int, id: Int, choice: Int) = pad(byteArrayOf(creator.toByte(), id.toByte(), choice.toByte()))
    fun readVote(b: ByteArray) = Triple(b[0].toInt() and 0xFF, b[1].toInt() and 0xFF, b[2].toInt() and 0xFF)

    fun position(lat: Double, lon: Double) = pad(int(Math.round(lat * 1e7).toInt()) + int(Math.round(lon * 1e7).toInt()))
    fun readPosition(b: ByteArray): Pair<Double, Double>? {
        val la = readInt(b, 0); val lo = readInt(b, 4)
        return if (la == 0 && lo == 0) null else la / 1e7 to lo / 1e7
    }
}
