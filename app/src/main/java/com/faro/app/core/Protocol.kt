package com.faro.app.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Formato de paquete Faro (25 bytes, cabe en un anuncio BLE "legacy" no conectable,
 * en un SMS y en un datagrama UDP mínimo):
 *
 *  [0]      cabecera: versión (2 bits) | ttl (3 bits) | tipo (3 bits)
 *  [1..4]   EID: identificador efímero que rota cada 15 min (HMAC del grupo + miembro + franja)
 *  [5..6]   secuencia (uint16, en claro, parte del nonce)
 *  [7..20]  carga cifrada (14 bytes, AES-CTR)
 *  [21..24] MAC truncado (HMAC-SHA256, 4 bytes)
 *
 * El TTL no entra en el MAC para que cualquier móvil pueda reenviar el paquete (malla)
 * sin conocer la clave.
 */
object Protocol {
    const val VERSION = 1
    const val SIZE = 25
    const val PAYLOAD_SIZE = 14
    const val MAX_TTL = 4
    const val SLOT_SECONDS = 15 * 60L

    /** UUID de 16 bits con el que se anuncian los paquetes por BLE. */
    const val SERVICE_UUID_16 = 0xFA70
}

enum class PacketKind(val code: Int) {
    POSITION(0),   // posición normal
    SEARCHING(1),  // "¡te estoy buscando!" → el receptor pasa a modo Buscar
    LAST(2),       // última posición antes de quedarse sin batería
    NAME(3),       // anuncio del apodo del miembro
    FOUND(4),      // "ya te veo", desactiva la búsqueda en el otro móvil
    UWB(5),        // parámetros para medir con banda ultraancha (últimos metros)
    TEXT(6),       // mensaje corto sin conexión
    ACK(7);        // "recibido" de un mensaje corto

    /** Tipos que llevan una posición en la carga. */
    val carriesPosition get() = this == POSITION || this == SEARCHING || this == LAST || this == FOUND

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code }
    }
}

/** Datos de posición en claro (14 bytes). */
data class PositionPayload(
    val latE7: Int,
    val lonE7: Int,
    val epochSeconds: Long,
    val batteryPercent: Int,
    val accuracyMeters: Int,
) {
    val lat: Double get() = latE7 / 1e7
    val lon: Double get() = lonE7 / 1e7

    fun encode(): ByteArray = ByteBuffer.allocate(Protocol.PAYLOAD_SIZE).order(ByteOrder.BIG_ENDIAN).apply {
        putInt(latE7)
        putInt(lonE7)
        putInt((epochSeconds and 0xFFFFFFFFL).toInt())
        put(batteryPercent.coerceIn(0, 100).toByte())
        put(accuracyMeters.coerceIn(0, 255).toByte())
    }.array()

    companion object {
        fun of(lat: Double, lon: Double, epochSeconds: Long, battery: Int, accuracy: Float) = PositionPayload(
            latE7 = Math.round(lat * 1e7).toInt(),
            lonE7 = Math.round(lon * 1e7).toInt(),
            epochSeconds = epochSeconds,
            batteryPercent = battery,
            accuracyMeters = accuracy.toInt().coerceIn(0, 255),
        )

        fun decode(b: ByteArray): PositionPayload {
            require(b.size == Protocol.PAYLOAD_SIZE)
            val bb = ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN)
            return PositionPayload(
                latE7 = bb.int,
                lonE7 = bb.int,
                epochSeconds = bb.int.toLong() and 0xFFFFFFFFL,
                batteryPercent = bb.get().toInt() and 0xFF,
                accuracyMeters = bb.get().toInt() and 0xFF,
            )
        }
    }
}

/** Apodo de hasta 14 bytes UTF-8. */
object NamePayload {
    fun encode(name: String): ByteArray {
        val out = ByteArray(Protocol.PAYLOAD_SIZE)
        val raw = truncateUtf8(name.trim(), Protocol.PAYLOAD_SIZE)
        raw.copyInto(out)
        return out
    }

    fun decode(b: ByteArray): String {
        val end = b.indexOfFirst { it == 0.toByte() }.let { if (it < 0) b.size else it }
        return String(b, 0, end, Charsets.UTF_8)
    }

    /** Recorta sin partir un carácter multibyte. */
    fun truncateUtf8(s: String, maxBytes: Int): ByteArray {
        val sb = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val chunk = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
            if (bytes + chunk.size > maxBytes) break
            sb.appendCodePoint(cp)
            bytes += chunk.size
            i += Character.charCount(cp)
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}

/** Paquete tal como viaja (sin descifrar). */
data class RawPacket(
    val version: Int,
    val ttl: Int,
    val kindCode: Int,
    val eid: ByteArray,
    val seq: Int,
    val cipher: ByteArray,
    val mac: ByteArray,
) {
    fun encode(): ByteArray {
        val out = ByteArray(Protocol.SIZE)
        out[0] = header(version, ttl, kindCode)
        eid.copyInto(out, 1)
        out[5] = (seq shr 8).toByte()
        out[6] = seq.toByte()
        cipher.copyInto(out, 7)
        mac.copyInto(out, 21)
        return out
    }

    /** Clave para descartar duplicados en la malla (no depende del TTL). */
    val dedupKey: Long
        get() {
            var k = 0L
            for (b in eid) k = (k shl 8) or (b.toLong() and 0xFF)
            k = (k shl 16) or seq.toLong()
            k = (k shl 8) or (mac[0].toLong() and 0xFF)
            return k
        }

    fun withTtl(newTtl: Int) = copy(ttl = newTtl)

    /** Bytes autenticados: todo menos el TTL y el propio MAC. */
    fun authenticatedBytes(): ByteArray {
        val enc = encode()
        enc[0] = header(version, 0, kindCode)
        return enc.copyOfRange(0, 21)
    }

    override fun equals(other: Any?) = other is RawPacket && encode().contentEquals(other.encode())
    override fun hashCode() = encode().contentHashCode()

    companion object {
        fun header(version: Int, ttl: Int, kind: Int): Byte =
            (((version and 0x3) shl 6) or ((ttl and 0x7) shl 3) or (kind and 0x7)).toByte()

        fun decode(b: ByteArray): RawPacket? {
            if (b.size != Protocol.SIZE) return null
            val h = b[0].toInt() and 0xFF
            val version = h shr 6
            if (version != Protocol.VERSION) return null
            return RawPacket(
                version = version,
                ttl = (h shr 3) and 0x7,
                kindCode = h and 0x7,
                eid = b.copyOfRange(1, 5),
                seq = ((b[5].toInt() and 0xFF) shl 8) or (b[6].toInt() and 0xFF),
                cipher = b.copyOfRange(7, 21),
                mac = b.copyOfRange(21, 25),
            )
        }
    }
}
