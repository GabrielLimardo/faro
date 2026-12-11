package com.faro.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.random.Random

class DirectionTest {
    @Test fun tenMetresWithTypicalGpsIsNotReliable() {
        // El caso de la captura: ~10 m, ±5 m cada uno, posición de hace 3 min
        val u = Direction.uncertaintyMeters(5.0, 5.0, 180)
        assertFalse(Direction.reliable(10.0, u))
        assertFalse("ni siquiera con posiciones frescas", Direction.reliable(10.0, Direction.uncertaintyMeters(5.0, 5.0, 0)))
    }

    @Test fun farAwayIsReliable() {
        assertTrue(Direction.reliable(150.0, Direction.uncertaintyMeters(5.0, 8.0, 20)))
    }

    @Test fun staleFriendPositionGrowsUncertainty() {
        assertTrue(Direction.uncertaintyMeters(5.0, 5.0, 300) > Direction.uncertaintyMeters(5.0, 5.0, 10) + 50)
    }

    @Test fun angularError() {
        assertEquals(180.0, Direction.angularErrorDeg(8.0, 10.0), 0.0)
        assertEquals(30.0, Direction.angularErrorDeg(20.0, 10.0), 0.5)
    }

    @Test fun averagingReducesError() {
        val r = Random(1)
        val truthLat = 40.4241; val truthLon = -3.6849
        val samples = (0 until 6).map {
            FixAverager.Sample(truthLat + r.nextDouble(-6.0, 6.0) / 111_195, truthLon + r.nextDouble(-6.0, 6.0) / 85_000, 6.0)
        }
        val avg = FixAverager.average(samples)!!
        val errAvg = Geo.distance(truthLat, truthLon, avg.lat, avg.lon)
        val errSingle = samples.map { Geo.distance(truthLat, truthLon, it.lat, it.lon) }.average()
        assertTrue("media $errAvg < individual $errSingle", errAvg < errSingle)
        assertTrue(avg.accuracy < 6.0)
        assertNull(FixAverager.average(emptyList()))
    }

    @Test fun averagingTrustsPreciseFixesMore() {
        val avg = FixAverager.average(listOf(FixAverager.Sample(40.0, -3.0, 3.0), FixAverager.Sample(40.001, -3.0, 30.0)))!!
        assertTrue(Geo.distance(40.0, -3.0, avg.lat, avg.lon) < 2.0)
    }
}

class BleSweepTest {
    /** Modelo: señal −65 dB de frente, el cuerpo resta hasta 14 dB por detrás, ruido de multitud ±6 dB. */
    private fun simulate(friendBearing: Double, seed: Int, startHeading: Double = 0.0, turns: Double = 1.0): BleSweep.Result? {
        val r = Random(seed)
        val s = BleSweep()
        val steps = 90
        for (i in 0 until steps) {
            val h = (startHeading + i * 360.0 * turns / steps) % 360
            val off = Math.toRadians(Geo.relativeAngle(friendBearing, h))
            val shadow = 7 * (1 - cos(off))          // 0 de frente, 14 dB de espaldas
            val rssi = (-65 - shadow + r.nextDouble(-6.0, 6.0)).toInt()
            s.add(h, rssi)
        }
        return s.result()
    }

    @Test fun findsDirectionDespiteCrowdNoise() {
        var ok = 0
        val trials = 100
        for (seed in 0 until trials) {
            val truth = (seed * 37.0) % 360
            val res = simulate(truth, seed, startHeading = seed * 13.0)
            if (res != null && res.confidenceDb >= BleSweep.MIN_CONFIDENCE_DB && BleSweep.angleDiff(res.bearing, truth) <= 45) ok++
        }
        assertTrue("acierta $ok/$trials (±45°)", ok >= 85)
    }

    @Test fun incompleteTurnGivesNoResult() {
        assertNull(simulate(90.0, 1, turns = 0.4))
    }

    @Test fun flatSignalIsNotConclusive() {
        val s = BleSweep()
        val r = Random(3)
        repeat(120) { s.add(it * 3.0, (-70 + r.nextDouble(-1.0, 1.0)).toInt()) }
        val res = s.result()
        assertNotNull(res)
        assertTrue(res!!.confidenceDb < BleSweep.MIN_CONFIDENCE_DB)
    }

    @Test fun progressCounts() {
        val s = BleSweep()
        s.add(5.0, -60); s.add(10.0, -61); s.add(100.0, -70)
        assertEquals(2, s.coverage)
        assertEquals(3, s.samples)
    }
}
