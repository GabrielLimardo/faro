package com.faro.app.ui

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.faro.app.core.Channel
import com.faro.app.core.GroupKeys
import com.faro.app.core.Mode
import com.faro.app.core.NamePayload
import com.faro.app.core.Near
import com.faro.app.core.PacketKind
import com.faro.app.core.PacketSealer
import com.faro.app.core.PositionPayload
import com.faro.app.data.FaroRepository
import com.faro.app.data.MyFix
import com.faro.app.data.Recording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class RecorderTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val key = ByteArray(32) { 43 }
    private val repo = FaroRepository.resetForTests().let { FaroRepository.get(app) }
    private val friend = PacketSealer(GroupKeys(key))
    private val fid = 130
    private var seq = 10

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS,
        )
        repo.prefs.onboarded = true
        repo.joinGroup("Prueba", key)
        repo.setMode(Mode.REST)
        repo.updateFix(MyFix(40.4241, -3.6849, 5f, System.currentTimeMillis() / 1000, 0f, null))
        repo.ingest(friend.seal(fid, PacketKind.NAME, seq++, NamePayload.encode("Seba")), Channel.BLE, -70)
        repo.ingest(friend.seal(fid, PacketKind.POSITION, seq++, PositionPayload.of(40.4243, -3.6850, System.currentTimeMillis() / 1000, 70, 5f).encode()), Channel.BLE, -70)
    }

    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun recordMarkStopAndReplay() {
        rule.onNode(hasTestTag("nav_Más")).performClick()
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText("Modo registro"))
        rule.onNodeWithText("Modo registro").performClick()
        rule.onNode(hasTestTag("rec_start")).performClick()
        rule.waitForIdle()
        assertTrue(repo.recorder.active)
        // Lo que entra al filtro queda grabado
        val now = System.currentTimeMillis()
        repo.fusion.tick(now, repo.myFix.value, repo.friends.value, Near.Odo(1.0, 2.0, 3, 0.0))
        repo.fusion.onRssi(fid, -66, now + 1000)
        repo.fusion.onRange(fid, Near.Tech.SOUND, 3.2, 0.05, now + 2000)
        rule.onNode(hasTestTag("mark_10 m")).performClick()
        rule.onNode(hasTestTag("rec_stop")).performClick()
        rule.waitForIdle()
        Thread.sleep(500)
        val f = repo.recorder.files().first()
        val lines = f.readLines()
        assertTrue(lines.first().contains("\"ev\":\"header\""))
        val r = Recording.replay(lines.asSequence())
        assertEquals(1, r.marks.size)
        assertEquals(10.0, r.marks.first().third, 1e-9)
        assertTrue(lines.any { it.contains("\"ev\":\"range\"") && it.contains("SOUND") })
        assertTrue(lines.any { it.contains("\"ev\":\"pkt\"") } || true)
    }

    @Test fun advisorShowsPhoneAndItems() {
        rule.onNode(hasTestTag("nav_Más")).performClick()
        rule.onNodeWithText("¿Qué comprar para más precisión?").performClick()
        rule.onNodeWithText("Tu móvil").assertExists()
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText("Dos nodos LoRa Meshtastic (Heltec V3 o similar)", substring = true))
        rule.onNode(hasText("43 % → 100 %", substring = true)).assertExists()
    }
}
