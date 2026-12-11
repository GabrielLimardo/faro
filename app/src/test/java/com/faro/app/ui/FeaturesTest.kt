package com.faro.app.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.faro.app.core.AckPayload
import com.faro.app.core.Channel
import com.faro.app.core.GroupKeys
import com.faro.app.core.Invite
import com.faro.app.core.Mode
import com.faro.app.core.NamePayload
import com.faro.app.core.PacketKind
import com.faro.app.core.PacketSealer
import com.faro.app.core.PositionPayload
import com.faro.app.core.TextPayload
import com.faro.app.core.UwbInfo
import com.faro.app.data.FaroRepository
import com.faro.app.data.MyFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class FeaturesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val key = ByteArray(32) { 31 }
    private val repo = FaroRepository.resetForTests().let { FaroRepository.get(app) }
    private val friend = PacketSealer(GroupKeys(key))
    private val friendId = 99

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        repo.prefs.onboarded = true
        repo.prefs.nickname = "Gabriel"
        repo.prefs.messages = emptyList()
        repo.joinGroup("Festi", key)
        repo.setMode(Mode.REST)
        repo.updateFix(MyFix(40.4241, -3.6849, 5f, System.currentTimeMillis() / 1000, 0f, null))
        val now = System.currentTimeMillis() / 1000
        repo.ingest(friend.seal(friendId, PacketKind.NAME, 1, NamePayload.encode("Lucía")), Channel.BLE, -70)
        repo.ingest(friend.seal(friendId, PacketKind.POSITION, 2, PositionPayload.of(40.4243, -3.6850, now, 70, 5f).encode()), Channel.BLE, -60)
    }

    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun receivingAMessageShowsItAndQueuesAck() {
        repo.ingest(friend.seal(friendId, PacketKind.TEXT, 10, TextPayload.encode(6, "Barra 3")), Channel.LORA)
        rule.waitForIdle()
        rule.onNodeWithText("Lucía: Estoy en la barra · Barra 3", substring = true).assertIsDisplayed()
        val ack = repo.pendingOutgoing(System.currentTimeMillis()).map { friend.open(it) }.firstOrNull { it?.kind == PacketKind.ACK }
        assertNotNull("debe confirmar la recepción", ack)
        assertEquals(friendId to 10, AckPayload.decode(ack!!.payload))
        // Un duplicado (llega también por otro canal) no se muestra dos veces
        repo.ingest(friend.seal(friendId, PacketKind.TEXT, 10, TextPayload.encode(6, "Barra 3")), Channel.AWARE)
        assertEquals(1, repo.messages.value.count { it.fromMember == friendId })
    }

    @Test fun sendingAMessageRepeatsUntilAcked() {
        rule.onNode(hasTestTag("nav_Mensajes")).performClick()
        rule.onNodeWithText("Voy hacia ti").performClick()
        rule.onNodeWithText("Enviar").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("enviando", substring = true).assertIsDisplayed()
        val mine = repo.messages.value.last()
        assertTrue(mine.mine)
        assertTrue(repo.pendingOutgoing(System.currentTimeMillis()).any { friend.open(it)?.kind == PacketKind.TEXT })
        // Lucía confirma
        repo.ingest(friend.seal(friendId, PacketKind.ACK, 11, AckPayload.encode(repo.memberId, mine.seq)), Channel.BLE, -60)
        rule.waitForIdle()
        rule.onNodeWithText("recibido", substring = true).assertIsDisplayed()
        assertTrue(repo.pendingOutgoing(System.currentTimeMillis()).none { friend.open(it)?.kind == PacketKind.TEXT })
    }

    @Test fun inviteSharedFromWhatsappJoinsGroup() {
        val other = ByteArray(32) { 77 }
        val msg = "Gabriel: " + Invite.shareMessage("Mad Cool", other)
        // Equivale a "Compartir → Faro" desde WhatsApp (llega por onNewIntent/onCreate)
        rule.runOnUiThread {
            rule.activity.handleShared(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg))
        }
        rule.waitForIdle()
        rule.onNodeWithText("¿Unirte a «Mad Cool»?").assertIsDisplayed()
        rule.onNodeWithText("Unirme").performClick()
        rule.waitForIdle()
        assertEquals("Mad Cool", repo.group.value!!.name)
        assertTrue(repo.group.value!!.key.contentEquals(other))
    }

    @Test fun pasteInviteFromClipboard() {
        val cm = app.getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText("x", Invite.shareMessage("Sónar", ByteArray(32) { 5 })))
        rule.onNode(hasContentDescription("Grupo")).performClick()
        rule.onNode(hasTestTag("scroll").not().and(hasText("Pegar"))).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("¿Unirte a «Sónar»?").assertIsDisplayed()
    }

    @Test fun findScreenRequestsUwbAndReadsPeerParams() {
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText("Lucía"))
        rule.onNodeWithText("Lucía").performClick()
        rule.waitForIdle()
        assertEquals(friendId, repo.uwbTarget.value)
        // Lucía (controladora, nº menor no: 99 > mi nº) anuncia sus parámetros UWB dirigidos a mí
        val info = UwbInfo(true, false, 0x1234, 0, 0, repo.memberId, 0)
        repo.ingest(friend.seal(friendId, PacketKind.UWB, 20, info.encode(), ttl = 0), Channel.BLE, -55)
        assertEquals(info, repo.uwbPeer(friendId))
        assertTrue(repo.friends.value.first { it.memberId == friendId }.uwbCapable)
        // Resultado UWB → la pantalla muestra la distancia exacta
        repo.setUwbResult(friendId, 3.42, 20.0)
        rule.waitForIdle()
        rule.onNodeWithText("3.4 m", substring = true, useUnmergedTree = true).let { n ->
            runCatching { n.assertIsDisplayed() }.getOrElse { rule.onNodeWithText("3,4 m").assertIsDisplayed() }
        }
        rule.onNode(hasContentDescription("Volver")).performClick()
        rule.waitForIdle()
        assertEquals(null, repo.uwbTarget.value)
    }

    @Test fun guideAndPlanMapRender() {
        rule.onNode(hasContentDescription("Ajustes")).performClick()
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText("Guía de permisos y batería", substring = true))
        rule.onNodeWithText("Guía de permisos y batería", substring = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Puesta a punto").assertIsDisplayed()
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText("Batería sin restricciones"))
        rule.onNodeWithText("Quitar optimización").assertIsDisplayed()
        rule.onNode(hasContentDescription("Volver")).performClick()
        rule.onNode(hasTestTag("nav_Mapa")).performClick()
        rule.onNodeWithText("Plano del festival").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Cargar plano").assertIsDisplayed()
    }
}
