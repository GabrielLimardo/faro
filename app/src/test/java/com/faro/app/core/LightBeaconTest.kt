package com.faro.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Escena de festival sintética para la baliza de luz: multitud, estrobo del escenario,
 * pantalla LED al ritmo de la música, móviles grabando, autoexposición que respira,
 * mano que tiembla, gente que tapa la luz y reloj de la cámara irregular.
 */
class LightBeaconTest {
    private val cols = 32; private val rows = 24

    private class Scene(val rnd: Random, val beacon: Pair<Int, Int>?, val contrast: Float, val occlusion: Double, val withStrobe: Boolean = true) {
        val phase = rnd.nextInt(LightCode.PERIOD_MS.toInt()).toLong()
        val crowd = FloatArray(32 * 24) { 0.08f + rnd.nextFloat() * 0.2f }
        val phones = List(6) { rnd.nextInt(32) to rnd.nextInt(10) + 12 }
        var shakeX = 0.0; var shakeY = 0.0
        var occluded = false

        fun frame(tMs: Long): FloatArray {
            shakeX = (shakeX + rnd.nextGaussian() * 0.25).coerceIn(-1.5, 1.5)
            shakeY = (shakeY + rnd.nextGaussian() * 0.25).coerceIn(-1.5, 1.5)
            if (rnd.nextDouble() < 0.08) occluded = rnd.nextDouble() < occlusion   // alguien pasa delante
            val gain = (1 + 0.12 * sin(tMs / 900.0) + 0.03 * rnd.nextGaussian()).toFloat()
            val beat = (tMs / 500) % 2 == 0L
            val out = FloatArray(32 * 24)
            for (y in 0 until 24) for (x in 0 until 32) {
                val sx = kotlin.math.floor(x + shakeX).toInt().coerceIn(0, 31); val sy = kotlin.math.floor(y + shakeY).toInt().coerceIn(0, 23)
                var v = crowd[sy * 32 + sx] + (rnd.nextGaussian() * 0.03).toFloat()
                // Estrobo del escenario: zona grande, 2 Hz, saturado
                if (withStrobe && sx in 2..9 && sy in 0..3 && beat) v = 1f
                // Pantalla LED: cambia al azar con la música
                if (sx in 20..28 && sy in 0..5) v = ((tMs / 250 * 7919 + sx * 31) % 97 / 97f) * 0.8f + 0.1f
                // Móviles grabando: puntos fijos o con destellos al azar
                phones.forEachIndexed { i, (px, py) -> if (px == sx && py == sy) v = if (i % 2 == 0) 0.7f else if (rnd.nextDouble() < 0.5) 0.9f else 0.2f }
                if (beacon != null && sx == beacon.first && sy == beacon.second && !occluded && LightCode.isOn(tMs + phase)) v += contrast
                out[y * 32 + x] = min(1f, max(0f, v * gain))
            }
            return out
        }
    }

    var lastDet: LightDetector? = null
    private fun run(scene: Scene, seconds: Double = 12.0): LightDetector.Detection? {
        val det = LightDetector(cols, rows).also { lastDet = it }
        var t = 0L
        while (t < seconds * 1000) {
            val fr = scene.frame(t)
            // El giroscopio da el giro con algo de error (±0,25 bloques ≈ ±0,5°)
            det.addFrame(t, fr, scene.shakeX + scene.rnd.nextGaussian() * 0.25, scene.shakeY + scene.rnd.nextGaussian() * 0.25)
            t += 66 + scene.rnd.nextInt(17) - 8   // ~15 fps con irregularidad
        }
        return det.detect()
    }

    @Test fun codeIsAMaximalSequenceAndSafe() {
        assertEquals(15, LightCode.CODE.size)
        assertEquals(8, LightCode.CODE.sum())                 // propiedad de las secuencias m
        // Autocorrelación cíclica de dos niveles: 15 en el pico, −1 en el resto (con ±1)
        val pm = LightCode.CODE.map { 2 * it - 1 }
        for (s in 1 until 15) assertEquals(-1, (0 until 15).sumOf { pm[it] * pm[(it + s) % 15] })
        // Nunca más de 3 destellos por segundo
        val onsets = (1 until 15).count { LightCode.CODE[it] == 1 && LightCode.CODE[it - 1] == 0 } + 1
        assertTrue(onsets / (LightCode.PERIOD_MS / 1000.0) < 3.0)
    }

    private fun campaign(contrast: Float, label: String): Triple<Int, Int, Int> {
        var ok = 0; var wrong = 0; var miss = 0
        repeat(40) { i ->
            val rnd = Random(100L + i)
            val bx = 4 + rnd.nextInt(24); val by = 6 + rnd.nextInt(16)
            val d = run(Scene(rnd, bx to by, contrast = contrast, occlusion = 0.25))
            when {
                d == null -> miss++
                abs(d.x * cols - 0.5 - bx) <= 2 && abs(d.y * rows - 0.5 - by) <= 2 -> ok++
                else -> wrong++
            }
        }
        println("Baliza de luz $label (25 %% del tiempo tapada, estrobo + pantalla LED + móviles, mano temblando): %d/40 encontradas, %d erróneas, %d no vistas".format(ok, wrong, miss))
        return Triple(ok, wrong, miss)
    }

    @Test fun findsTheBeaconInABusyFestivalScene() {
        // Pantalla a pleno brillo a ~10–15 m: contraste alto
        val (ok, wrong, _) = campaign(0.35f, "cerca, contraste 0,35")
        assertTrue("aciertos $ok", ok >= 34)
        assertTrue("erróneas $wrong", wrong <= 1)
        // Lejos (~30 m) o pantalla tapada a medias: contraste bajo. Debe fallar "callándose", no señalando mal
        val (ok2, wrong2, _) = campaign(0.18f, "lejos, contraste 0,18")
        assertTrue("aciertos lejos $ok2", ok2 >= 15)
        assertTrue("erróneas lejos $wrong2", wrong2 <= 2)
    }

    @Test fun noFalseAlarmsWithoutBeacon() {
        var fa = 0
        repeat(40) { i -> if (run(Scene(Random(500L + i), null, 0f, 0.0)) != null) fa++ }
        println("Sin baliza: %d/40 falsas alarmas".format(fa))
        assertTrue(fa <= 1)
    }

    @Test fun angleFromImagePosition() {
        assertEquals(0.0, LightCode.offsetDeg(0.5, 66.0), 1e-9)
        assertEquals(33.0, LightCode.offsetDeg(1.0, 66.0), 1e-6)
        assertEquals(-18.0, LightCode.offsetDeg(0.25, 66.0), 0.1)
    }
}
