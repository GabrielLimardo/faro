package com.faro.app.core

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * Un único intercambio UDP (petición rellenada a 510 bytes, ver RelayCodec) con el servidor de relevo: envía los míos y
 * recibe los del grupo en la misma ventana de radio. Funciona con media barra de
 * cobertura, donde una petición HTTPS con TLS ni siquiera llegaría a negociar.
 * Bloqueante: llamar desde un hilo de E/S.
 */
object RelayTransport {
    fun exchange(
        host: String, port: Int, room: ByteArray, mine: List<RawPacket>,
        attempts: Int = 2, timeoutMs: Int = 2500,
    ): Result<List<RawPacket>> = runCatching {
        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            val req = RelayCodec.request(room, mine)
            val addr = InetSocketAddress(host, port)
            val buf = ByteArray(2 + 20 * Protocol.SIZE)
            var lastError: Exception = IllegalStateException("Sin respuesta")
            repeat(attempts) {
                try {
                    socket.send(DatagramPacket(req, req.size, addr))
                    val resp = DatagramPacket(buf, buf.size)
                    socket.receive(resp)
                    return@runCatching RelayCodec.parseResponse(buf, resp.length)
                } catch (e: SocketTimeoutException) {
                    lastError = e
                }
            }
            throw lastError
        }
    }
}
