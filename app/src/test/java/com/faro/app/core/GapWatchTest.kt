package com.faro.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GapWatchTest {
    @Test fun laPrimeraVueltaNuncaEsHueco() {
        assertNull(GapWatch().onTick(1_000_000))
    }

    @Test fun vueltasNormalesNoCuentan() {
        val g = GapWatch()
        g.onTick(0)
        assertNull(g.onTick(500))
        assertNull(g.onTick(1_500))
        assertNull(g.onTick(6_500)) // justo 5 s: aún no es hueco
        assertEquals(0, g.count)
    }

    @Test fun masDeCincoSegundosEsHuecoYSeCuenta() {
        val g = GapWatch()
        g.onTick(0)
        assertEquals(7_000L, g.onTick(7_000))
        assertEquals(1, g.count)
        assertEquals(7_000L, g.lastGapMs)
        assertNull(g.onTick(7_800))
        assertEquals(60_000L, g.onTick(67_800))
        assertEquals(2, g.count)
    }

    @Test fun resetEvitaHuecosFalsosAlReiniciarElBucle() {
        val g = GapWatch()
        g.onTick(0)
        g.reset()
        assertNull(g.onTick(600_000))
    }
}
