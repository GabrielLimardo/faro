package com.faro.app.core

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Claves de un grupo. Todos los miembros comparten [groupKey] (32 bytes), que se
 * intercambia en persona por QR. De ella se derivan claves independientes para
 * cifrar, autenticar, generar los EID rotativos y la "sala" del servidor de relevo.
 */
class GroupKeys(val groupKey: ByteArray) {
    init { require(groupKey.size == 32) { "La clave de grupo debe tener 32 bytes" } }

    val encKey: ByteArray = Crypto.hmac(groupKey, "faro-enc".toByteArray())
    val macKey: ByteArray = Crypto.hmac(groupKey, "faro-mac".toByteArray())
    val eidKey: ByteArray = Crypto.hmac(groupKey, "faro-eid".toByteArray())

    /** Token de 8 bytes para el servidor de relevo: no revela la clave ni a los miembros. */
    val roomToken: ByteArray = Crypto.hmac(groupKey, "faro-room".toByteArray()).copyOf(8)

    /** Huella corta para que dos personas comprueben que están en el mismo grupo. */
    val fingerprint: String
        get() = MessageDigest.getInstance("SHA-256").digest(groupKey)
            .copyOf(3).joinToString("") { "%02X".format(it) }

    fun eid(memberId: Int, slot: Long): ByteArray {
        val input = ByteArray(9)
        input[0] = memberId.toByte()
        for (i in 0 until 8) input[1 + i] = (slot shr (56 - 8 * i)).toByte()
        return Crypto.hmac(eidKey, input).copyOf(4)
    }
}

object Crypto {
    private val random = SecureRandom()

    fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** IV único por (miembro, franja, secuencia): nunca se reutiliza con la misma clave. */
    fun iv(memberId: Int, slot: Long, seq: Int): ByteArray {
        val iv = ByteArray(16)
        iv[0] = 0x46 // 'F'
        iv[1] = memberId.toByte()
        for (i in 0 until 8) iv[2 + i] = (slot shr (56 - 8 * i)).toByte()
        iv[10] = (seq shr 8).toByte()
        iv[11] = seq.toByte()
        return iv
    }

    fun aesCtr(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/CTR/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return c.doFinal(data)
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)

    fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
}

/** Resultado de abrir un paquete propio del grupo. */
data class OpenedPacket(
    val memberId: Int,
    val kind: PacketKind,
    val seq: Int,
    val ttl: Int,
    val payload: ByteArray,
) {
    val position: PositionPayload? get() =
        if (kind.carriesPosition) PositionPayload.decode(payload) else null
    val name: String? get() = if (kind == PacketKind.NAME) NamePayload.decode(payload) else null
}

/**
 * Sella y abre paquetes. Para reconocer qué miembro envía un EID sin probar
 * cada combinación, precalcula una tabla EID → miembro para la franja actual y la anterior/siguiente
 * (tolera relojes desajustados hasta 15 min).
 */
class PacketSealer(private val keys: GroupKeys, private val clock: () -> Long = { System.currentTimeMillis() / 1000 }) {
    private var tableSlot = Long.MIN_VALUE
    private var table: Map<Int, Pair<Int, Long>> = emptyMap()

    fun slotOf(epochSeconds: Long) = Math.floorDiv(epochSeconds, Protocol.SLOT_SECONDS)

    fun seal(memberId: Int, kind: PacketKind, seq: Int, payload: ByteArray, ttl: Int = Protocol.MAX_TTL): RawPacket {
        require(payload.size == Protocol.PAYLOAD_SIZE)
        val slot = slotOf(clock())
        val eid = keys.eid(memberId, slot)
        val cipher = Crypto.aesCtr(keys.encKey, Crypto.iv(memberId, slot, seq and 0xFFFF), payload)
        val unsigned = RawPacket(Protocol.VERSION, ttl, kind.code, eid, seq and 0xFFFF, cipher, ByteArray(4))
        val mac = Crypto.hmac(keys.macKey, unsigned.authenticatedBytes()).copyOf(4)
        return unsigned.copy(mac = mac)
    }

    /** Devuelve null si el paquete no es de este grupo o ha sido manipulado. */
    fun open(p: RawPacket): OpenedPacket? {
        val (memberId, slot) = lookup(p.eid) ?: return null
        val expected = Crypto.hmac(keys.macKey, p.authenticatedBytes()).copyOf(4)
        if (!Crypto.constantTimeEquals(expected, p.mac)) return null
        val kind = PacketKind.of(p.kindCode) ?: return null
        val plain = Crypto.aesCtr(keys.encKey, Crypto.iv(memberId, slot, p.seq), p.cipher)
        return OpenedPacket(memberId, kind, p.seq, p.ttl, plain)
    }

    private fun lookup(eid: ByteArray): Pair<Int, Long>? {
        val now = slotOf(clock())
        if (now != tableSlot) {
            val m = HashMap<Int, Pair<Int, Long>>(768)
            for (s in longArrayOf(now - 1, now, now + 1)) {
                for (member in 0..255) m[keyOf(keys.eid(member, s))] = member to s
            }
            table = m
            tableSlot = now
        }
        return table[keyOf(eid)]
    }

    private fun keyOf(b: ByteArray) =
        ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
}

/**
 * Invitación a un grupo: "FARO1:<nombre>:<clave base64url>". Va en el QR y también
 * dentro de un mensaje para compartir por WhatsApp, Telegram, etc. [find] la localiza
 * dentro de cualquier texto (el mensaje completo pegado o compartido a Faro).
 */
object Invite {
    private const val PREFIX = "FARO1:"
    private val pattern = Regex("FARO1:[A-Za-z0-9_-]*:[A-Za-z0-9_-]{43}")

    fun find(text: String): Pair<String, ByteArray>? =
        pattern.findAll(text).firstNotNullOfOrNull { decode(it.value) }

    fun shareMessage(groupName: String, key: ByteArray): String =
        "📍 Únete a mi grupo «$groupName» en Faro para encontrarnos en el festival aunque no haya cobertura.\n\n" +
            "1) Instala Faro.\n2) Copia este mensaje entero.\n3) Abre Faro → Grupo → Pegar invitación.\n\n" +
            encode(groupName, key) + "\n\n(Esta clave da acceso a tu ubicación: compártela solo con tu grupo.)"

    fun encode(groupName: String, key: ByteArray): String =
        PREFIX + Crypto.b64(groupName.take(24).toByteArray(Charsets.UTF_8)) + ":" + Crypto.b64(key)

    fun decode(text: String): Pair<String, ByteArray>? {
        if (!text.startsWith(PREFIX)) return null
        val parts = text.removePrefix(PREFIX).split(":")
        if (parts.size != 2) return null
        return try {
            val name = String(Crypto.unb64(parts[0]), Charsets.UTF_8)
            val key = Crypto.unb64(parts[1])
            if (key.size != 32) null else name to key
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
