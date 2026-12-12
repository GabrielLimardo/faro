package com.faro.app.core

/** Modo de trabajo. Reposo gasta casi nada; Buscar es intensivo y se apaga solo. */
enum class Mode { REST, SEARCH }

data class RadioPlan(
    val locationIntervalMs: Long,
    val locationMinDistanceM: Float,
    val highAccuracy: Boolean,
    val bleScanLowLatency: Boolean,
    /** Fracción del tiempo que el escáner BLE está encendido (ciclo de trabajo). */
    val bleScanDutyOnMs: Long,
    val bleScanDutyOffMs: Long,
    val advertiseLowLatency: Boolean,
    val relaySyncIntervalMs: Long,
    val smsAllowed: Boolean,
)

/**
 * Decide cuánta radio y GPS usar según el modo, la batería y la temperatura.
 * Es una función pura para poder probarla sin un móvil.
 */
object PowerPolicy {
    const val SEARCH_TIMEOUT_MS = 10 * 60_000L
    const val LAST_POSITION_BATTERY = 5
    const val HOT_CELSIUS = 42f

    fun plan(mode: Mode, battery: Int, charging: Boolean, temperatureC: Float, stationary: Boolean): RadioPlan {
        val low = battery <= 15 && !charging
        val critical = battery <= LAST_POSITION_BATTERY && !charging
        val hot = temperatureC >= HOT_CELSIUS

        if (mode == Mode.SEARCH && !critical) {
            val reduce = low || hot
            return RadioPlan(
                locationIntervalMs = if (reduce) 10_000 else 4_000,
                locationMinDistanceM = 0f, // posición fresca aunque estés quieto (el amigo ve "ahora")
                highAccuracy = true,
                bleScanLowLatency = !reduce,
                bleScanDutyOnMs = if (reduce) 6_000 else 10_000,
                bleScanDutyOffMs = if (reduce) 4_000 else 0,
                advertiseLowLatency = true,
                relaySyncIntervalMs = if (reduce) 30_000 else 15_000,
                smsAllowed = true,
            )
        }
        val base = when {
            critical -> 15 * 60_000L
            low || hot -> 10 * 60_000L
            stationary -> 8 * 60_000L
            else -> 3 * 60_000L
        }
        return RadioPlan(
            locationIntervalMs = base,
            locationMinDistanceM = 20f,
            highAccuracy = false,
            bleScanLowLatency = false,
            bleScanDutyOnMs = 4_000,
            bleScanDutyOffMs = if (low || hot || critical) 56_000 else 26_000,
            advertiseLowLatency = false,
            relaySyncIntervalMs = if (critical) 15 * 60_000L else base,
            smsAllowed = critical,
        )
    }

    /**
     * Respaldo por SMS: solo si estoy buscando (o con batería crítica) y llevo un rato
     * sin oír al grupo por ningún otro canal, y sin pasarme de un SMS cada [minGapMs].
     */
    fun shouldSendSms(
        plan: RadioPlan,
        nowMs: Long,
        lastHeardAnyChannelMs: Long,
        lastSmsMs: Long,
        silenceMs: Long = 3 * 60_000L,
        minGapMs: Long = 5 * 60_000L,
    ): Boolean = plan.smsAllowed &&
        nowMs - lastHeardAnyChannelMs >= silenceMs &&
        nowMs - lastSmsMs >= minGapMs
}

/**
 * Lógica de la malla: decide qué paquetes ajenos reenviar.
 * Descarta duplicados, paquetes sin TTL y limita cuántos reenvía por minuto
 * para no saturar el aire cuando hay miles de móviles.
 */
class MeshRelay(
    private val capacity: Int = 512,
    private val maxRelaysPerMinute: Int = 30,
    private val maxQueue: Int = 8,
) {
    private val seen = object : LinkedHashMap<Long, Long>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?) = size > capacity
    }
    private val relayTimes = ArrayDeque<Long>()
    private val queue = ArrayDeque<RawPacket>()

    /** true si es la primera vez que se ve este paquete. */
    @Synchronized
    fun markSeen(p: RawPacket, nowMs: Long): Boolean {
        val k = p.dedupKey
        val first = !seen.containsKey(k)
        seen[k] = nowMs
        return first
    }

    /** Llama con cada paquete ajeno (de otro grupo o ya leído) recibido por primera vez. */
    @Synchronized
    fun offer(p: RawPacket, nowMs: Long): Boolean {
        if (p.ttl <= 0) return false
        while (relayTimes.isNotEmpty() && nowMs - relayTimes.first() > 60_000) relayTimes.removeFirst()
        if (relayTimes.size >= maxRelaysPerMinute) return false
        if (queue.size >= maxQueue) queue.removeFirst()
        queue.addLast(p.withTtl(p.ttl - 1))
        relayTimes.addLast(nowMs)
        return true
    }

    @Synchronized
    fun poll(): RawPacket? = queue.removeFirstOrNull()

    @Synchronized
    fun pending() = queue.size
}

/** Formato de SMS: "FARO:" + paquete en base64url (34 caracteres). */
object SmsCodec {
    const val PREFIX = "FARO:"

    fun encode(p: RawPacket) = PREFIX + Crypto.b64(p.encode())

    fun decode(body: String): RawPacket? {
        val i = body.indexOf(PREFIX)
        if (i < 0) return null
        val token = body.substring(i + PREFIX.length).trim().takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' }
        return try {
            RawPacket.decode(Crypto.unb64(token))
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

/**
 * Protocolo UDP con el servidor de relevo (opcional, para cuando hay un instante de datos):
 * petición  = 'F' | sala(8) | n(1) | n × paquete(25) | ceros de relleno
 * respuesta = 'f' | n(1) | n × paquete(25)   (paquetes recientes de la misma sala)
 */
object RelayCodec {
    /** Tamaño al que se rellena la petición para poder recibir hasta 20 paquetes (respuesta <= petición). */
    const val FULL_REQUEST = 10 + 20 * Protocol.SIZE

    /**
     * El servidor nunca responde con más bytes de los que recibe (anti-amplificación), así que la
     * petición se rellena con ceros hasta [FULL_REQUEST]. [n] sigue siendo el número real de paquetes;
     * un servidor antiguo ignora los bytes de más (solo exige la longitud mínima).
     */
    fun request(room: ByteArray, packets: List<RawPacket>): ByteArray {
        require(room.size == 8)
        val list = packets.take(20)
        val out = ByteArray(maxOf(FULL_REQUEST, 10 + list.size * Protocol.SIZE))
        out[0] = 'F'.code.toByte()
        room.copyInto(out, 1)
        out[9] = list.size.toByte()
        list.forEachIndexed { i, p -> p.encode().copyInto(out, 10 + i * Protocol.SIZE) }
        return out
    }

    fun parseResponse(b: ByteArray, len: Int = b.size): List<RawPacket> {
        if (len < 2 || b[0] != 'f'.code.toByte()) return emptyList()
        val n = b[1].toInt() and 0xFF
        val out = ArrayList<RawPacket>(n)
        for (i in 0 until n) {
            val start = 2 + i * Protocol.SIZE
            if (start + Protocol.SIZE > len) break
            RawPacket.decode(b.copyOfRange(start, start + Protocol.SIZE))?.let(out::add)
        }
        return out
    }
}
