package com.faro.app.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.faro.app.data.FaroRepository
import com.faro.app.data.MedicalCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class WipeAllTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun borrarTodoVaciaMemoriaYDisco() {
        val repo = FaroRepository.resetForTests().let { FaroRepository.get(app) }
        repo.prefs.onboarded = true
        repo.prefs.nickname = "Ana"
        repo.prefs.geminiKey = "clave-secreta"
        repo.joinGroup("Prueba", ByteArray(32) { 5 })
        repo.sendText(1, "hola")
        repo.addSpot("Tienda", "🛒", 40.0, -3.0)
        repo.fest.setMedical(MedicalCard(name = "Ana", allergies = "nueces", onLockScreen = true))
        repo.fest.recordTrack(40.0, -3.0, 1_800_000_000)
        repo.fest.recordTrack(40.0005, -3.0, 1_800_000_060)
        File(app.filesDir, "photos").mkdirs(); File(app.filesDir, "photos/a.jpg").writeText("x")
        File(app.filesDir, "recordings").mkdirs(); File(app.filesDir, "recordings/r.jsonl").writeText("y")
        File(app.cacheDir, "share").mkdirs(); File(app.cacheDir, "share/s.csv").writeText("z")
        assertTrue(repo.messages.value.isNotEmpty())
        assertTrue(repo.fest.track().isNotEmpty())

        repo.wipeAll(app)

        assertNull(repo.group.value)
        assertTrue(repo.messages.value.isEmpty())
        assertTrue(repo.spots.value.isEmpty())
        assertTrue(repo.friends.value.isEmpty())
        assertEquals(MedicalCard(), repo.fest.medical.value)
        assertTrue(repo.fest.track().isEmpty())
        assertEquals(0.0, repo.fest.walked.value, 0.0)
        assertFalse(repo.prefs.onboarded)
        assertEquals("", repo.prefs.nickname)
        assertEquals("", repo.prefs.geminiKey)
        assertTrue(repo.prefs.messages.isEmpty())
        assertEquals(MedicalCard(), FaroRepository.resetForTests().let { FaroRepository.get(app) }.fest.medical.value)
        assertEquals(0, app.filesDir.listFiles()?.size ?: 0)
        assertEquals(0, app.cacheDir.listFiles()?.size ?: 0)
    }

    @Test fun despuesDeBorrarSePuedeCrearOtroGrupoYEnviar() {
        val repo = FaroRepository.resetForTests().let { FaroRepository.get(app) }
        repo.joinGroup("Uno", ByteArray(32) { 6 })
        repo.wipeAll(app)
        repo.joinGroup("Dos", ByteArray(32) { 7 })
        assertTrue(repo.sendText(1, "otra vez"))
        assertEquals(1, repo.messages.value.size)
    }
}
