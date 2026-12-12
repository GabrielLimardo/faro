package com.faro.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoTest {
    @Test fun distanceMadridBarcelona() {
        // Puerta del Sol → Plaça de Catalunya ≈ 505 km
        val d = Geo.distance(40.4169, -3.7035, 41.3870, 2.1700)
        assertEquals(505_000.0, d, 3_000.0)
    }

    @Test fun shortDistanceIsAccurate() {
        // 0.0001° de latitud ≈ 11.1 m
        assertEquals(11.1, Geo.distance(40.0, -3.0, 40.0001, -3.0), 0.1)
    }

    @Test fun bearingCardinalPoints() {
        assertEquals(0.0, Geo.bearing(40.0, -3.0, 40.01, -3.0), 0.1)
        assertEquals(90.0, Geo.bearing(40.0, -3.0, 40.0, -2.99), 0.1)
        assertEquals(180.0, Geo.bearing(40.0, -3.0, 39.99, -3.0), 0.1)
        assertEquals(270.0, Geo.bearing(40.0, -3.0, 40.0, -3.01), 0.1)
    }

    @Test fun relativeAngleWrapsAround() {
        assertEquals(20.0, Geo.relativeAngle(10.0, 350.0), 1e-9)
        assertEquals(-20.0, Geo.relativeAngle(350.0, 10.0), 1e-9)
        assertEquals(-180.0, Geo.relativeAngle(180.0, 0.0), 1e-9)
    }

    @Test fun smoothAngleTakesShortWay() {
        val s = Geo.smoothAngle(350.0, 10.0, 0.5)
        assertEquals(0.0, if (s > 180) s - 360 else s, 1e-9)
    }

    @Test fun formatting() {
        assertEquals("85 m", Geo.formatDistance(85.4))
        assertEquals("1.2 km", Geo.formatDistance(1234.0).replace(',', '.'))
        assertEquals("ahora", Geo.formatAge(3))
        assertEquals("hace 2 min", Geo.formatAge(130))
    }
}

class RssiTest {
    @Test fun strongerSignalMeansCloser() {
        val t = RssiTracker()
        assertTrue(t.distanceFor(-55.0) < t.distanceFor(-75.0))
        assertTrue(t.distanceFor(-75.0) < t.distanceFor(-90.0))
    }

    @Test fun kalmanFilterSmoothsNoise() {
        val t = RssiTracker()
        val noisy = listOf(-70, -62, -78, -66, -74, -69, -71, -60, -80, -70)
        noisy.forEachIndexed { i, r -> t.add(r, i * 1000L) }
        assertEquals(-70.0, t.smoothedRssi, 4.0)
    }

    @Test fun warmthGrowsWhenApproaching() {
        val t = RssiTracker()
        var ms = 0L
        repeat(5) { t.add(-90, ms); ms += 1000 }
        val far = t.warmth()
        repeat(15) { t.add(-50, ms); ms += 1000 }
        assertTrue(t.warmth() > far)
    }

    @Test fun staleReadingsReset() {
        val t = RssiTracker()
        t.add(-90, 0)
        t.add(-50, 60_000)
        assertEquals(-50.0, t.smoothedRssi, 1e-9)
    }
}

class PolicyTest {
    @Test fun restModeSavesBattery() {
        val p = PowerPolicy.plan(Mode.REST, 80, false, 25f, stationary = true)
        assertFalse(p.highAccuracy)
        assertTrue(p.locationIntervalMs >= 5 * 60_000)
        assertTrue(p.bleScanDutyOffMs > p.bleScanDutyOnMs)
        assertFalse(p.smsAllowed)
    }

    @Test fun searchModeIsIntensive() {
        val p = PowerPolicy.plan(Mode.SEARCH, 80, false, 25f, stationary = false)
        assertTrue(p.highAccuracy)
        assertTrue(p.bleScanLowLatency)
        assertTrue(p.locationIntervalMs <= 5_000)
    }

    @Test fun lowBatteryOrHeatThrottlesSearch() {
        val normal = PowerPolicy.plan(Mode.SEARCH, 80, false, 25f, false)
        val low = PowerPolicy.plan(Mode.SEARCH, 12, false, 25f, false)
        val hot = PowerPolicy.plan(Mode.SEARCH, 80, false, 45f, false)
        assertTrue(low.locationIntervalMs > normal.locationIntervalMs)
        assertTrue(hot.locationIntervalMs > normal.locationIntervalMs)
        assertFalse(low.bleScanLowLatency)
    }

