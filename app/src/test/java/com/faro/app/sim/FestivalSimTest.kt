package com.faro.app.sim

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Banco de pruebas: tiempo hasta encontrarse en cuatro zonas de festival, comparando la
 * app antigua (solo GPS), la 3.0 y la 3.1, y quitando una señal cada vez (ablación).
 * Imprime una tabla; las aserciones solo exigen lo que debe cumplirse sí o sí.
 */
class FestivalSimTest {
    private val n = 30

    @Test fun versionsCompared() {
        println("=== Simulador de festival: %d búsquedas por casilla, máx. 300 s ===".format(n))
        val table = FestivalSim.ALL.map { sc ->
            listOf(FestivalSim.V1, FestivalSim.V30, FestivalSim.V31, FestivalSim.V31_TOP).map { cfg ->
                FestivalSim.campaign(sc, cfg, n).also { println(FestivalSim.line(it)) }
            }
        }
        for (row in table) {
            val (v1, v30, v31, _) = row
            // La 3.1 nunca debe ser peor que la app antigua, y en conjunto debe mejorarla
            assertTrue("${v1.sc.name}: 3.1 ${v31.foundPct}% vs 1.x ${v1.foundPct}%", v31.foundPct >= v1.foundPct - 8)
            assertTrue("${v1.sc.name}: 3.1 ${v31.medianS}s vs 3.0 ${v30.medianS}s", v31.medianS <= v30.medianS + 15)
        }
        val v1Total = table.sumOf { it[0].runs.count { r -> r.found } }
        val v31Total = table.sumOf { it[2].runs.count { r -> r.found } }
        assertTrue("total 3.1 $v31Total vs 1.x $v1Total", v31Total > v1Total)
    }

    @Test fun ablationOnTypicalPhones() {
        println("=== Ablación (3.1 gama media): qué aporta cada señal ===")
        val base = FestivalSim.V31
        val variants = listOf(
            base,
            base.copy(name = "sin baliza de luz", light = false),
            base.copy(name = "sin GNSS diferencial", gnss = false),
            base.copy(name = "sin suavizado GNSS", smoothing = false),
            base.copy(name = "sin calibrar pareja", pairCal = false),
            base.copy(name = "sin sonido", sound = false),
            base.copy(name = "sin pasos", steps = false),
        )
        for (sc in listOf(FestivalSim.OPEN_FIELD, FestivalSim.MAIN_STAGE, FestivalSim.STRUCTURES)) {
            variants.forEach { println(FestivalSim.line(FestivalSim.campaign(sc, it, 30, seed0 = 5000))) }
        }
    }

    @Test fun ablationOnFlagships() {
        println("=== Ablación (3.1 gama alta): mejoras de precisión ===")
        val base = FestivalSim.V31_TOP
        val variants = listOf(
            base,
            base.copy(name = "sin GNSS diferencial", gnss = false),
            base.copy(name = "sin suavizado ni L5", smoothing = false),
            base.copy(name = "sin Channel Sounding", rangingModule = false),
            base.copy(name = "sin calibrar pareja", pairCal = false),
            base.copy(name = "sin baliza de luz", light = false),
        )
        for (sc in listOf(FestivalSim.MAIN_STAGE, FestivalSim.STRUCTURES)) {
            variants.forEach { println(FestivalSim.line(FestivalSim.campaign(sc, it, 30, seed0 = 7000))) }
        }
    }
}
