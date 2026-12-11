package com.faro.app.core

import kotlin.math.roundToInt

/**
 * Mensajes de "campo cercano" para la búsqueda fina. Viajan dentro de paquetes de tipo UWB
 * (directos, TTL 0, cifrados como todo) con el bit alto del primer byte a 1, así caben en
 * los mismos anuncios Bluetooth de 25 bytes y en los mensajes de Wi‑Fi Aware.
 */
object Near {
    const val FLAG = 0x80

    // 1 = formato antiguo de GNSS (3.0), ya no se usa
    const val GNSS = 8        // trozo de pseudodistancias suavizadas por banda (GNSS diferencial)
    const val BARO = 2        // presión atmosférica
    const val ODO = 3         // mi odometría por pasos (para que el amigo me "siga")
    const val HEARD = 4       // con qué intensidad te oigo yo (RSSI simétrico)
    const val SOUND_REQ = 5   // propuesta de medición por sonido
    const val SOUND_REP = 6   // mi cuenta de muestras
    const val RANGE = 7       // una distancia que he medido yo (UWB/RTT/sonido): la compartimos
    const val OOB = 9         // trozo de negociación del módulo Ranging de Android 16
    const val CAPS = 10       // qué sé hacer (módulo Ranging, baliza de luz…)
    const val LIGHT_REQ = 11  // "te busco con la cámara: enciende la baliza"

    fun isNear(payload: ByteArray) = (payload[0].toInt() and FLAG) != 0
    fun type(payload: ByteArray) = payload[0].toInt() and 0x7F
    fun data(payload: ByteArray) = payload.copyOfRange(1, Protocol.PAYLOAD_SIZE)

    fun wrap(type: Int, data: ByteArray): ByteArray {
        val out = ByteArray(Protocol.PAYLOAD_SIZE)
        out[0] = (FLAG or type).toByte()
        data.copyOf(13).copyInto(out, 1)
        return out
    }

    private fun i32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun r32(b: ByteArray, o: Int) = SystemMsg.readInt(b, o)
    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun r16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    // ------------------------------------------------------------------ barómetro
    fun baro(hPa: Double) = wrap(BARO, i32((hPa * 1000).roundToInt()))
    fun readBaro(d: ByteArray) = r32(d, 0) / 1000.0

    // ------------------------------------------------------------------ odometría
    data class Odo(val eastM: Double, val northM: Double, val steps: Int, val headingDeg: Double)
    fun odo(o: Odo) = wrap(ODO, i32((o.eastM * 100).roundToInt()) + i32((o.northM * 100).roundToInt()) + u16(o.steps and 0xFFFF) + u16(((o.headingDeg % 360 + 360) % 360 * 100).roundToInt()))
    fun readOdo(d: ByteArray) = Odo(r32(d, 0) / 100.0, r32(d, 4) / 100.0, r16(d, 8), r16(d, 10) / 100.0)

    // ------------------------------------------------------------------ RSSI que oigo
    fun heard(list: List<Pair<Int, Int>>): ByteArray {
        val b = ByteArray(12)
        list.take(6).forEachIndexed { i, (m, r) -> b[i * 2] = m.toByte(); b[i * 2 + 1] = r.coerceIn(-127, 0).toByte() }
        return wrap(HEARD, b)
    }
    fun readHeard(d: ByteArray) = (0 until 6).mapNotNull { i -> val m = d[i * 2].toInt() and 0xFF; if (m == 0) null else m to d[i * 2 + 1].toInt() }

    // ------------------------------------------------------------------ sonido (BeepBeep)
    fun soundReq(session: Int, target: Int) = wrap(SOUND_REQ, byteArrayOf(session.toByte(), target.toByte()))
    fun readSoundReq(d: ByteArray) = (d[0].toInt() and 0xFF) to (d[1].toInt() and 0xFF)

    data class SoundRep(val session: Int, val target: Int, val delta: Double, val snrDb: Int, val initiator: Boolean)
    fun soundRep(r: SoundRep) = wrap(
        SOUND_REP,
        byteArrayOf(r.session.toByte(), r.target.toByte()) + i32((r.delta * 256).roundToInt()) + byteArrayOf(r.snrDb.coerceIn(0, 127).toByte(), if (r.initiator) 1 else 0),
    )
    fun readSoundRep(d: ByteArray) = SoundRep(d[0].toInt() and 0xFF, d[1].toInt() and 0xFF, r32(d, 2) / 256.0, d[6].toInt(), d[7].toInt() == 1)

