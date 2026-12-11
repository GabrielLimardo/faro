package com.faro.app.data

import com.faro.app.core.Friend
import com.faro.app.core.Gnss
import com.faro.app.core.Near
import com.faro.app.core.PairCalibration
import org.json.JSONArray
import org.json.JSONObject

/**
 * Formato del modo registro: un JSON por línea (JSONL).
 *  - Una cabecera ("header") con el móvil, lo que sabe hacer y la calibración guardada.
 *  - Todo lo que entra a NearFusion con los mismos argumentos (para reproducirlo idéntico).
 *  - Lo que sale (la estimación de cada segundo), marcas del usuario ("estamos juntos", "a 10 m"),
 *    paquetes recibidos, batería… para analizarlo después.
 * Todo queda en el móvil hasta que el usuario decide compartir el archivo.
 */
object Recording {
    const val VERSION = 1

    // ------------------------------------------------------------------ a JSON

    fun line(type: String, nowMs: Long, wallMs: Long, fields: Map<String, Any?>): String {
        val o = JSONObject().put("ev", type).put("t", nowMs).put("w", wallMs)
        for ((k, v) in fields) o.put(k, toJson(v))
        return o.toString()
    }

    @Suppress("UNCHECKED_CAST")
    private fun toJson(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Double -> if (v.isNaN() || v.isInfinite()) JSONObject.NULL else v
        is Number, is Boolean, is String -> v
        is ByteArray -> v.joinToString("") { "%02x".format(it) }
        is MyFix -> JSONObject().put("lat", v.lat).put("lon", v.lon).put("acc", v.accuracy.toDouble())
            .put("ts", v.epochSeconds).put("spd", v.speed.toDouble()).put("brg", v.bearing?.toDouble() ?: JSONObject.NULL)
        is Friend -> JSONObject().put("m", v.memberId).put("lat", v.lat).put("lon", v.lon).put("acc", v.accuracyM).put("ts", v.fixEpochSeconds)
        is Near.Odo -> JSONObject().put("e", v.eastM).put("n", v.northM).put("s", v.steps).put("h", v.headingDeg)
        is Gnss.Obs -> JSONArray().put(v.key).put(v.band.code).put(v.pr).put(v.prRate).put(v.cn0)
            .put(v.adr ?: JSONObject.NULL).put(v.sigma).put(v.smoothN).put(v.carrier)
        is Map<*, *> -> if (v.values.firstOrNull() is Gnss.SatGeom) JSONArray().also { a ->
            (v as Map<Int, Gnss.SatGeom>).forEach { (k, g) -> a.put(JSONArray().put(k).put(g.azDeg).put(g.elDeg)) }
        } else JSONObject().also { o -> v.forEach { (k, x) -> o.put(k.toString(), toJson(x)) } }
        is List<*> -> JSONArray().also { a -> v.forEach { a.put(toJson(it)) } }
        else -> v.toString()
    }

    // ------------------------------------------------------------------ de JSON

    private fun JSONObject.dbl(k: String): Double? = if (isNull(k) || !has(k)) null else getDouble(k)

    fun fix(o: JSONObject?): MyFix? = o?.let {
        MyFix(it.getDouble("lat"), it.getDouble("lon"), it.getDouble("acc").toFloat(), it.getLong("ts"),
            it.optDouble("spd", 0.0).toFloat(), it.dbl("brg")?.toFloat())
    }

    fun friend(o: JSONObject?): Friend? = o?.let {
        Friend(it.getInt("m"), lat = it.getDouble("lat"), lon = it.getDouble("lon"), accuracyM = it.getInt("acc"), fixEpochSeconds = it.getLong("ts"))
    }

    fun odo(o: JSONObject?): Near.Odo? = o?.let { Near.Odo(it.getDouble("e"), it.getDouble("n"), it.getInt("s"), it.getDouble("h")) }

