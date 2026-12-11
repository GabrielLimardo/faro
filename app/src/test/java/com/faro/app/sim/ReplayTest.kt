package com.faro.app.sim

import com.faro.app.core.Advisor
import com.faro.app.data.Recording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * El modo registro graba lo necesario para reproducir la búsqueda EXACTAMENTE: se graba una
 * búsqueda del simulador (con todo: GNSS en bytes, sonido, RTT, UWB, luz, calibración…) y al
 * reproducirla en un filtro nuevo las estimaciones salen idénticas.
 * Además, si hay grabaciones reales en app/src/test/resources/recordings/, las reproduce y
 * compara con las marcas de distancia real.
 */
class ReplayTest {
    @Test fun recordingReplaysIdentically() {
        for ((sc, cfg) in listOf(FestivalSim.MAIN_STAGE to FestivalSim.V31_TOP, FestivalSim.STRUCTURES to FestivalSim.V31)) {
            val lines = ArrayList<String>()
            FestivalSim.run(sc, cfg, 4242, record = lines)
            val r = Recording.replay(lines.asSequence(), member = 7)
            assertTrue("pocas líneas ${lines.size}", lines.size > 150)
            assertTrue(r.compare.size > 20)
            r.compare.forEach { (t, p) -> assertEquals("t=$t", p.first!!, p.second!!, 1e-9) }
            val types = lines.map { it.substringAfter("\"ev\":\"").substringBefore('"') }.toSet()
            println("Grabación simulada (${sc.name}, ${cfg.name}): ${lines.size} líneas, ${lines.sumOf { it.length } / 1024} KB, tipos $types — reproducción idéntica")
        }
    }

    @Test fun replayRealRecordingsIfAny() {
        val dir = File("src/test/resources/recordings")
        val files = dir.listFiles { f -> f.name.endsWith(".jsonl") } ?: return
        for (f in files) {
            val r = Recording.replay(f.useLines { it.toList() }.asSequence())
            println("${f.name}: ${r.events} sucesos, ${r.marks.size} marcas reales")
            for ((t, m, dist) in r.marks) {
                val near = r.compare.minByOrNull { kotlin.math.abs(it.first - t) } ?: continue
                println("  marca %.1f m (amigo %d): la app estimaba %s, reproducido %s".format(dist, m, near.second.first?.let { "%.1f".format(it) }, near.second.second?.let { "%.1f".format(it) }))
            }
        }
    }

    @Test fun advisorRanksWhatYouAlreadyHaveLast() {
        val top = Advisor.Phone(uwb = true, rtt = true, aware = true, baro = true, gyro = true, l5 = true, carrier = true)
        val r = Advisor.ranked(top)
        assertEquals("phones", r.last().first.id)
        assertTrue(r.first { it.first.id == "phones" }.second!!.startsWith("Tu móvil ya"))
        val basic = Advisor.ranked(Advisor.Phone(false, false, false, true, true, null, null))
        assertEquals("lora", basic.first().first.id)
        assertTrue(Advisor.ITEMS.all { it.result.far.first in 0..100 })
    }
}
