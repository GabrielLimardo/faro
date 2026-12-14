package com.faro.app.data

import android.content.Context
import androidx.core.content.edit
import com.faro.app.core.ChatMessage
import com.faro.app.core.ControlPoint
import com.faro.app.core.Crypto
import com.faro.app.core.GeoPoint
import com.faro.app.core.ImgPoint
import com.faro.app.core.Spot
import org.json.JSONArray
import org.json.JSONObject

data class Group(val name: String, val key: ByteArray)

/** Ajustes persistentes. SharedPreferences es suficiente y no añade dependencias. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("faro", Context.MODE_PRIVATE)

    /** Borra todos los ajustes y datos guardados. Conserva solo el contador de secuencia del cifrado (no es personal y evita repetir nonces). */
    fun wipe() {
        val seq = if (sp.contains("seq")) sp.getInt("seq", 0) else null
        sp.edit(commit = true) {
            clear()
            if (seq != null) putInt("seq", seq)
        }
    }

    var group: Group?
        get() {
            val k = sp.getString("group_key", null) ?: return null
            return Group(sp.getString("group_name", "Mi grupo")!!, Crypto.unb64(k))
        }
        set(value) = sp.edit {
            if (value == null) { remove("group_key"); remove("group_name"); remove("friend_names") }
            else { putString("group_key", Crypto.b64(value.key)); putString("group_name", value.name) }
        }

    /** Identificador de este móvil dentro del grupo (1..255), elegido al azar una vez. */
    val memberId: Int
        get() {
            var id = sp.getInt("member_id", 0)
            if (id == 0) {
                id = 1 + (Crypto.randomBytes(1)[0].toInt() and 0xFF) % 255
                sp.edit { putInt("member_id", id) }
            }
            return id
        }

    /** Elige otro número libre (distinto de los de [avoid]) y lo guarda. Devuelve el nuevo. */
    fun rerollMemberId(avoid: Set<Int>): Int {
        var id: Int
        do { id = 1 + (Crypto.randomBytes(1)[0].toInt() and 0xFF) % 255 } while (id in avoid)
        sp.edit { putInt("member_id", id) }
        return id
    }

    var nickname: String
        get() = sp.getString("nickname", "") ?: ""
        set(v) = sp.edit { putString("nickname", v.take(20)) }

    /** Secuencia que nunca se repite dentro de la misma franja (forma parte del nonce). */
    @Synchronized
    fun nextSeq(): Int {
        // En memoria, reservando bloques de 200 en disco: en búsqueda fina se envían varios
        // paquetes por segundo y no queremos escribir en el almacenamiento cada vez. Tras un
        // cierre inesperado se salta al siguiente bloque, así nunca se repite (es parte del nonce).
        if (seqCur < 0 || seqCur >= seqReserved) {
            // Instalación nueva: empieza en un valor aleatorio de 16 bits para no reutilizar nonces
            // con otro móvil que también arrancó en 0 (el nonce lleva miembro + franja + secuencia).
            val base = if (seqCur < 0) {
                if (sp.contains("seq")) sp.getInt("seq", 0)
                else Crypto.randomBytes(2).let { ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF) }
            } else seqCur
            seqReserved = base + 200
            sp.edit(commit = true) { putInt("seq", seqReserved and 0xFFFF) }
            seqCur = base
        }
        seqCur++
        return seqCur and 0xFFFF
    }

    private var seqCur = -1
    private var seqReserved = 0

    var relayHost: String
        get() = sp.getString("relay_host", "") ?: ""
        set(v) = sp.edit { putString("relay_host", v.trim()) }

    var relayPort: Int
        get() = sp.getInt("relay_port", 47070)
        set(v) = sp.edit { putInt("relay_port", v) }

    var smsNumbers: List<String>
        get() = (sp.getString("sms_numbers", "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        set(v) = sp.edit { putString("sms_numbers", v.joinToString(",")) }

    var smsEnabled: Boolean
        get() = sp.getBoolean("sms_enabled", false)
        set(v) = sp.edit { putBoolean("sms_enabled", v) }

    var meshRelay: Boolean
        get() = sp.getBoolean("mesh_relay", true)
        set(v) = sp.edit { putBoolean("mesh_relay", v) }

    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit { putBoolean("haptics", v) }

    var onboarded: Boolean
        get() = sp.getBoolean("onboarded", false)
        set(v) = sp.edit { putBoolean("onboarded", v) }

    var friendNames: Map<Int, String>
        get() {
            val o = JSONObject(sp.getString("friend_names", "{}") ?: "{}")
            return o.keys().asSequence().associate { it.toInt() to o.getString(it) }
        }
        set(v) = sp.edit { putString("friend_names", JSONObject(v.mapKeys { it.key.toString() }).toString()) }

    var spots: List<Spot>
        get() {
            val arr = JSONArray(sp.getString("spots", "[]") ?: "[]")
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Spot(
                    o.getString("id"), o.getString("label"), o.getString("emoji"),
                    o.getDouble("lat"), o.getDouble("lon"), o.getLong("t"), o.optLong("deadline", 0),
                )
            }
        }
        set(v) = sp.edit {
            val arr = JSONArray()
            v.forEach {
                arr.put(JSONObject().apply {
                    put("id", it.id); put("label", it.label); put("emoji", it.emoji)
                    put("lat", it.lat); put("lon", it.lon); put("t", it.createdEpochSeconds)
                    put("deadline", it.deadlineEpochSeconds)
                })
            }
            putString("spots", arr.toString())
        }

    var messages: List<ChatMessage>
        get() {
            val arr = JSONArray(sp.getString("messages", "[]") ?: "[]")
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val acked = o.optJSONArray("acked")
                ChatMessage(
                    o.getInt("from"), true, o.getInt("code"), o.getString("free"), o.getInt("seq"), o.getLong("at"),
                    (0 until (acked?.length() ?: 0)).map { acked!!.getInt(it) }.toSet(),
                )
            }
        }
        set(v) = sp.edit {
            val arr = JSONArray()
            v.forEach { m ->
                arr.put(JSONObject().apply {
                    put("from", m.fromMember); put("code", m.code); put("free", m.free); put("seq", m.seq); put("at", m.atMs)
                    put("acked", JSONArray(m.ackedBy.toList()))
                })
            }
            putString("messages", arr.toString())
        }

    /** Clave gratuita de Google AI Studio para leer carteles con Gemini en la nube (opcional). */
    var geminiKey: String
        get() = sp.getString("gemini_key", "") ?: ""
        set(v) = sp.edit { putString("gemini_key", v.trim()) }

    /** Calibración aprendida de la pareja (yo, amigo [member]) en el grupo actual. */
    fun pairCalibration(member: Int): String? = sp.getString("paircal_$member", null)
    fun setPairCalibration(member: Int, v: String) = sp.edit { putString("paircal_$member", v) }

    var geminiModel: String
        get() = sp.getString("gemini_model", "gemini-2.5-flash") ?: "gemini-2.5-flash"
        set(v) = sp.edit { putString("gemini_model", v.trim().ifEmpty { "gemini-2.5-flash" }) }

    var awareEnabled: Boolean
        get() = sp.getBoolean("aware", true)
        set(v) = sp.edit { putBoolean("aware", v) }

    var uwbEnabled: Boolean
        get() = sp.getBoolean("uwb", true)
        set(v) = sp.edit { putBoolean("uwb", v) }

    /** Dirección Bluetooth del nodo LoRa Meshtastic emparejado ("" = ninguno). */
    var loraAddress: String
        get() = sp.getString("lora_addr", "") ?: ""
        set(v) = sp.edit { putString("lora_addr", v) }

    var loraName: String
        get() = sp.getString("lora_name", "") ?: ""
        set(v) = sp.edit { putString("lora_name", v) }

    /** Plano del festival: copia local de la imagen + dos puntos de control. */
    var planFile: String
        get() = sp.getString("plan_file", "") ?: ""
        set(v) = sp.edit { putString("plan_file", v) }

    var planPoints: List<ControlPoint>
        get() {
            val arr = JSONArray(sp.getString("plan_points", "[]") ?: "[]")
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ControlPoint(ImgPoint(o.getDouble("x"), o.getDouble("y")), GeoPoint(o.getDouble("lat"), o.getDouble("lon")))
            }
        }
        set(v) = sp.edit {
            val arr = JSONArray()
            v.forEach { arr.put(JSONObject().apply { put("x", it.img.x); put("y", it.img.y); put("lat", it.geo.lat); put("lon", it.geo.lon) }) }
            putString("plan_points", arr.toString())
        }
}
