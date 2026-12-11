package com.faro.app.ui

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasTestTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.faro.app.core.Channel
import com.faro.app.core.Crypto
import com.faro.app.core.GroupKeys
import com.faro.app.core.Mode
import com.faro.app.core.NamePayload
import com.faro.app.core.PacketKind
import com.faro.app.core.PacketSealer
import com.faro.app.core.PositionPayload
import com.faro.app.data.FaroRepository
import com.faro.app.data.MyFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pruebas de la app entera en un Android simulado (Robolectric): pantallas,
 * navegación y el flujo de recibir a un amigo que te está buscando.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class AppSmokeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val repo = FaroRepository.resetForTests().let { FaroRepository.get(app) }
    private val friendKey = ByteArray(32) { 11 }

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        repo.prefs.onboarded = true
        repo.prefs.nickname = "Gabriel"
        repo.joinGroup("Mad Cool", friendKey)
        repo.setMode(Mode.REST)
        repo.updateFix(MyFix(40.4241, -3.6849, 5f, System.currentTimeMillis() / 1000, 0f, null))
    }

    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun friendSends(kind: PacketKind, lat: Double, lon: Double, memberId: Int = 77) {
        val s = PacketSealer(GroupKeys(friendKey))
        val now = System.currentTimeMillis() / 1000
        repo.ingest(s.seal(memberId, PacketKind.NAME, 1, NamePayload.encode("Lucía")), Channel.BLE, -70)
        repo.ingest(s.seal(memberId, kind, 2, PositionPayload.of(lat, lon, now, 63, 6f).encode()), Channel.BLE, -70)
    }

    @Test fun homeShowsSearchButtonAndEmptyGroup() {
        rule.onNodeWithText("Mad Cool").assertIsDisplayed()
        scrollTo("¿DÓNDE ESTÁIS?")
        rule.onNodeWithText("¿DÓNDE ESTÁIS?").assertIsDisplayed()
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText("Todavía no has oído", substring = true))
    }

    @Test fun friendAppearsWithDistance() {
        friendSends(PacketKind.POSITION, 40.4250, -3.6860)
        rule.waitForIdle()
        scrollTo("Lucía")
        rule.onNodeWithText("Lucía").assertIsDisplayed()
        val expected = com.faro.app.core.Geo.formatDistance(com.faro.app.core.Geo.distance(40.4241, -3.6849, 40.4250, -3.6860))
        assertTrue("debería mostrar $expected", rule.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun friendSearchingSwitchesMeToSearchAndShowsAlert() {
        friendSends(PacketKind.SEARCHING, 40.4250, -3.6860)
        rule.waitForIdle()
        assertEquals(Mode.SEARCH, repo.mode.value)
        rule.onNodeWithText("Lucía te está buscando", substring = true).assertIsDisplayed()
    }

    @Test fun openFindScreenAndMarkFound() {
        friendSends(PacketKind.SEARCHING, 40.4250, -3.6860)
        rule.waitForIdle()
        rule.onNodeWithText("Lucía te está buscando", substring = true).performClick()
        rule.waitForIdle()
        scrollTo("¡Lo encontré!")
        rule.onNodeWithText("¡Lo encontré!").performClick()
        rule.waitForIdle()
        scrollTo("¿DÓNDE ESTÁIS?")
        rule.onNodeWithText("¿DÓNDE ESTÁIS?").assertIsDisplayed()
        assertEquals(false, repo.friends.value.first { it.memberId == 77 }.searchingMe)
    }

    @Test fun inviteQrScreenRenders() {
        // Entramos a la pantalla de grupo a través del icono
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Grupo")).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Tu grupo").assertIsDisplayed()
        rule.onNodeWithText("Código de comprobación", substring = true).assertIsDisplayed()
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Volver")).performClick()
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Ajustes")).performClick()
        rule.waitForIdle()
        scrollTo("Diagnóstico")
        rule.onNodeWithText("Diagnóstico").assertExists()
    }

    @Test fun otherGroupsPacketsAreIgnoredButCounted() {
        val stranger = PacketSealer(GroupKeys(Crypto.randomBytes(32)))
        val before = repo.friends.value.size
        repo.ingest(stranger.seal(5, PacketKind.POSITION, 1, PositionPayload.of(1.0, 1.0, 0, 1, 1f).encode()), Channel.BLE, -60)
        assertEquals(before, repo.friends.value.size)
        assertTrue(repo.status.value.strangersNearby >= 1)
    }

    private fun scrollTo(text: String) {
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText(text))
    }
}
