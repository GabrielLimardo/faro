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
import com.faro.app.core.Channel
import com.faro.app.core.Expenses
import com.faro.app.core.GroupKeys
import com.faro.app.core.LineupParser
import com.faro.app.core.Mode
import com.faro.app.core.NamePayload
import com.faro.app.core.PacketKind
import com.faro.app.core.PacketSealer
import com.faro.app.core.PositionPayload
import com.faro.app.core.SystemMsg
import com.faro.app.core.TextPayload
import com.faro.app.data.FaroRepository
import com.faro.app.data.MyFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class FestFeaturesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val key = ByteArray(32) { 41 }
    private val repo = FaroRepository.resetForTests().let { FaroRepository.get(app) }
    private val friend = PacketSealer(GroupKeys(key))
    private val fid = 120
    private var seq = 100
    private val lineup = LineupParser.sample(LocalDate.now())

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
        repo.fest.setLineup(null)
        repo.updateFix(MyFix(40.4241, -3.6849, 5f, System.currentTimeMillis() / 1000, 0f, null))
        repo.ingest(friend.seal(fid, PacketKind.NAME, seq++, NamePayload.encode("Lucía")), Channel.BLE, -70)
        repo.ingest(friend.seal(fid, PacketKind.POSITION, seq++, PositionPayload.of(40.4245, -3.6850, System.currentTimeMillis() / 1000, 70, 5f).encode()), Channel.BLE, -70)
    }

    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun friendSystem(code: Int, data: ByteArray) =
        repo.ingest(friend.seal(fid, PacketKind.TEXT, seq++, TextPayload.encodeRaw(code, data)), Channel.BLE, -70)

    private fun outgoingCodes() = repo.pendingOutgoing(System.currentTimeMillis()).mapNotNull { friend.open(it) }
        .filter { it.kind == PacketKind.TEXT }.map { TextPayload.decode(it.payload).first }

    @Test fun sampleLineupAndFavouriteSyncsToGroup() {
        rule.onNode(hasTestTag("nav_Cartel")).performClick()
        rule.onNodeWithText("Probar con un cartel de ejemplo").performClick()
        rule.waitForIdle()
        val first = repo.fest.lineup.value!!.acts.first { it.day == repo.fest.lineup.value!!.days.first() }
        rule.runOnUiThread { repo.fest.toggleFav(first.id) }
        assertTrue(first.id in repo.fest.favs.value)
        assertTrue(SystemMsg.FAV_ADD in outgoingCodes())
    }

    @Test fun groupCoincidencesFromFriendFavourites() {
        repo.fest.setLineup(lineup)
        val act = lineup.acts[5]
        rule.runOnUiThread { repo.fest.toggleFav(act.id) }
        friendSystem(SystemMsg.FAV_ADD, SystemMsg.act(act.id))
        assertEquals(setOf(repo.memberId, fid), repo.fest.groupFavs.value[act.id])
        rule.onNode(hasTestTag("nav_Cartel")).performClick()
        rule.onNodeWithText("Grupo").performClick()
        rule.waitForIdle()
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText(act.artist))
        rule.onNodeWithText("tú, Lucía", substring = true).assertIsDisplayed()
    }

    @Test fun friendSosRaisesAlarmAndSwitchesToSearch() {
        friendSystem(SystemMsg.SOS, SystemMsg.position(40.4245, -3.6850))
        rule.waitForIdle()
        assertEquals(Mode.SEARCH, repo.mode.value)
        assertTrue(fid in repo.fest.sos.value)
        rule.onNodeWithText("Lucía necesita ayuda", substring = true).assertIsDisplayed()
        friendSystem(SystemMsg.SAFE, ByteArray(13))
        assertTrue(fid !in repo.fest.sos.value)
    }

    @Test fun mySosGoesOutAndCanBeCancelled() {
        repo.fest.triggerSos(40.0, -3.0)
        assertTrue(SystemMsg.SOS in outgoingCodes())
        assertTrue(repo.fest.mySos.value)
        rule.waitForIdle()
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText("SOS ACTIVO", substring = true))
        rule.onNodeWithText("Estoy bien").performClick()
        assertTrue(SystemMsg.SAFE in outgoingCodes())
    }

    @Test fun arrivedHomeShowsOnFriendCard() {
        friendSystem(SystemMsg.ARRIVED, ByteArray(13))
        rule.waitForIdle()
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText("Llegó bien", substring = true))
        rule.onNodeWithText("🏠 Llegó bien").assertIsDisplayed()
    }

    @Test fun sharedExpensesSettleBetweenPhones() {
        repo.fest.members = setOf(fid)
        rule.runOnUiThread { repo.fest.addExpense(3000, "Gasolina") }
        // Lucía paga 10 € entre los dos: primero llega la lista de participantes, luego el gasto (desordenado a propósito)
        val s = seq
        friendSystem(SystemMsg.EXPENSE_PARTS, SystemMsg.expenseParts(s + 1, listOf(fid, repo.memberId)))
        friendSystem(SystemMsg.EXPENSE, SystemMsg.expense(1000, 2, "Cervezas"))
        val b = Expenses.balances(repo.fest.expenses.value)
        assertEquals(1000L, b[0])   // yo pagué 30, me tocan 15 + 5 = 20
        assertEquals(-1000L, b[fid])
        val t = Expenses.settle(b).single()
        assertEquals(fid, t.from); assertEquals(0, t.to); assertEquals(1000L, t.cents)
        assertTrue(SystemMsg.EXPENSE in outgoingCodes())
        assertTrue(SystemMsg.EXPENSE_PARTS in outgoingCodes())
    }

    @Test fun expenseOnlyAmongSomeAndDeleteSyncs() {
        val other = 77
        repo.fest.members = setOf(fid, other)
        // Gasto solo entre Lucía y yo: el tercero no debe nada
        rule.runOnUiThread { repo.fest.addExpense(2000, "Taxi", setOf(0, fid)) }
        val b = Expenses.balances(repo.fest.expenses.value)
        assertEquals(1000L, b[0]); assertEquals(-1000L, b[fid]); assertEquals(null, b[other])
        // Lucía me paga ("Ya pagué" en su móvil = gasto suyo con único participante yo)
        val s = seq
        friendSystem(SystemMsg.EXPENSE_PARTS, SystemMsg.expenseParts(s + 1, listOf(repo.memberId)))
        friendSystem(SystemMsg.EXPENSE, SystemMsg.expense(1000, 1, "Pago Gab"))
        assertTrue(Expenses.settle(Expenses.balances(repo.fest.expenses.value)).isEmpty())
        // Lucía borra su pago: vuelve a deber
        friendSystem(SystemMsg.EXPENSE_DEL, SystemMsg.expenseDel(s + 1))
        assertEquals(-1000L, Expenses.balances(repo.fest.expenses.value)[fid])
        // Yo borro el taxi: se envía el borrado
        rule.runOnUiThread { repo.fest.removeExpense(repo.fest.expenses.value.first { it.payer == 0 }.id) }
        assertTrue(SystemMsg.EXPENSE_DEL in outgoingCodes())
        assertTrue(repo.fest.expenses.value.none { it.payer == 0 })
    }

    @Test fun emergencyContactsAreStored() {
        repo.fest.emergencyContacts = listOf("Mamá" to "+34600111222")
        assertEquals(listOf("Mamá" to "+34600111222"), FaroRepository.get(app).fest.emergencyContacts)
    }

    @Test fun friendPollAndMyVote() {
        friendSystem(SystemMsg.POLL, SystemMsg.poll(3, "Norte", "Carpa"))
        val p = repo.fest.polls.value.single()
        assertEquals("Norte", p.a)
        rule.onNode(hasTestTag("nav_Mensajes")).performClick()
        rule.onNodeWithText("Carpa · 0").performClick()
        assertEquals(1, repo.fest.polls.value.single().votes[0])
        assertTrue(SystemMsg.VOTE in outgoingCodes())
        // Lucía recibe mi voto: (creador = ella, encuesta 3, opción 1)
        val vote = repo.pendingOutgoing(System.currentTimeMillis()).mapNotNull { friend.open(it) }
            .first { it.kind == PacketKind.TEXT && TextPayload.decode(it.payload).first == SystemMsg.VOTE }
        assertEquals(Triple(fid, 3, 1), SystemMsg.readVote(TextPayload.raw(vote.payload)))
    }

    @Test fun lineupFileSharedToFaroIsImported() {
        val f = java.io.File(app.cacheDir, "cartel.json").apply { writeText(LineupParser.toJson(lineup)) }
        rule.runOnUiThread {
            rule.activity.handleShared(Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.fromFile(f), "application/json"))
        }
        rule.waitForIdle()
        rule.onNodeWithText("¿Importar el cartel?").assertIsDisplayed()
        rule.onNodeWithText("Importar").performClick()
        rule.waitForIdle()
        assertEquals(lineup.acts.size, repo.fest.lineup.value!!.acts.size)
    }

    @Test fun nearestPoiOpensCompass() {
        repo.addSpot("Baños", "🚻", 40.4243, -3.6849)
        rule.waitForIdle()
        rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText("Lo más cercano"))
        rule.onNodeWithText("🚻 Baños").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("🚻 Baños").assertIsDisplayed() // título de la pantalla Buscar
    }

    @Test fun moreHubOpensEverySection() {
        listOf("Seguridad" to "Ficha médica", "Gastos, lista y pulsera" to "Pagué algo", "Fotos y resumen" to "andados").forEach { (entry, expect) ->
            rule.onNode(hasTestTag("nav_Más")).performClick()
            rule.onNodeWithText(entry).performClick()
            rule.waitForIdle()
            rule.onNode(hasTestTag("scroll")).performScrollToNode(hasText(expect, substring = true))
            rule.onNodeWithText(expect, substring = true).assertIsDisplayed()
            rule.onNode(hasContentDescription("Volver")).performClick()
        }
    }
}
