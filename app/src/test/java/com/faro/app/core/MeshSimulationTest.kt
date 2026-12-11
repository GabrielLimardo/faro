package com.faro.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Simula un festival: Ana y Luis (mismo grupo) están separados por una cadena de
 * desconocidos con Faro, cada uno a alcance Bluetooth solo del siguiente.
 * Los desconocidos no pueden leer nada, pero reenvían hasta agotar el TTL.
 */
class MeshSimulationTest {
    private val now = 1_800_000_000L
    private val group = GroupKeys(ByteArray(32) { 7 })
    private val ana = PacketSealer(group) { now }
    private val luis = PacketSealer(group) { now }

    private fun hops(strangers: Int): OpenedPacket? {
        val strangerKeys = (0 until strangers).map { PacketSealer(GroupKeys(Crypto.randomBytes(32))) { now } }
        val relays = (0 until strangers).map { MeshRelay() }
        var inFlight: RawPacket? = ana.seal(1, PacketKind.SEARCHING, 1, PositionPayload.of(40.0, -3.0, now, 50, 4f).encode())
        for (i in 0 until strangers) {
            val p = inFlight ?: return null
            assertNull("un desconocido no debe poder leerlo", strangerKeys[i].open(p))
            assertTrue(relays[i].markSeen(p, 0))
            relays[i].offer(p, 0)
            inFlight = relays[i].poll()
        }
        return inFlight?.let { luis.open(RawPacket.decode(it.encode())!!) }
    }

    @Test fun reachesThroughThreeStrangers() {
        val got = hops(3)
        assertNotNull(got)
        assertEquals(1, got!!.memberId)
        assertEquals(Protocol.MAX_TTL - 3, got.ttl)
    }

    @Test fun reachesThroughMaxTtlStrangers() {
        assertNotNull(hops(Protocol.MAX_TTL))
    }

    @Test fun stopsAfterTtlExhausted() {
        assertNull("no debe inundar la red indefinidamente", hops(Protocol.MAX_TTL + 1))
    }

    @Test fun echoesAreNotRelayedTwice() {
        val m = MeshRelay()
        val p = ana.seal(1, PacketKind.POSITION, 9, PositionPayload.of(1.0, 1.0, now, 1, 1f).encode())
        assertTrue(m.markSeen(p, 0))
        // El mismo paquete vuelve rebotado por otro móvil con TTL menor
        assertEquals(false, m.markSeen(p.withTtl(1), 10))
    }
}
