package com.faro.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private val key = ByteArray(32) { it.toByte() }
    private var now = 1_800_000_000L
    private val sealer = PacketSealer(GroupKeys(key)) { now }
    private val pos = PositionPayload.of(40.4167754, -3.7037902, now, 87, 6.4f)

    @Test fun packetFitsInLegacyBleAdvertisement() {
        // 31 bytes máx − 4 (cabecera de "service data" con UUID de 16 bits) = 27
        val p = sealer.seal(7, PacketKind.POSITION, 1, pos.encode())
        assertEquals(25, p.encode().size)
        assertTrue(p.encode().size <= 27)
    }

    @Test fun positionPayloadRoundTripKeepsCentimetrePrecision() {
        val d = PositionPayload.decode(pos.encode())
        assertEquals(40.4167754, d.lat, 1e-7)
        assertEquals(-3.7037902, d.lon, 1e-7)
        assertEquals(now, d.epochSeconds)
        assertEquals(87, d.batteryPercent)
        assertEquals(6, d.accuracyMeters)
    }

    @Test fun payloadClampsOutOfRangeValues() {
        val d = PositionPayload.decode(PositionPayload.of(0.0, 0.0, now, 150, 900f).encode())
        assertEquals(100, d.batteryPercent)
        assertEquals(255, d.accuracyMeters)
    }

    @Test fun sealAndOpenRoundTrip() {
        val raw = sealer.seal(42, PacketKind.SEARCHING, 1234, pos.encode())
        val decoded = RawPacket.decode(raw.encode())!!
        val opened = sealer.open(decoded)!!
        assertEquals(42, opened.memberId)
        assertEquals(PacketKind.SEARCHING, opened.kind)
        assertEquals(1234, opened.seq)
        assertEquals(pos, opened.position)
    }

    @Test fun ciphertextDoesNotLeakCoordinates() {
        val raw = sealer.seal(1, PacketKind.POSITION, 5, pos.encode())
        assertFalse(raw.cipher.contentEquals(pos.encode()))
    }

    @Test fun differentSequenceGivesDifferentCiphertext() {
        val a = sealer.seal(1, PacketKind.POSITION, 1, pos.encode())
        val b = sealer.seal(1, PacketKind.POSITION, 2, pos.encode())
        assertFalse(a.cipher.contentEquals(b.cipher))
    }

    @Test fun tamperedPacketIsRejected() {
        val bytes = sealer.seal(3, PacketKind.POSITION, 9, pos.encode()).encode()
        for (i in listOf(1, 6, 10, 20, 22)) {
            val t = bytes.copyOf()
            t[i] = (t[i].toInt() xor 0x01).toByte()
            assertNull("byte $i manipulado debería rechazarse", RawPacket.decode(t)?.let(sealer::open))
        }
    }

    @Test fun ttlChangeByRelayKeepsPacketValid() {
        val raw = sealer.seal(3, PacketKind.POSITION, 9, pos.encode())
        val relayed = raw.withTtl(1)
        val opened = sealer.open(RawPacket.decode(relayed.encode())!!)
        assertNotNull(opened)
        assertEquals(1, opened!!.ttl)
    }

    @Test fun otherGroupCannotOpen() {
        val other = PacketSealer(GroupKeys(ByteArray(32) { 9 })) { now }
        val raw = sealer.seal(3, PacketKind.POSITION, 9, pos.encode())
        assertNull(other.open(raw))
    }

    @Test fun ephemeralIdRotatesEveryFifteenMinutes() {
        val a = sealer.seal(3, PacketKind.POSITION, 1, pos.encode()).eid
        now += Protocol.SLOT_SECONDS
        val b = sealer.seal(3, PacketKind.POSITION, 1, pos.encode()).eid
        assertFalse("el EID debe cambiar para impedir el rastreo", a.contentEquals(b))
    }

    @Test fun toleratesClockSkewOfOneSlot() {
        val sender = PacketSealer(GroupKeys(key)) { now - Protocol.SLOT_SECONDS + 5 }
        val raw = sender.seal(8, PacketKind.POSITION, 1, pos.encode())
        assertNotNull(sealer.open(raw))
    }

    @Test fun rejectsPacketsFromFarPast() {
        val sender = PacketSealer(GroupKeys(key)) { now - 3 * Protocol.SLOT_SECONDS }
        assertNull(sealer.open(sender.seal(8, PacketKind.POSITION, 1, pos.encode())))
    }

    @Test fun wrongVersionOrSizeIsIgnored() {
        assertNull(RawPacket.decode(ByteArray(10)))
        val bytes = sealer.seal(3, PacketKind.POSITION, 9, pos.encode()).encode()
        bytes[0] = (bytes[0].toInt() and 0x3F or (2 shl 6)).toByte()
        assertNull(RawPacket.decode(bytes))
    }

    @Test fun namePayloadTruncatesWithoutBreakingUtf8() {
        val enc = NamePayload.encode("Gabriel 🎸 Ñandú largo")
        assertEquals(14, enc.size)
        val dec = NamePayload.decode(enc)
        assertTrue(dec.startsWith("Gabriel"))
        assertFalse(dec.contains('�'))
    }

    @Test fun nameTravelsInsidePacket() {
        val raw = sealer.seal(5, PacketKind.NAME, 2, NamePayload.encode("Lucía"))
        assertEquals("Lucía", sealer.open(raw)!!.name)
    }

    @Test fun inviteRoundTrip() {
        val text = Invite.encode("Mad Cool 🎶", key)
        val (name, k) = Invite.decode(text)!!
        assertEquals("Mad Cool 🎶", name)
        assertArrayEquals(key, k)
        assertNull(Invite.decode("hola"))
        assertNull(Invite.decode("FARO1:abc:def"))
    }

    @Test fun fingerprintIsStableAndShort() {
        assertEquals(GroupKeys(key).fingerprint, GroupKeys(key.copyOf()).fingerprint)
        assertEquals(6, GroupKeys(key).fingerprint.length)
        assertNotEquals(GroupKeys(key).fingerprint, GroupKeys(ByteArray(32)).fingerprint)
    }
}
