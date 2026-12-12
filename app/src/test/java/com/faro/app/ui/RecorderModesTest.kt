package com.faro.app.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.faro.app.data.FaroRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Modo registro: "solo batería" no fuerza los sensores y los huecos/fallos de radio se graban. */
@RunWith(AndroidJUnit4::class)
class RecorderModesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val repo = FaroRepository.resetForTests().let { FaroRepository.get(app) }

    private fun finish(): List<String> {
        repo.recorder.stop()
        Thread.sleep(500)
        return repo.recorder.files().first().readLines()
    }

    @Test fun soloBateriaNoForzaLosSensoresYGrabaElHueco() {
        val rec = repo.recorder
        assertFalse(rec.forcesSensors)
        rec.start(batteryOnly = true)
        assertTrue(rec.active)
        assertFalse("en solo batería no se fuerza la búsqueda", rec.forcesSensors)
        repo.noteTickGap(7_500)
        repo.noteBleError("scan", 2)
        repo.noteBleError("adv", 3)
        val lines = finish()
        assertTrue(lines.first().contains("\"rec_mode\":\"battery\""))
        assertTrue(lines.any { it.contains("\"ev\":\"gap\"") && it.contains("\"ms\":7500") })
        assertTrue(lines.any { it.contains("\"ev\":\"ble_err\"") && it.contains("\"kind\":\"scan\"") && it.contains("\"code\":2") })
        assertTrue(lines.any { it.contains("\"ev\":\"ble_err\"") && it.contains("\"kind\":\"adv\"") && it.contains("\"code\":3") })
        val st = repo.status.value
        assertTrue(st.tickGaps == 1 && st.lastGapMs == 7_500L && st.bleScanErrors == 1 && st.bleAdvErrors == 1 && st.bleLastErrorCode == 3)
    }

    @Test fun elModoCompletoSiForzaLosSensores() {
        val rec = repo.recorder
        rec.start()
        assertTrue(rec.forcesSensors)
        val lines = finish()
        assertTrue(lines.first().contains("\"rec_mode\":\"full\""))
        assertFalse(rec.forcesSensors)
    }
}
