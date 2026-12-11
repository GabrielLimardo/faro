package com.faro.app.core

import java.io.ByteArrayOutputStream

/**
 * Puente con un nodo LoRa Meshtastic por Bluetooth. Solo implementamos el trozo mínimo
 * del protocolo (protobuf a mano, sin dependencias):
 *   ToRadio   { packet(1): MeshPacket, want_config_id(3): uint32 }
 *   FromRadio { packet(2): MeshPacket, config_complete_id(7) }
 *   MeshPacket{ from(1): fixed32, to(2): fixed32, channel(3), decoded(4): Data, id(6): fixed32,
 *               hop_limit(9), want_ack(10), rx_rssi(12) }
 *   Data      { portnum(1): enum, payload(2): bytes }
 * Nuestros 25 bytes viajan en el puerto PRIVATE_APP (256), ya cifrados por Faro.
 */
object Meshtastic {
    const val SERVICE = "6ba1b218-15a8-461f-9fa8-5dcae273eafd"
    const val TO_RADIO = "f75c76d2-129e-4dad-a1dd-7866124401e7"
    const val FROM_RADIO = "2c55e69e-4993-11ed-b878-0242ac120002"
    const val FROM_NUM = "ed9da18c-a800-4f66-a670-aa7547e34453"
    const val PORT_PRIVATE_APP = 256
    const val BROADCAST = 0xFFFFFFFFL

    fun wantConfig(id: Int): ByteArray = Pb().varintField(3, id.toLong() and 0xFFFFFFFFL).bytes()

    fun toRadioPacket(payload: ByteArray, packetId: Int, hopLimit: Int = 3): ByteArray {
        val data = Pb().varintField(1, PORT_PRIVATE_APP.toLong()).bytesField(2, payload).bytes()
        val mesh = Pb()
            .fixed32Field(2, BROADCAST)
            .bytesField(4, data)
            .fixed32Field(6, packetId.toLong() and 0xFFFFFFFFL)
            .varintField(9, hopLimit.toLong())
            .bytes()
        return Pb().bytesField(1, mesh).bytes()
    }

    data class Received(val from: Long, val payload: ByteArray, val rssi: Int?)

    /** Extrae un paquete de Faro de un FromRadio; null si es otra cosa (config, texto, etc.). */
    fun parseFromRadio(b: ByteArray): Received? {
        val packet = Pb.fields(b).firstOrNull { it.number == 2 && it.bytes != null }?.bytes ?: return null
        val pf = Pb.fields(packet)
        val decoded = pf.firstOrNull { it.number == 4 }?.bytes ?: return null
        val df = Pb.fields(decoded)
        val port = df.firstOrNull { it.number == 1 }?.varint ?: return null
        if (port != PORT_PRIVATE_APP.toLong()) return null
        val payload = df.firstOrNull { it.number == 2 }?.bytes ?: return null
        val from = pf.firstOrNull { it.number == 1 }?.varint ?: 0
        val rssi = pf.firstOrNull { it.number == 12 }?.varint?.toInt()
        return Received(from, payload, rssi)
    }

    fun isConfigComplete(b: ByteArray) = Pb.fields(b).any { it.number == 7 }

    /** Codificador/decodificador protobuf mínimo. */
    class Pb {
        private val out = ByteArrayOutputStream()
        fun bytes(): ByteArray = out.toByteArray()

        private fun varint(v: Long) {
            var x = v
            while (true) {
                if (x and 0x7FL.inv() == 0L) { out.write(x.toInt()); return }
                out.write(((x and 0x7F) or 0x80).toInt())
                x = x ushr 7
            }
        }
        private fun tag(n: Int, wire: Int) = varint(((n shl 3) or wire).toLong())

        fun varintField(n: Int, v: Long) = apply { tag(n, 0); varint(v) }
        fun bytesField(n: Int, b: ByteArray) = apply { tag(n, 2); varint(b.size.toLong()); out.write(b) }
        fun fixed32Field(n: Int, v: Long) = apply {
            tag(n, 5)
            for (i in 0 until 4) out.write(((v shr (8 * i)) and 0xFF).toInt())
        }

        data class Field(val number: Int, val varint: Long? = null, val bytes: ByteArray? = null)

        companion object {
            fun fields(b: ByteArray): List<Field> {
                val res = ArrayList<Field>()
                var i = 0
                fun readVarint(): Long {
                    var shift = 0; var r = 0L
                    while (i < b.size) {
                        val c = b[i++].toInt() and 0xFF
                        r = r or ((c and 0x7F).toLong() shl shift)
                        if (c and 0x80 == 0) return r
                        shift += 7
                        if (shift > 63) throw IllegalArgumentException("varint")
                    }
                    throw IllegalArgumentException("truncado")
                }
                try {
                    while (i < b.size) {
                        val key = readVarint()
                        val n = (key ushr 3).toInt(); val wire = (key and 7).toInt()
                        when (wire) {
                            0 -> res.add(Field(n, varint = readVarint()))
                            1 -> { var v = 0L; for (k in 0 until 8) v = v or ((b[i + k].toLong() and 0xFF) shl (8 * k)); i += 8; res.add(Field(n, varint = v)) }
                            2 -> { val len = readVarint().toInt(); require(len >= 0 && i + len <= b.size); res.add(Field(n, bytes = b.copyOfRange(i, i + len))); i += len }
                            5 -> { var v = 0L; for (k in 0 until 4) v = v or ((b[i + k].toLong() and 0xFF) shl (8 * k)); i += 4; res.add(Field(n, varint = v)) }
                            else -> return res
                        }
                    }
                } catch (e: RuntimeException) {
                    return res
                }
                return res
            }
        }
    }
}

/**
 * Límite legal en la banda europea de 868 MHz: ~1 % del tiempo emitiendo.
 * Con el preset por defecto de Meshtastic (LongFast) un paquete nuestro ocupa ~1 s de aire,
 * así que nos limitamos a 30 envíos por hora (≈ 0,8 %) y dejamos margen al resto de la red.
 */
class DutyCycleLimiter(private val maxPerHour: Int = 30, private val minGapMs: Long = 20_000) {
    private val sent = ArrayDeque<Long>()

    @Synchronized
    fun tryAcquire(nowMs: Long): Boolean {
        while (sent.isNotEmpty() && nowMs - sent.first() > 3_600_000) sent.removeFirst()
        if (sent.size >= maxPerHour) return false
        if (sent.isNotEmpty() && nowMs - sent.last() < minGapMs) return false
        sent.addLast(nowMs)
        return true
    }
}
