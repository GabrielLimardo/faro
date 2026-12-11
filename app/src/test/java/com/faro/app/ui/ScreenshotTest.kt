package com.faro.app.ui

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.faro.app.core.Channel
import com.faro.app.core.GroupKeys
import com.faro.app.core.Mode
import com.faro.app.core.NamePayload
import com.faro.app.core.PacketKind
import com.faro.app.core.PacketSealer
import com.faro.app.core.PositionPayload
import com.faro.app.data.FaroRepository
import com.faro.app.data.MyFix
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Genera capturas de las pantallas principales en app/build/screenshots (revisión visual). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xxhdpi")
open class ScreenshotTest {
    protected open val outDir = "build/screenshots"
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val key = ByteArray(32) { 21 }
    private val repo = FaroRepository.resetForTests().let { FaroRepository.get(app) }

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT,
        )
        repo.prefs.onboarded = true
        repo.prefs.nickname = "Gabriel"
        // Bluetooth encendido (para que las capturas no salgan con el aviso de "Bluetooth apagado")
        repo.updateStatus { it.copy(bluetoothOn = true) }
        repo.joinGroup("Festi con amigos", key)
        repo.setMode(Mode.REST)
        val now = System.currentTimeMillis() / 1000
        repo.updateFix(MyFix(40.4241, -3.6849, 5f, now, 0f, null))
        val s = PacketSealer(GroupKeys(key))
        fun send(id: Int, name: String, lat: Double, lon: Double, kind: PacketKind, ch: Channel, ago: Long) {
            repo.ingest(s.seal(id, PacketKind.NAME, 1, NamePayload.encode(name)), ch, -80)
            repo.ingest(s.seal(id, kind, 2, PositionPayload.of(lat, lon, now - ago, 58, 6f).encode()), ch, -80)
        }
        send(40, "Lucía", 40.4252, -3.6858, PacketKind.SEARCHING, Channel.BLE, 20)
        send(41, "Dani", 40.4229, -3.6830, PacketKind.POSITION, Channel.MESH, 140)
        send(42, "Seba", 40.42416, -3.68482, PacketKind.POSITION, Channel.BLE, 180)
        repeat(6) { repo.ingest(s.seal(42, PacketKind.POSITION, 50 + it, PositionPayload.of(40.42416, -3.68482, now - 180, 93, 5f).encode()), Channel.BLE, -64) }
        // Seba me ha medido con Wi‑Fi RTT a 3,4 m (llega por radio, campo cercano)
        repo.ingest(s.seal(42, PacketKind.UWB, 70, com.faro.app.core.Near.range(com.faro.app.core.Near.Range(repo.memberId, com.faro.app.core.Near.Tech.RTT, 3.4, 0.8)), ttl = 0), Channel.BLE, -64)
        repo.dismissAlert()
        repo.addSpot("Tienda", "⛺", 40.4220, -3.6870)
        repo.prefs.messages = emptyList()
        repo.ingest(s.seal(40, PacketKind.TEXT, 30, com.faro.app.core.TextPayload.encode(6, "Barra 3")), Channel.BLE, -80)
        repo.sendText(2, "")
        repo.dismissIncomingMessage()
        // Plano de ejemplo dibujado a mano, calibrado con dos puntos
        val bmp = android.graphics.Bitmap.createBitmap(900, 1200, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bmp).apply {
            drawColor(0xFF2E4D2E.toInt())
            val pt = android.graphics.Paint().apply { isAntiAlias = true; textSize = 42f; color = android.graphics.Color.WHITE; isFakeBoldText = true }
            val box = android.graphics.Paint().apply { color = 0xFF5C3C8A.toInt() }
            drawRect(250f, 80f, 650f, 260f, box); drawText("ESCENARIO PRINCIPAL", 255f, 180f, pt.apply { textSize = 34f })
            box.color = 0xFF8A5C3C.toInt(); drawRect(60f, 600f, 260f, 760f, box); drawText("BARRAS", 85f, 690f, pt)
            box.color = 0xFF3C6E8A.toInt(); drawRect(640f, 650f, 860f, 820f, box); drawText("ESC. 2", 690f, 745f, pt)
            box.color = 0xFF777777.toInt(); drawRect(350f, 1080f, 550f, 1180f, box); drawText("ENTRADA", 375f, 1140f, pt)
            box.color = 0xFF3E6B3E.toInt(); drawRect(80f, 900f, 300f, 1050f, box); drawText("CAMPING", 100f, 985f, pt)
        }
        val f = java.io.File(app.filesDir, "plano.img")
        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        repo.prefs.planFile = f.absolutePath
        val lonPerM = 1 / (111_195.0 * Math.cos(Math.toRadians(40.4241)))
        repo.prefs.planPoints = listOf(
            com.faro.app.core.ControlPoint(com.faro.app.core.ImgPoint(450.0, 1130.0), com.faro.app.core.GeoPoint(40.4230, -3.6850)),
            com.faro.app.core.ControlPoint(com.faro.app.core.ImgPoint(450.0, 170.0), com.faro.app.core.GeoPoint(40.4230 + 320 / 111_195.0, -3.6850)),
        )
        @Suppress("UNUSED_VARIABLE") val unused = lonPerM
        // Festival: cartel de ejemplo, favoritos con un choque, amigos con favoritos, gastos y baños
        val l = com.faro.app.core.LineupParser.sample(java.time.LocalDate.now())
        repo.fest.setLineup(l)
        repo.fest.favs.value.forEach { repo.fest.toggleFav(it) }
        val d0 = l.acts.filter { it.day == l.days.first() }
        val p22 = d0.first { it.stage == "Principal" && it.start.hour == 22 }
        val n23 = d0.first { it.stage == "Norte" && it.start.hour == 23 }
        val c19 = d0.first { it.stage == "Carpa" && it.start.hour == 19 }
        listOf(p22, n23, c19).forEach { repo.fest.toggleFav(it.id) }
        repo.ingest(s.seal(40, PacketKind.TEXT, 60, com.faro.app.core.TextPayload.encodeRaw(com.faro.app.core.SystemMsg.FAV_ADD, com.faro.app.core.SystemMsg.act(p22.id))), Channel.BLE, -80)
        repo.ingest(s.seal(41, PacketKind.TEXT, 61, com.faro.app.core.TextPayload.encodeRaw(com.faro.app.core.SystemMsg.FAV_ADD, com.faro.app.core.SystemMsg.act(p22.id))), Channel.BLE, -80)
        repo.fest.members = setOf(40, 41)
        repo.fest.addExpense(4500, "Gasolina")
        repo.ingest(s.seal(40, PacketKind.TEXT, 62, com.faro.app.core.TextPayload.encodeRaw(com.faro.app.core.SystemMsg.EXPENSE, com.faro.app.core.SystemMsg.expense(1800, 3, "Cervezas"))), Channel.BLE, -80)
        repo.ingest(s.seal(41, PacketKind.TEXT, 63, com.faro.app.core.TextPayload.encodeRaw(com.faro.app.core.SystemMsg.ARRIVED, ByteArray(13))), Channel.BLE, -80)
        repo.addSpot("Baños", "🚻", 40.4243, -3.6849)
        repo.addSpot("Agua", "💧", 40.4239, -3.6851)
        repo.dismissIncomingMessage()
    }

    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun shot(name: String) {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(android.graphics.Canvas(bmp)) }
        val dir = File(outDir).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun captureMainScreens() {
        shot("1_inicio")
        rule.onNode(androidx.compose.ui.test.hasTestTag("scroll")).performScrollToNode(androidx.compose.ui.test.hasText("Lucía"))
        rule.onNodeWithText("Lucía").performClick()
        shot("2_buscar")
        rule.onNode(hasContentDescription("Volver")).performClick()
        rule.onNode(hasContentDescription("Grupo")).performClick()
        shot("3_grupo")
        rule.onNode(hasContentDescription("Volver")).performClick()
        rule.onNode(hasTestTag("nav_Mensajes")).performClick()
        shot("4_mensajes")
        rule.onNode(hasContentDescription("Volver")).performClick()
        rule.onNode(hasTestTag("nav_Mapa")).performClick()
        shot("5_plano")
        rule.onNode(hasContentDescription("Volver")).performClick()
        rule.onNode(hasContentDescription("Ajustes")).performClick()
        rule.onNode(androidx.compose.ui.test.hasTestTag("scroll")).performScrollToNode(androidx.compose.ui.test.hasText("Guía de permisos", substring = true))
        rule.onNodeWithText("Guía de permisos", substring = true).performClick()
        shot("6_guia")
        rule.onNode(hasContentDescription("Volver")).performClick()
        rule.onNode(androidx.compose.ui.test.hasTestTag("scroll")).performScrollToNode(androidx.compose.ui.test.hasText("Seba"))
        rule.onNodeWithText("Seba").performClick()
        shot("7_cerca")
        rule.onNode(hasContentDescription("Volver")).performClick()
        rule.onNode(androidx.compose.ui.test.hasTestTag("nav_Cartel")).performClick()
        shot("8_cartel_ahora")
        rule.onNodeWithText("Mi horario").performClick()
        shot("9_mi_horario")
        rule.onNode(androidx.compose.ui.test.hasTestTag("nav_Más")).performClick()
        shot("10_mas")
        rule.onNodeWithText("Gastos, lista y pulsera").performClick()
        shot("11_gastos")
        rule.onNode(hasContentDescription("Volver")).performClick()
        rule.onNodeWithText("Seguridad").performClick()
        shot("12_seguridad")
    }
}
