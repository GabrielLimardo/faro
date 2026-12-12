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
        // En Windows "python3" suele ser un atajo de la tienda que no ejecuta nada: se prueba también "python".
        server = listOf("python3", "python").firstNotNullOfOrNull { py ->
            runCatching {
                ProcessBuilder(py, script!!.absolutePath, "--host", "127.0.0.1", "--port", port.toString())
                    .redirectErrorStream(true).start()
            }.getOrNull()?.also { Thread.sleep(700) }?.takeIf { it.isAlive }
        }
        assumeTrue("python no disponible o el servidor no arrancó", server != null)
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
        // Sala vacía y n = 0: el servidor responde vacío (no es un error para el cliente)
        val r = RelayTransport.exchange("127.0.0.1", port, b.roomToken, emptyList(), attempts = 1, timeoutMs = 400)
        assertTrue(r.isSuccess)
        assertTrue(r.getOrThrow().isEmpty())
    }

    private fun rawExchange(data: ByteArray, timeoutMs: Int = 400): ByteArray? = DatagramSocket().use { s ->
        s.soTimeout = timeoutMs
        s.send(java.net.DatagramPacket(data, data.size, java.net.InetAddress.getByName("127.0.0.1"), port))
        val buf = ByteArray(1024)
        val resp = java.net.DatagramPacket(buf, buf.size)
        try { s.receive(resp); buf.copyOf(resp.length) } catch (e: java.net.SocketTimeoutException) { null }
    }

    @Test fun serverNeverRepliesWithMoreBytesThanItReceived() {
        val keys = GroupKeys(Crypto.randomBytes(32))
        val sealer = PacketSealer(keys)
        val now = System.currentTimeMillis() / 1000
        val others = (1..10).map { sealer.seal(it, PacketKind.POSITION, 1, PositionPayload.of(1.0, 1.0, now, 50, 5f).encode()) }
        RelayTransport.exchange("127.0.0.1", port, keys.roomToken, others).getOrThrow()
        // Consulta sin relleno (10 bytes): no puede recibir paquetes
        val bare = RelayCodec.request(keys.roomToken, emptyList()).copyOf(10)
        val r1 = rawExchange(bare)
        assertTrue(r1 == null || r1.size <= bare.size)
        // Con el relleno del cliente sí recibe los 10 y la respuesta no supera la petición
        val full = RelayCodec.request(keys.roomToken, emptyList())
        val r2 = rawExchange(full)!!
        assertTrue(r2.size <= full.size)
        assertEquals(10, RelayCodec.parseResponse(r2).size)
    }

    @Test fun perIpRateLimitDropsExcessRequests() {
        val keys = GroupKeys(Crypto.randomBytes(32))
        val p = PacketSealer(keys).seal(1, PacketKind.POSITION, 1, PositionPayload.of(1.0, 1.0, 0, 1, 1f).encode())
        val req = RelayCodec.request(keys.roomToken, listOf(p))
        var replies = 0
        DatagramSocket().use { s ->
            s.soTimeout = 60
            val addr = java.net.InetAddress.getByName("127.0.0.1")
            val buf = ByteArray(1024)
            repeat(80) {
                s.send(java.net.DatagramPacket(req, req.size, addr, port))
                try { s.receive(java.net.DatagramPacket(buf, buf.size)); replies++ } catch (e: java.net.SocketTimeoutException) {}
            }
        }
        assertTrue("respondió a $replies de 80", replies in 55..65)
    }

    @Test fun unreachableServerFailsFast() {
        val dead = DatagramSocket().use { it.localPort }
        val r = RelayTransport.exchange("127.0.0.1", dead, ByteArray(8), emptyList(), attempts = 1, timeoutMs = 300)
        assertTrue(r.isFailure)
    }
}