    @Test fun criticalBatteryFallsBackToRestButAllowsSms() {
        val p = PowerPolicy.plan(Mode.SEARCH, 4, false, 25f, false)
        assertFalse(p.highAccuracy)
        assertTrue(p.smsAllowed)
    }

    @Test fun chargingIsNeverCritical() {
        assertTrue(PowerPolicy.plan(Mode.SEARCH, 3, true, 25f, false).highAccuracy)
    }

    @Test fun smsOnlyAfterSilenceAndRateLimited() {
        val plan = PowerPolicy.plan(Mode.SEARCH, 80, false, 25f, false)
        val now = 10_000_000L
        assertFalse(PowerPolicy.shouldSendSms(plan, now, lastHeardAnyChannelMs = now - 30_000, lastSmsMs = 0))
        assertTrue(PowerPolicy.shouldSendSms(plan, now, lastHeardAnyChannelMs = now - 4 * 60_000, lastSmsMs = 0))
        assertFalse(PowerPolicy.shouldSendSms(plan, now, now - 4 * 60_000, lastSmsMs = now - 60_000))
        val rest = PowerPolicy.plan(Mode.REST, 80, false, 25f, false)
        assertFalse(PowerPolicy.shouldSendSms(rest, now, 0, 0))
    }
}

class MeshTest {
    private val sealer = PacketSealer(GroupKeys(ByteArray(32) { 1 })) { 1_800_000_000L }
    private fun pkt(seq: Int, ttl: Int = 4) =
        sealer.seal(2, PacketKind.POSITION, seq, PositionPayload.of(1.0, 1.0, 1_800_000_000L, 50, 5f).encode(), ttl)

    @Test fun duplicatesAreDetectedEvenWithDifferentTtl() {
        val m = MeshRelay()
        assertTrue(m.markSeen(pkt(1, 4), 0))
        assertFalse(m.markSeen(pkt(1, 2), 1))
        assertTrue(m.markSeen(pkt(2, 4), 2))
    }

    @Test fun relayDecrementsTtlAndDropsExpired() {
        val m = MeshRelay()
        assertTrue(m.offer(pkt(1, 3), 0))
        assertEquals(2, m.poll()!!.ttl)
        assertFalse(m.offer(pkt(2, 0), 0))
        assertNull(m.poll())
    }

    @Test fun relayIsRateLimited() {
        val m = MeshRelay(maxRelaysPerMinute = 5, maxQueue = 100)
        repeat(10) { m.offer(pkt(it), 1000) }
        assertEquals(5, m.pending())
        assertTrue(m.offer(pkt(99), 70_000))
    }

    @Test fun queueKeepsNewest() {
        val m = MeshRelay(maxQueue = 2, maxRelaysPerMinute = 100)
        m.offer(pkt(1), 0); m.offer(pkt(2), 0); m.offer(pkt(3), 0)
        assertEquals(2, m.poll()!!.seq)
        assertEquals(3, m.poll()!!.seq)
    }

    @Test fun dedupCacheIsBounded() {
        val m = MeshRelay(capacity = 10)
        repeat(50) { m.markSeen(pkt(it), it.toLong()) }
        assertTrue("el más antiguo ya se olvidó", m.markSeen(pkt(0), 100))
    }
}

class CodecTest {
    private val sealer = PacketSealer(GroupKeys(ByteArray(32) { 3 })) { 1_800_000_000L }
    private val raw = sealer.seal(9, PacketKind.LAST, 77, PositionPayload.of(40.0, -3.0, 1_800_000_000L, 4, 12f).encode())

    @Test fun smsRoundTripAndFitsInOneSms() {
        val body = SmsCodec.encode(raw)
        assertTrue(body.length <= 70)
        assertEquals(raw, SmsCodec.decode("Mensaje: $body\n"))
        assertNull(SmsCodec.decode("hola qué tal"))
        assertNull(SmsCodec.decode("FARO:###"))
    }

