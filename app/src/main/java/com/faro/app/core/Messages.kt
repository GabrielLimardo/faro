package com.faro.app.core

/**
 * Mensajes cortos sin conexión. Caben en un solo paquete de 25 bytes:
 * 1 byte con una frase predefinida + hasta 13 bytes de texto libre ("Barra 3", "Esc. Norte").
 * Así viajan por Bluetooth, malla, Wi‑Fi Aware, LoRa, internet o SMS igual que una posición.
 */
object QuickPhrases {
    val all: List<String> = listOf(
        "",                                   // 0: solo texto libre
        "Estoy aquí, ven",
        "Voy hacia ti",
        "Quédate donde estás",
        "Nos vemos en el punto de encuentro",
        "Estoy en el escenario principal",
        "Estoy en la barra",
        "Estoy en los baños",
        "Estoy en la entrada",
        "Estoy en la zona de comida",
        "Estoy junto a la torre de sonido",
        "Estoy en primera fila",
        "Estoy al fondo",
        "Estoy en el puesto médico",
        "Me voy a la tienda / camping",
        "Me voy a casa",
        "Me quedo sin batería",
        "Estoy bien",
        "¿Dónde estás?",
        "Llámame cuando puedas",
        "Espérame 10 min",
        "Necesito ayuda",
    )

    fun text(code: Int, free: String): String {
        val base = all.getOrNull(code).orEmpty()
        return when {
            base.isEmpty() -> free
            free.isBlank() -> base
            else -> "$base · $free"
        }
    }
}

object TextPayload {
    const val MAX_FREE_BYTES = 13

    fun encode(code: Int, free: String): ByteArray {
        val out = ByteArray(Protocol.PAYLOAD_SIZE)
        out[0] = code.coerceIn(0, 255).toByte()
        NamePayload.truncateUtf8(free.trim(), MAX_FREE_BYTES).copyInto(out, 1)
        return out
    }

    /** Para mensajes de sistema: código + 13 bytes binarios. */
    fun encodeRaw(code: Int, data: ByteArray): ByteArray {
        val out = ByteArray(Protocol.PAYLOAD_SIZE)
        out[0] = code.toByte()
        data.copyOf(13).copyInto(out, 1)
        return out
    }

    fun raw(b: ByteArray): ByteArray = b.copyOfRange(1, Protocol.PAYLOAD_SIZE)

    fun decode(b: ByteArray): Pair<Int, String> {
        val code = b[0].toInt() and 0xFF
        val rest = b.copyOfRange(1, b.size)
        return code to NamePayload.decode(rest)
    }
}

/** "Recibido": a quién (miembro) y qué mensaje (su secuencia). */
object AckPayload {
    fun encode(toMember: Int, seq: Int): ByteArray {
        val out = ByteArray(Protocol.PAYLOAD_SIZE)
        out[0] = toMember.toByte()
        out[1] = (seq shr 8).toByte()
        out[2] = seq.toByte()
        return out
    }

    fun decode(b: ByteArray): Pair<Int, Int> =
        (b[0].toInt() and 0xFF) to (((b[1].toInt() and 0xFF) shl 8) or (b[2].toInt() and 0xFF))
}

data class ChatMessage(
    val fromMember: Int,      // 0 = yo
    val toAll: Boolean = true,
    val code: Int,
    val free: String,
    val seq: Int,
    val atMs: Long,
    val ackedBy: Set<Int> = emptySet(),
) {
    val text get() = QuickPhrases.text(code, free)
    val mine get() = fromMember == 0
}

/**
 * Bandeja de salida: un mensaje se sigue reenviando (en la rotación de anuncios y en
 * cada sincronización) hasta que todos los amigos conocidos confirman o pasan [ttlMs].
 */
class Outbox(private val ttlMs: Long = 15 * 60_000L) {
    private data class Entry(val packet: RawPacket, val seq: Int, val createdMs: Long, var acked: Set<Int>)
    private val entries = ArrayList<Entry>()

    @Synchronized fun add(packet: RawPacket, seq: Int, nowMs: Long) { entries.add(Entry(packet, seq, nowMs, emptySet())) }

    /** Marca el ACK; devuelve true si correspondía a un mensaje pendiente. */
    @Synchronized fun ack(seq: Int, fromMember: Int): Boolean {
        val e = entries.firstOrNull { it.seq == seq } ?: return false
        e.acked = e.acked + fromMember
        return true
    }

    /** Paquetes que aún hay que repetir. [friends] = miembros conocidos que deben confirmar. */
    @Synchronized fun pending(nowMs: Long, friends: Set<Int>): List<RawPacket> {
        entries.removeAll { nowMs - it.createdMs > ttlMs || (friends.isNotEmpty() && it.acked.containsAll(friends)) }
        return entries.map { it.packet }
    }

    @Synchronized fun size() = entries.size
    @Synchronized fun clear() = entries.clear()
}

/**
 * Parámetros UWB (banda ultraancha). Solo hace falta enviar la dirección UWB local, el
 * canal y el id de sesión: la clave de sesión se deriva de la clave del grupo, así que
 * nadie de fuera puede medir la distancia contigo.
 */
data class UwbInfo(
    val capable: Boolean,
    val controller: Boolean,
    val address: Int,        // dirección corta (2 bytes)
    val channel: Int,
    val preamble: Int,
    val peerMember: Int,     // con quién quiero medir
    val sessionId: Int,
) {
    fun encode(): ByteArray {
        val out = ByteArray(Protocol.PAYLOAD_SIZE)
        out[0] = ((if (capable) 1 else 0) or (if (controller) 2 else 0)).toByte()
        out[1] = (address shr 8).toByte(); out[2] = address.toByte()
        out[3] = channel.toByte(); out[4] = preamble.toByte()
        out[5] = peerMember.toByte()
        for (i in 0 until 4) out[6 + i] = (sessionId shr (24 - 8 * i)).toByte()
        return out
    }

    companion object {
        fun decode(b: ByteArray): UwbInfo {
            var sid = 0
            for (i in 0 until 4) sid = (sid shl 8) or (b[6 + i].toInt() and 0xFF)
            return UwbInfo(
                capable = (b[0].toInt() and 1) != 0,
                controller = (b[0].toInt() and 2) != 0,
                address = ((b[1].toInt() and 0xFF) shl 8) or (b[2].toInt() and 0xFF),
                channel = b[3].toInt() and 0xFF,
                preamble = b[4].toInt() and 0xFF,
                peerMember = b[5].toInt() and 0xFF,
                sessionId = sid,
            )
        }

        /** El de menor número dirige la sesión; así nunca hay dos "controladores". */
        fun iAmController(myId: Int, peerId: Int) = myId < peerId

        /** Clave estática STS de 8 bytes para CONFIG_UNICAST_DS_TWR, derivada del grupo. */
        fun sessionKey(keys: GroupKeys, sessionId: Int): ByteArray {
            val info = ByteArray(8)
            info[0] = 'U'.code.toByte(); info[1] = 'W'.code.toByte()
            for (i in 0 until 4) info[2 + i] = (sessionId shr (24 - 8 * i)).toByte()
            return Crypto.hmac(keys.groupKey, info).copyOf(8)
        }
    }
}
