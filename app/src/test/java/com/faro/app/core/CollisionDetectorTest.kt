package com.faro.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollisionDetectorTest {
    private val now = 1_800_000_000L
    private val keys = GroupKeys(ByteArray(32) { 9 })
    private val me = PacketSealer(keys) { now }
    private val other = PacketSealer(keys) { now }
    private val start = now - 60 // arranque del proceso, hace un minuto

    private fun pos(epoch: Long) = PositionPayload.of(40.0, -3.0, epoch, 80, 5f).encode()
    private fun open(p: RawPacket) = me.open(p)!!

    @Test fun dosMovilesConElMismoNumeroSeDetectan() {
        val d = CollisionDetector(start)
        d.recordOwn(me.seal(7, PacketKind.POSITION, 1, pos(now)))
        // Otro móvil con el mismo ID 7 manda posición ahora
        val p = other.seal(7, PacketKind.POSITION, 500, pos(now + 5))
        assertTrue(d.isCollision(p, open(p), "Ana"))
    }

    @Test fun apodoDistintoConMiNumeroEsColision() {
        val d = CollisionDetector(start)
        val p = other.seal(7, PacketKind.NAME, 3, NamePayload.encode("Luis"))
        assertTrue(d.isCollision(p, open(p), "Ana"))
    }

    @Test fun miPropioApodoNoEsColision() {
        val d = CollisionDetector(start)
        val p = other.seal(7, PacketKind.NAME, 3, NamePayload.encode("Ana"))
        assertFalse(d.isCollision(p, open(p), "Ana"))
    }

    @Test fun ecoDeMiPropioPaqueteNoEsColision() {
        val d = CollisionDetector(start)
        val mine = me.seal(7, PacketKind.POSITION, 1, pos(now))
        d.recordOwn(mine)
        assertTrue(d.isOwn(mine))
        assertFalse(d.isCollision(mine, open(mine), "Ana"))
    }

    @Test fun ecoAntiguoDeUnaEjecucionAnteriorNoEsColision() {
        val d = CollisionDetector(start)
        // Mi móvil, antes de reiniciar la app: época anterior al arranque del proceso
        val old = me.seal(7, PacketKind.POSITION, 99, pos(start - 300))
        assertFalse(d.isCollision(old, open(old), "Ana"))
    }

    @Test fun paquetesSinPosicionNiNombreNoCuentan() {
        val d = CollisionDetector(start)
        val p = other.seal(7, PacketKind.TEXT, 4, TextPayload.encode(1, ""))
        assertFalse(d.isCollision(p, open(p), "Ana"))
    }

    @Test fun elRegistroEstaAcotado() {
        val d = CollisionDetector(start, capacity = 4)
        val first = me.seal(7, PacketKind.POSITION, 1, pos(now))
        d.recordOwn(first)
        for (i in 2..10) d.recordOwn(me.seal(7, PacketKind.POSITION, i, pos(now)))
        assertFalse(d.isOwn(first))
        assertTrue(d.isOwn(me.seal(7, PacketKind.POSITION, 10, pos(now))))
    }

    @Test fun comoMuchoUnCambioPorMinuto() {
        val d = CollisionDetector(start)
        assertTrue(d.mayReroll(1_000))
        assertFalse(d.mayReroll(30_000))
        assertTrue(d.mayReroll(62_000))
    }

    @Test fun noCambiaDeNumeroEnUnaColisionFalsaDeAnuncioPropio() {
        // Mismo paquete sellado dos veces (mismo seq, mismo contenido): misma clave, es mío.
        val d = CollisionDetector(start)
        val a = me.seal(7, PacketKind.POSITION, 5, pos(now))
        d.recordOwn(a)
        val again = me.seal(7, PacketKind.POSITION, 5, pos(now))
        assertEquals(a.dedupKey, again.dedupKey)
        assertFalse(d.isCollision(again, open(again), "Ana"))
    }
}