    @Test fun relayRequestAndResponse() {
        val room = ByteArray(8) { 5 }
        val req = RelayCodec.request(room, listOf(raw, raw))
        assertEquals('F'.code.toByte(), req[0])
        assertEquals(2, req[9].toInt())
        // Relleno: la petición mide siempre FULL_REQUEST (la respuesta nunca supera la petición) y el relleno son ceros
        assertEquals(RelayCodec.FULL_REQUEST, req.size)
        assertTrue(req.copyOfRange(10 + 2 * 25, req.size).all { it == 0.toByte() })
        assertEquals(RelayCodec.FULL_REQUEST, RelayCodec.request(room, emptyList()).size)
        assertEquals(0, RelayCodec.request(room, emptyList())[9].toInt())
        assertEquals(RelayCodec.FULL_REQUEST, RelayCodec.request(room, List(20) { raw }).size)
        // Relleno: la petición mide siempre FULL_REQUEST (respuesta <= petición) y el relleno son ceros
        assertEquals(RelayCodec.FULL_REQUEST, req.size)
        assertTrue(req.copyOfRange(10 + 2 * 25, req.size).all { it == 0.toByte() })
        assertEquals(RelayCodec.FULL_REQUEST, RelayCodec.request(room, emptyList()).size)
        assertEquals(0, RelayCodec.request(room, emptyList())[9].toInt())
        assertEquals(RelayCodec.FULL_REQUEST, RelayCodec.request(room, List(20) { raw }).size)
        val resp = byteArrayOf('f'.code.toByte(), 2) + raw.encode() + raw.encode()
        assertEquals(listOf(raw, raw), RelayCodec.parseResponse(resp))
        assertTrue(RelayCodec.parseResponse(byteArrayOf(1, 2, 3)).isEmpty())
        assertEquals(1, RelayCodec.parseResponse(resp.copyOf(2 + 25 + 10)).size)
    }
}

class FriendBookTest {
    private val now = 1_800_000_000L
    private val sealer = PacketSealer(GroupKeys(ByteArray(32) { 4 })) { now }
    private fun open(kind: PacketKind, epoch: Long, seq: Int = 1, lat: Double = 40.0) =
        sealer.open(sealer.seal(6, kind, seq, PositionPayload.of(lat, -3.0, epoch, 70, 5f).encode()))!!

    @Test fun keepsNewestPositionOnly() {
        val b = FriendBook()
        b.apply(open(PacketKind.POSITION, now, lat = 41.0), Channel.BLE, 0)
        b.apply(open(PacketKind.POSITION, now - 100, lat = 39.0), Channel.MESH, 1)
        assertEquals(41.0, b.get(6)!!.lat!!, 1e-6)
    }

    @Test fun searchingFlagAndFound() {
        val b = FriendBook()
        b.apply(open(PacketKind.SEARCHING, now), Channel.RELAY, 0)
        assertTrue(b.get(6)!!.searchingMe)
        b.apply(open(PacketKind.FOUND, now + 1, 2), Channel.RELAY, 1)
        assertFalse(b.get(6)!!.searchingMe)
    }

    @Test fun lastPositionFlag() {
        val b = FriendBook()
        b.apply(open(PacketKind.LAST, now), Channel.SMS, 0)
        assertTrue(b.get(6)!!.lastBeforeDying)
        assertEquals(Channel.SMS, b.get(6)!!.channel)
    }

    @Test fun nameUpdates() {
        val b = FriendBook()
        val p = sealer.open(sealer.seal(6, PacketKind.NAME, 3, NamePayload.encode("Ana")))!!
        b.apply(p, Channel.BLE, 0)
        assertEquals("Ana", b.get(6)!!.name)
        assertFalse(b.get(6)!!.hasFix)
    }

    @Test fun rssiOnlyFromDirectBluetooth() {
        val b = FriendBook()
        val t = RssiTracker()
        b.apply(open(PacketKind.POSITION, now), Channel.MESH, 0, rssi = -50, rssiTracker = t)
        assertNull(b.get(6)!!.bleDistanceM)
        b.apply(open(PacketKind.POSITION, now, 2), Channel.BLE, 1, rssi = -60, rssiTracker = t)
        assertNotNull(b.get(6)!!.bleDistanceM)
    }
}
