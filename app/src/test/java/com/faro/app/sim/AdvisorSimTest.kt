package com.faro.app.sim

import com.faro.app.sim.FestivalSim.Hw
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Datos del asesor de compras: cuánto mejora cada compra en el simulador (misma gente,
 * mismos festivales, mismo azar: solo cambia el aparato). Las cifras que enseña la app en
 * "¿Qué comprar?" salen de aquí (Advisor.kt): si cambian, hay que actualizarlas.
 */
class AdvisorSimTest {
    @Test fun whatEachPurchaseIsWorth() {
        val base = FestivalSim.V31
        val options = listOf(
            base.copy(name = "nada (gama media)"),
            base.copy(name = "+ palo selfie", hw = setOf(Hw.SELFIE)),
            base.copy(name = "+ GNSS externo ×2", hw = setOf(Hw.EXT_GNSS)),
            base.copy(name = "+ nodos LoRa ×2", hw = setOf(Hw.LORA)),
            base.copy(name = "+ móviles gama alta ×2", phones = FestivalSim.FLAGSHIP),
            base.copy(name = "+ selfie + LoRa", hw = setOf(Hw.SELFIE, Hw.LORA)),
        )
        println("=== Asesor de compras: 40 búsquedas por casilla ===")
        val res = HashMap<Pair<String, String>, FestivalSim.Summary>()
        for (sc in listOf(FestivalSim.MAIN_STAGE, FestivalSim.STRUCTURES, FestivalSim.FAR)) {
            for (o in options) {
                val s = FestivalSim.campaign(sc, o, 40, seed0 = 9000)
                res[sc.name to o.name] = s
                println(FestivalSim.line(s))
            }
        }
        // Lo que sí o sí debe cumplirse: la LoRa ayuda cuando no hay cobertura
        val far = FestivalSim.FAR.name
        assertTrue(res[far to "+ nodos LoRa ×2"]!!.medianS <= res[far to "nada (gama media)"]!!.medianS)
    }
}
