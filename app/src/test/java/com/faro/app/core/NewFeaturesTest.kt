package com.faro.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesTest {
    private val now = 1_800_000_000L
    private val sealer = PacketSealer(GroupKeys(ByteArray(32) { 5 })) { now }

    @Test fun textMessageFitsInOnePacket() {
        val raw = sealer.seal(3, PacketKind.TEXT, 10, TextPayload.encode(6, "Barra 3 izq"))
        val (code, free) = TextPayload.decode(sealer.open(raw)!!.payload)
        assertEquals(6, code)
        assertEquals("Barra 3 izq", free)
        assertEquals("Estoy en la barra · Barra 3 izq", QuickPhrases.text(code, free))
    }

    @Test fun freeTextIsTruncatedSafely() {
        val enc = TextPayload.encode(0, "Escenario Norte al lado del árbol")
        val (_, free) = TextPayload.decode(enc)
        assertTrue(free.toByteArray().size <= TextPayload.MAX_FREE_BYTES)
        assertTrue("Escenario Norte al lado del árbol".startsWith(free))
    }

    @Test fun quickPhraseOnlyAndFreeOnly() {
        assertEquals("Voy hacia ti", QuickPhrases.text(2, ""))
        assertEquals("Puerta B", QuickPhrases.text(0, "Puerta B"))
        assertEquals("Puerta B", QuickPhrases.text(250, "Puerta B"))
    }

    @Test fun textDoesNotChangePosition() {
        val book = FriendBook()
        book.apply(sealer.open(sealer.seal(3, PacketKind.POSITION, 1, PositionPayload.of(40.0, -3.0, now, 50, 4f).encode()))!!, Channel.BLE, 0)
        book.apply(sealer.open(sealer.seal(3, PacketKind.TEXT, 2, TextPayload.encode(1, "")))!!, Channel.BLE, 5)
        assertEquals(40.0, book.get(3)!!.lat!!, 1e-9)
        assertEquals(5, book.get(3)!!.heardAtMs)
    }

    @Test fun ackRoundTrip() {
        val (to, seq) = AckPayload.decode(AckPayload.encode(200, 65000))
        assertEquals(200, to); assertEquals(65000, seq)
    }

    @Test fun outboxRepeatsUntilAllAckOrExpiry() {
        val box = Outbox(ttlMs = 1000)
        val p = sealer.seal(3, PacketKind.TEXT, 9, TextPayload.encode(1, ""))
        box.add(p, 9, 0)
        assertEquals(1, box.pending(10, setOf(4, 5)).size)
        assertTrue(box.ack(9, 4))
        assertEquals(1, box.pending(20, setOf(4, 5)).size)
        box.ack(9, 5)
        assertEquals(0, box.pending(30, setOf(4, 5)).size)
        box.add(p, 10, 0)
        assertEquals(0, box.pending(2000, setOf(4)).size)
        assertFalse(box.ack(99, 4))
    }
}

class UwbInfoTest {
    @Test fun roundTrip() {
        val u = UwbInfo(true, true, 0xBEEF, 9, 11, 42, -123456789)
        assertEquals(u, UwbInfo.decode(u.encode()))
    }

    @Test fun exactlyOneController() {
        assertTrue(UwbInfo.iAmController(3, 9))
        assertFalse(UwbInfo.iAmController(9, 3))
    }

    @Test fun sessionKeyIsSharedOnlyWithinGroup() {
        val a = GroupKeys(ByteArray(32) { 1 })
        val b = GroupKeys(ByteArray(32) { 2 })
        assertEquals(8, UwbInfo.sessionKey(a, 77).size)
        assertArrayEquals(UwbInfo.sessionKey(a, 77), UwbInfo.sessionKey(GroupKeys(ByteArray(32) { 1 }), 77))
        assertFalse(UwbInfo.sessionKey(a, 77).contentEquals(UwbInfo.sessionKey(b, 77)))
        assertFalse(UwbInfo.sessionKey(a, 77).contentEquals(UwbInfo.sessionKey(a, 78)))
    }

    @Test fun uwbPacketMarksFriendCapable() {
        val s = PacketSealer(GroupKeys(ByteArray(32) { 1 })) { 1_800_000_000L }
        val book = FriendBook()
        book.apply(s.open(s.seal(8, PacketKind.UWB, 1, UwbInfo(true, false, 1, 9, 10, 2, 5).encode()))!!, Channel.BLE, 0)
        assertTrue(book.get(8)!!.uwbCapable)
        assertFalse(book.get(8)!!.hasFix)
    }
}

class InviteLinkTest {
    private val key = ByteArray(32) { (it * 7).toByte() }

    @Test fun findsInviteInsideWhatsappMessage() {
        val msg = Invite.shareMessage("Mad Cool", key)
        val pasted = "[16/11 12:40] Gabriel: $msg"
        val (name, k) = Invite.find(pasted)!!
        assertEquals("Mad Cool", name)
        assertArrayEquals(key, k)
    }

    @Test fun ignoresTextWithoutInvite() {
        assertNull(Invite.find("Nos vemos en la puerta 3"))
        assertNull(Invite.find("FARO1:abc:short"))
    }
}

class PlanCalibrationTest {
    // Dos puntos del recinto separados ~300 m, el plano girado 90° y a 2 px/m
    private val a = ControlPoint(ImgPoint(100.0, 100.0), GeoPoint(40.4241, -3.6849))
    private val bGeo = GeoPoint(40.4241, -3.6849 + 300 / (111_195.0 * Math.cos(Math.toRadians(40.4241))))