    // ------------------------------------------------------------------ distancia compartida
    enum class Tech(val code: Int, val label: String, val sigma: Double) {
        UWB(1, "UWB", 0.15), RTT(2, "Wi‑Fi RTT", 1.5), SOUND(3, "Sonido", 0.08), CS(4, "Bluetooth CS", 0.3);
        companion object { fun of(c: Int) = entries.firstOrNull { it.code == c } }
    }
    data class Range(val target: Int, val tech: Tech, val meters: Double, val sigma: Double)
    fun range(r: Range) = wrap(RANGE, byteArrayOf(r.target.toByte(), r.tech.code.toByte()) + u16((r.meters * 100).roundToInt().coerceIn(0, 65535)) + u16((r.sigma * 100).roundToInt().coerceIn(1, 65535)))
    fun readRange(d: ByteArray) = Tech.of(d[1].toInt())?.let { Range(d[0].toInt() and 0xFF, it, r16(d, 2) / 100.0, r16(d, 4) / 100.0) }

    // ------------------------------------------------------------------ capacidades
    const val CAP_RANGING = 1   // módulo Ranging (Android 16): Channel Sounding/UWB/RTT
    const val CAP_LIGHT = 2     // puede mostrar y buscar la baliza de luz
    fun caps(bits: Int) = wrap(CAPS, byteArrayOf(bits.toByte()))
    fun readCaps(d: ByteArray) = d[0].toInt() and 0xFF
    fun lightReq(target: Int) = wrap(LIGHT_REQ, byteArrayOf(target.toByte()))
    fun readLightReq(d: ByteArray) = d[0].toInt() and 0xFF

    // ------------------------------------------------------------------ negociación troceada
    /**
     * Los mensajes de negociación del módulo Ranging son de decenas de bytes: se trocean en
     * paquetes de 10 bytes útiles: [destino][id(4)|índice(4)][total] + datos.
     */
    fun oobFragments(target: Int, msgId: Int, data: ByteArray): List<ByteArray> {
        val parts = data.toList().chunked(10).ifEmpty { listOf(emptyList()) }
        require(parts.size <= 15) { "mensaje OOB demasiado largo" }
        return parts.mapIndexed { i, part ->
            wrap(OOB, byteArrayOf(target.toByte(), (((msgId and 0xF) shl 4) or i).toByte(), ((parts.size shl 4) or part.size).toByte()) + part.toByteArray())
        }
    }

    data class OobFrag(val target: Int, val msgId: Int, val idx: Int, val count: Int, val data: ByteArray)
    fun readOob(d: ByteArray): OobFrag {
        val len = (d[2].toInt() and 0xF).coerceAtMost(10)
        return OobFrag(d[0].toInt() and 0xFF, (d[1].toInt() shr 4) and 0xF, d[1].toInt() and 0xF, (d[2].toInt() shr 4) and 0xF, d.copyOfRange(3, 3 + len))
    }

    /** Reensambla los mensajes de negociación de un amigo. */
    class OobAssembler {
        private val parts = HashMap<Int, Array<ByteArray?>>()
        fun add(f: OobFrag): ByteArray? {
            if (f.count == 0 || f.idx >= f.count) return null
            val a = parts.getOrPut(f.msgId) { arrayOfNulls(f.count) }.let { if (it.size != f.count) arrayOfNulls<ByteArray>(f.count).also { n -> parts[f.msgId] = n } else it }
            a[f.idx] = f.data
            if (a.any { it == null }) return null
            parts.remove(f.msgId)
            return a.fold(ByteArray(0)) { acc, b -> acc + b!! }
        }
    }

}

/** Convierte lat/lon a metros este/norte respecto a un origen (válido para unos km). */
object Enu {
    private const val R = 6_371_008.8
    fun of(lat0: Double, lon0: Double, lat: Double, lon: Double): Pair<Double, Double> =
        Math.toRadians(lon - lon0) * R * kotlin.math.cos(Math.toRadians(lat0)) to Math.toRadians(lat - lat0) * R
}
