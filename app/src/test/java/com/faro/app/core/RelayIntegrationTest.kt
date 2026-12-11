package com.faro.app.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.DatagramSocket

/**
 * Prueba de extremo a extremo: dos "móviles" (dos PacketSealer con la misma clave)
 * se encuentran a través del servidor de relevo real en Python, por UDP.
 * Se omite si no hay python3 en la máquina.
 */
class RelayIntegrationTest {
    private var server: Process? = null
    private var port = 0

    @Before fun startServer() {
        val script = listOf(File("../relay/faro_relay.py"), File("relay/faro_relay.py")).firstOrNull { it.exists() }
        assumeTrue("falta relay/faro_relay.py", script != null)
        port = DatagramSocket().use { it.localPort }
        server = runCatching {
            ProcessBuilder("python3", script!!.absolutePath, "--host", "127.0.0.1", "--port", port.toString())
                .redirectErrorStream(true).start()
        }.getOrNull()
        assumeTrue("python3 no disponible", server != null)
        Thread.sleep(700)
        assumeTrue("el servidor no arrancó", server!!.isAlive)
    }

    @After fun stop() { server?.destroy() }

    @Test fun twoPhonesFindEachOtherThroughRelay() {
        val key = Crypto.randomBytes(32)
        val keys = GroupKeys(key)
        val now = System.currentTimeMillis() / 1000
        val ana = PacketSealer(keys)
        val luis = PacketSealer(keys)
        val anaPkt = ana.seal(10, PacketKind.SEARCHING, 1, PositionPayload.of(40.4241, -3.6849, now, 64, 5f).encode())
        val luisPkt = luis.seal(20, PacketKind.POSITION, 1, PositionPayload.of(40.4250, -3.6860, now, 80, 7f).encode())

        val first = RelayTransport.exchange("127.0.0.1", port, keys.roomToken, listOf(anaPkt)).getOrThrow()
        assertTrue(first.isEmpty())
        val second = RelayTransport.exchange("127.0.0.1", port, keys.roomToken, listOf(luisPkt)).getOrThrow()
        assertEquals(1, second.size)

        val opened = luis.open(second[0])
        assertNotNull(opened)
        assertEquals(10, opened!!.memberId)
        assertEquals(PacketKind.SEARCHING, opened.kind)
        val d = Geo.distance(40.4250, -3.6860, opened.position!!.lat, opened.position!!.lon)
        assertEquals(138.0, d, 5.0)

        val back = RelayTransport.exchange("127.0.0.1", port, keys.roomToken, emptyList()).getOrThrow()
        assertEquals(2, back.size)
    }

    @Test fun otherGroupSeesNothing() {
        val a = GroupKeys(Crypto.randomBytes(32))
        val b = GroupKeys(Crypto.randomBytes(32))
        val p = PacketSealer(a).seal(1, PacketKind.POSITION, 1, PositionPayload.of(1.0, 1.0, 0, 1, 1f).encode())
        RelayTransport.exchange("127.0.0.1", port, a.roomToken, listOf(p)).getOrThrow()
        assertTrue(RelayTransport.exchange("127.0.0.1", port, b.roomToken, emptyList()).getOrThrow().isEmpty())
    }

    @Test fun unreachableServerFailsFast() {
        val dead = DatagramSocket().use { it.localPort }
        val r = RelayTransport.exchange("127.0.0.1", dead, ByteArray(8), emptyList(), attempts = 1, timeoutMs = 300)
        assertTrue(r.isFailure)
    }
}