    @Test fun northUpPlanMapsEastToRight() {
        val cal = PlanCalibration(a, ControlPoint(ImgPoint(700.0, 100.0), bGeo))
        val mid = cal.toImage(GeoPoint(40.4241, (a.geo.lon + bGeo.lon) / 2))
        assertEquals(400.0, mid.x, 1.0)
        assertEquals(100.0, mid.y, 1.0)
        // 50 m al norte → 100 px hacia arriba
        val north = cal.toImage(GeoPoint(40.4241 + 50 / 111_195.0, a.geo.lon))
        assertEquals(100.0, north.x, 1.0)
        assertEquals(0.0, north.y, 1.5)
        assertEquals(0.0, cal.northUpDegrees, 0.5)
    }

    @Test fun rotatedPlan() {
        // El este del mundo apunta hacia abajo en el plano (plano girado 90°)
        val cal = PlanCalibration(a, ControlPoint(ImgPoint(100.0, 700.0), bGeo))
        val north = cal.toImage(GeoPoint(40.4241 + 50 / 111_195.0, a.geo.lon))
        assertEquals(200.0, north.x, 1.5)
        assertEquals(100.0, north.y, 1.5)
    }

    @Test fun roundTripImageGeo() {
        val cal = PlanCalibration(a, ControlPoint(ImgPoint(500.0, 420.0), bGeo))
        val g = GeoPoint(40.4250, -3.6830)
        val back = cal.toGeo(cal.toImage(g))
        assertEquals(0.0, Geo.distance(g.lat, g.lon, back.lat, back.lon), 0.05)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPointsTooClose() {
        PlanCalibration(a, ControlPoint(ImgPoint(500.0, 100.0), GeoPoint(40.4241, -3.68489)))
    }
}

class MeshtasticTest {
    @Test fun buildsBroadcastPrivateAppPacket() {
        val payload = ByteArray(25) { it.toByte() }
        val b = Meshtastic.toRadioPacket(payload, packetId = 0x01020304)
        val top = Meshtastic.Pb.fields(b)
        assertEquals(1, top.single().number)
        val mesh = Meshtastic.Pb.fields(top.single().bytes!!)
        assertEquals(0xFFFFFFFFL, mesh.first { it.number == 2 }.varint)
        assertEquals(0x01020304L, mesh.first { it.number == 6 }.varint)
        val data = Meshtastic.Pb.fields(mesh.first { it.number == 4 }.bytes!!)
        assertEquals(256L, data.first { it.number == 1 }.varint)
        assertArrayEquals(payload, data.first { it.number == 2 }.bytes)
    }

    @Test fun knownWireBytesForWantConfig() {
        // campo 3, varint 1  →  0x18 0x01
        assertArrayEquals(byteArrayOf(0x18, 0x01), Meshtastic.wantConfig(1))
        // port 256 se codifica como varint de 2 bytes: 0x80 0x02
        val data = Meshtastic.Pb().varintField(1, 256).bytes()
        assertArrayEquals(byteArrayOf(0x08, 0x80.toByte(), 0x02), data)
    }

    @Test fun parsesIncomingFromRadio() {
        val payload = ByteArray(25) { 9 }
        val data = Meshtastic.Pb().varintField(1, 256).bytesField(2, payload).bytes()
        val mesh = Meshtastic.Pb().fixed32Field(1, 0xA1B2C3D4).fixed32Field(2, Meshtastic.BROADCAST)
            .bytesField(4, data).varintField(12, (-90L) and 0xFFFFFFFFL).bytes()
        val from = Meshtastic.Pb().varintField(1, 5).bytesField(2, mesh).bytes()
        val r = Meshtastic.parseFromRadio(from)!!
        assertEquals(0xA1B2C3D4, r.from)
        assertArrayEquals(payload, r.payload)
    }

    @Test fun ignoresOtherPortsAndGarbage() {
        val data = Meshtastic.Pb().varintField(1, 1).bytesField(2, "hola".toByteArray()).bytes() // TEXT_MESSAGE_APP
        val mesh = Meshtastic.Pb().bytesField(4, data).bytes()
        assertNull(Meshtastic.parseFromRadio(Meshtastic.Pb().bytesField(2, mesh).bytes()))
        assertNull(Meshtastic.parseFromRadio(byteArrayOf(0x12, 0x7F, 0x01)))
        assertTrue(Meshtastic.isConfigComplete(Meshtastic.Pb().varintField(7, 42).bytes()))
    }

    @Test fun fullRoundTripThroughLoraFraming() {
        val s = PacketSealer(GroupKeys(ByteArray(32) { 3 })) { 1_800_000_000L }
        val raw = s.seal(4, PacketKind.TEXT, 7, TextPayload.encode(4, ""))
        val toRadio = Meshtastic.toRadioPacket(raw.encode(), 1)
        // El nodo receptor entrega el mismo MeshPacket dentro de un FromRadio(campo 2)
        val mesh = Meshtastic.Pb.fields(toRadio).single().bytes!!
        val fromRadio = Meshtastic.Pb().bytesField(2, mesh).bytes()
        val got = RawPacket.decode(Meshtastic.parseFromRadio(fromRadio)!!.payload)
        assertNotNull(s.open(got!!))
    }

    @Test fun dutyCycleRespectsEuLimit() {
        val d = DutyCycleLimiter(maxPerHour = 30, minGapMs = 20_000)
        var ok = 0
        var t = 0L
        repeat(100) { if (d.tryAcquire(t)) ok++; t += 5_000 }   // 500 s intentando cada 5 s
        assertEquals(500 / 20, ok)                               // limitado por el hueco mínimo
        val d2 = DutyCycleLimiter(maxPerHour = 30, minGapMs = 0)
        var ok2 = 0
        repeat(100) { if (d2.tryAcquire(it * 1000L)) ok2++ }
        assertEquals(30, ok2)
        assertTrue(d2.tryAcquire(3_700_000))
    }
}
