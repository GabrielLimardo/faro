package com.faro.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearExtrasTest {
    @Test fun rangingNegotiationIsFragmentedAndReassembled() {
        val msg = ByteArray(97) { (it * 7 + 3).toByte() }
        val frags = Near.oobFragments(target = 42, msgId = 5, data = msg)
        assertEquals(10, frags.size)
        assertTrue(frags.all { it.size == Protocol.PAYLOAD_SIZE && Near.isNear(it) && Near.type(it) == Near.OOB })
        val asm = Near.OobAssembler()
        var out: ByteArray? = null
        frags.shuffled(java.util.Random(1)).forEach { f -> Near.readOob(Near.data(f)).also { assertEquals(42, it.target) }.let { out = asm.add(it) ?: out } }
        assertArrayEquals(msg, out)
        // Demasiado largo para 15 trozos: se rechaza en vez de mandar basura
        assertTrue(runCatching { Near.oobFragments(1, 1, ByteArray(200)) }.isFailure)
    }

    @Test fun capsAndLightRequestRoundTrip() {
        val c = Near.caps(Near.CAP_RANGING or Near.CAP_LIGHT)
        assertEquals(Near.CAPS, Near.type(c))
        assertEquals(3, Near.readCaps(Near.data(c)))
        val l = Near.lightReq(200)
        assertEquals(200, Near.readLightReq(Near.data(l)))
        val r = Near.range(Near.Range(9, Near.Tech.CS, 3.21, 0.3))
        assertEquals(Near.Tech.CS, Near.readRange(Near.data(r))!!.tech)
    }

    @Test fun pairCalibrationLearnsTheRealOffsets() {
        val cal = PairCalibration()
        val rnd = java.util.Random(2)
        // Esta pareja de móviles marca 8 dB menos de lo "normal" y su RTT sale 1,4 m largo
        repeat(20) { k ->
            cal.onRssi(-59.0 - 8 - 22 * kotlin.math.log10(0.8) + 3 * rnd.nextGaussian() - (if (rnd.nextDouble() < 0.3) 8 else 0), k * 300L)
            cal.onRtt(0.8 + 1.4 + 0.8 * rnd.nextGaussian(), k * 300L)
        }
        assertTrue(cal.calibrateAt(0.8, 6_000))
        assertEquals(-67.0, cal.txAt1m, 3.0)
        assertEquals(1.4, cal.rttBias, 0.6)
        assertEquals(0.8, cal.correctRtt(2.2), 0.6)
        val back = PairCalibration.decode(cal.encode())!!
        assertEquals(cal.txAt1m, back.txAt1m, 0.01); assertTrue(back.rssiCalibrated || back.rssiSamples == 1)
        assertNull(PairCalibration.decode("basura"))
    }
}