    fun obs(a: JSONArray): Gnss.Obs = Gnss.Obs(
        a.getInt(0), a.getDouble(2), a.getDouble(3), a.getDouble(4),
        if (a.getInt(1) == 1) Gnss.Band.L5 else Gnss.Band.L1,
        if (a.isNull(5)) null else a.getDouble(5), a.getDouble(6), a.getInt(7), a.getBoolean(8),
    )

    fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    // ------------------------------------------------------------------ reproducir

    /** Lo que se sabe de la grabación además de las entradas del filtro. */
    data class Replay(
        val header: JSONObject?,
        /** (ms, amigo, distancia real en metros) que marcó el usuario. */
        val marks: List<Triple<Long, Int, Double>>,
        /** (ms, amigo, distancia que estimaba el filtro grabado, distancia que estima el reproducido). */
        val compare: List<Pair<Long, Pair<Double?, Double?>>>,
        val events: Int,
    )

    /**
     * Vuelve a pasar una grabación por un NearFusion nuevo (p. ej. con un algoritmo cambiado)
     * y devuelve lo que estimaba entonces frente a lo que estima ahora, junto a las marcas reales.
     */
    fun replay(lines: Sequence<String>, fusion: NearFusion = NearFusion(), member: Int? = null): Replay {
        var header: JSONObject? = null
        val marks = ArrayList<Triple<Long, Int, Double>>()
        val cmp = ArrayList<Pair<Long, Pair<Double?, Double?>>>()
        var n = 0
        for (raw in lines) {
            if (raw.isBlank()) continue
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            val t = o.optLong("t")
            n++
            when (o.optString("ev")) {
                "header" -> {
                    header = o
                    fusion.myId = o.optInt("member")
                    val cal = o.optJSONObject("cal")
                    if (cal != null) fusion.calStore = { id -> PairCalibration.decode(cal.optString(id.toString(), "").ifEmpty { null }) }
                }
                "tick" -> {
                    fusion.myHeading = o.optDouble("hdg", 0.0)
                    fusion.myBaroHpa = o.dbl("baro")
                    val fr = o.optJSONArray("friends")?.let { a -> (0 until a.length()).mapNotNull { friend(a.getJSONObject(it)) } } ?: emptyList()
                    fusion.tick(t, fix(o.optJSONObject("fix")), fr, odo(o.optJSONObject("odo")))
                }
                "epoch" -> {
                    val a = o.getJSONArray("obs"); val g = o.getJSONArray("geom")
                    val geom = (0 until g.length()).associate { i -> g.getJSONArray(i).let { it.getInt(0) to Gnss.SatGeom(it.getDouble(1), it.getDouble(2)) } }
                    fusion.onMyEpoch(t, (0 until a.length()).map { obs(a.getJSONArray(it)) }, geom)
                }
                "rssi" -> fusion.onRssi(o.getInt("m"), o.getInt("v"), t)
                "range" -> fusion.onRange(o.getInt("m"), Near.Tech.valueOf(o.getString("tech")), o.getDouble("d"), o.getDouble("s"), t)
                "uwb" -> { fusion.myHeading = o.optDouble("hdg", 0.0); fusion.onUwb(o.getInt("m"), o.dbl("d"), o.dbl("az"), t) }
                "bearing" -> fusion.onBearing(o.getInt("m"), o.getDouble("b"), o.getDouble("s"), o.getString("tag"), t)
                "near" -> fusion.onNear(o.getInt("m"), o.getInt("type"), hex(o.getString("data")), fix(o.optJSONObject("fix")), friend(o.optJSONObject("friend")), t)
                "found" -> { fusion.myBaroHpa = o.dbl("baro"); fusion.foundTogether(o.getInt("m"), t) }
                "calbaro" -> { fusion.myBaroHpa = o.dbl("baro"); fusion.calibrateBaro(o.getInt("m")) }
                "mark" -> o.dbl("dist")?.let { marks += Triple(t, o.optInt("m"), it) }
                "est" -> {
                    val m = o.optInt("m")
                    if (member == null || m == member) cmp += t to (o.dbl("dist") to fusion.estimates.value[m]?.estimate?.distance)
                }
            }
        }
        return Replay(header, marks, cmp, n)
    }
}
