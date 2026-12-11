package com.faro.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.faro.app.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Capturas con el tamaño que pide Google Play (1080×1920, proporción ≤ 2:1). */
@Config(qualifiers = "w360dp-h640dp-xxhdpi")
class PlayScreenshotTest : ScreenshotTest() {
    override val outDir = "build/store/screenshots"
}

/** Icono 512×512 y gráfico destacado 1024×500 para la ficha de Google Play. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoreAssetsTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val dir = File("build/store").apply { mkdirs() }

    private fun drawIcon(c: Canvas, x: Int, y: Int, size: Int, round: Boolean) {
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0B0B14.toInt() }
        if (round) c.drawRoundRect(x.toFloat(), y.toFloat(), (x + size).toFloat(), (y + size).toFloat(), size * 0.22f, size * 0.22f, bg)
        else c.drawRect(x.toFloat(), y.toFloat(), (x + size).toFloat(), (y + size).toFloat(), bg)
        val fg = ContextCompat.getDrawable(ctx, R.drawable.ic_launcher_foreground)!!
        fg.setBounds(x, y, x + size, y + size)
        fg.draw(c)
    }

    private fun save(b: Bitmap, name: String) = File(dir, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }

    @Test fun icon512() {
        val b = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        drawIcon(Canvas(b), 0, 0, 512, round = false)   // Play recorta las esquinas él mismo
        save(b, "icono_512.png")
        assertEquals(512, b.width)
    }

    @Test fun featureGraphic() {
        val w = 1024; val h = 500
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), 0xFF0B0B14.toInt(), 0xFF2A1148.toInt(), Shader.TileMode.CLAMP)
        })
        // Destellos de "multitud" de fondo
        val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        val rnd = java.util.Random(7)
        repeat(160) {
            dot.color = listOf(0x3300E5FF, 0x33FF3DA6, 0x22FFFFFF)[rnd.nextInt(3)]
            c.drawCircle(rnd.nextFloat() * w, h * 0.55f + rnd.nextFloat() * h * 0.45f, 2f + rnd.nextFloat() * 5f, dot)
        }
        drawIcon(c, 70, 110, 280, round = true)
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF00E5FF.toInt(); textSize = 120f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        c.drawText("Faro", 400f, 220f, title)
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 40f }
        c.drawText("Encuentra a tu gente en el festival", 404f, 290f, sub)
        sub.color = 0xFFB9B9D0.toInt(); sub.textSize = 32f
        c.drawText("Sin cobertura · Bluetooth · Brújula · SOS", 404f, 345f, sub)
        save(b, "grafico_destacado_1024x500.png")
        assertEquals(500, b.height)
    }
}

/** Genera la política de privacidad en HTML (la misma que se ve en la app) para alojarla en la web. */
class PrivacyHtmlTest {
    @Test fun writePrivacyHtml() {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val body = com.faro.app.core.Legal.PRIVACY.joinToString("\n") { s ->
            val paras = s.body.split("\n").joinToString("") { line ->
                if (line.startsWith("• ")) "<li>${esc(line.removePrefix("• "))}</li>" else "<p>${esc(line)}</p>"
            }.replace(Regex("(<li>.*?</li>)+")) { "<ul>${it.value}</ul>" }
            "<h2>${esc(s.title)}</h2>$paras"
        }
        val html = """<!DOCTYPE html>
<html lang="es"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Faro · Política de privacidad</title>
<style>body{font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;max-width:760px;margin:0 auto;padding:24px;line-height:1.55;color:#1b1b24}
h1{font-size:1.8rem}h2{font-size:1.15rem;margin-top:1.6em}li{margin:.35em 0}.muted{color:#666}</style></head>
<body><h1>Faro · Política de privacidad</h1><p class="muted">Última actualización: ${com.faro.app.core.Legal.UPDATED}</p>
$body
</body></html>
"""
        java.io.File("build/store").mkdirs()
        java.io.File("build/store/privacy.html").writeText(html)
        assertEquals(true, html.contains("Agencia Española de Protección de Datos"))
    }
}
