package com.faro.app.ui

import android.graphics.Bitmap
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.faro.app.core.Geo
import com.faro.app.data.MyFix
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Rumbo del móvil (0 = norte verdadero) y si la brújula es fiable.
 * [upright] = el móvil está de pie (como para hacer una foto): entonces el rumbo es
 * hacia donde mira la cámara trasera; tumbado, hacia donde apunta la parte de arriba.
 */
data class Heading(val degrees: Double, val reliable: Boolean, val interference: Boolean, val upright: Boolean = false)

/**
 * Brújula que solo consume mientras la pantalla que la usa está visible.
 * Si detecta interferencias magnéticas (escenarios, altavoces) y vas andando,
 * usa la dirección del GPS en su lugar.
 */
@Composable
fun rememberHeading(fix: MyFix?): Heading {
    val context = LocalContext.current
    var heading by remember { mutableStateOf(Heading(0.0, false, false)) }
    val currentFix = rememberUpdated(fix)
    DisposableEffect(Unit) {
        val sm = context.getSystemService(SensorManager::class.java)
        val rot = sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val mag = sm?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        val matrix = FloatArray(9)
        val remapped = FloatArray(9)
        val orient = FloatArray(3)
        var upright = false
        var smoothed = Double.NaN
        var accuracyOk = true
        var fieldOk = true
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_MAGNETIC_FIELD -> {
                        val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                        fieldOk = m in 22f..70f // campo terrestre normal: 25–65 µT
                    }
                    Sensor.TYPE_ROTATION_VECTOR -> {
                        SensorManager.getRotationMatrixFromVector(matrix, e.values)
                        // matrix[8] = coseno de la inclinación. La fórmula estándar solo vale con el
                        // móvil tumbado; de pie se vuelve inestable y da direcciones torcidas.
                        // Con histéresis para que no salte entre modos.
                        val tilt = kotlin.math.abs(matrix[8])
                        if (upright && tilt > 0.75f) upright = false else if (!upright && tilt < 0.6f) upright = true
                        if (upright) {
                            SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped)
                            SensorManager.getOrientation(remapped, orient)
                        } else {
                            SensorManager.getOrientation(matrix, orient)
                        }
                        var deg = Math.toDegrees(orient[0].toDouble())
                        val f = currentFix.value
                        if (f != null) {
                            deg += GeomagneticField(f.lat.toFloat(), f.lon.toFloat(), 0f, System.currentTimeMillis()).declination
                        }
                        val gps = f?.bearing
                        if (!fieldOk && gps != null) deg = gps.toDouble()
                        deg = (deg + 360) % 360
                        smoothed = if (smoothed.isNaN()) deg else Geo.smoothAngle(smoothed, deg, 0.18)
                        heading = Heading(smoothed, accuracyOk && fieldOk, !fieldOk, upright)
                    }
                }
            }
            override fun onAccuracyChanged(s: Sensor, accuracy: Int) {
                if (s.type == Sensor.TYPE_MAGNETIC_FIELD || s.type == Sensor.TYPE_ROTATION_VECTOR) {
                    accuracyOk = accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
                }
            }
        }
        rot?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        mag?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
        onDispose { sm?.unregisterListener(listener) }
    }
    return heading
}

@Composable
internal fun <T> rememberUpdated(value: T): androidx.compose.runtime.MutableState<T> {
    val s = remember { mutableStateOf(value) }
    s.value = value
    return s
}

data class RadarBlip(
    val label: String, val color: Color, val bearing: Double, val distance: Double, val stale: Boolean,
    val emoji: String? = null,
    /** Radio de incertidumbre en metros (suma de errores GPS). Se dibuja como un halo. */
    val uncertainty: Double = 0.0,
)

/**
 * Radar "lo que tienes delante, arriba": gira con el móvil, como un navegador.
 * Si la brújula no es fiable, vuelve a norte arriba. Cada amigo lleva un halo con el
 * margen de error del GPS: si el halo te toca, la dirección no es fiable.
 */
@Composable
fun Radar(blips: List<RadarBlip>, heading: Double?, modifier: Modifier = Modifier) {
    val sweep = rememberInfiniteTransition(label = "sweep")
    val angle by sweep.animateFloat(0f, 360f, infiniteRepeatable(tween(4000, easing = androidx.compose.animation.core.LinearEasing)), label = "a")
    val maxD = niceScale(blips.maxOfOrNull { it.distance } ?: 100.0)
    Canvas(modifier) {
        val c = center
        val r = min(size.width, size.height) / 2f * 0.92f
        drawCircle(Brush.radialGradient(listOf(FaroColors.Neon.copy(alpha = 0.10f), Color.Transparent), c, r), r, c)
        for (i in 1..3) drawCircle(FaroColors.Neon.copy(alpha = 0.22f), r * i / 3f, c, style = Stroke(1.5f))
        drawLine(FaroColors.Neon.copy(alpha = 0.12f), Offset(c.x, c.y - r), Offset(c.x, c.y + r), 1.5f)
        drawLine(FaroColors.Neon.copy(alpha = 0.12f), Offset(c.x - r, c.y), Offset(c.x + r, c.y), 1.5f)
        rotate(angle, c) {
            drawArc(
                Brush.sweepGradient(listOf(Color.Transparent, FaroColors.Neon.copy(alpha = 0.25f)), c),
                -90f, 40f, true, topLeft = Offset(c.x - r, c.y - r), size = androidx.compose.ui.geometry.Size(r * 2, r * 2),
            )
        }
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = 30f; color = android.graphics.Color.argb(160, 140, 140, 179) }
        val up = heading ?: 0.0
        // "N" donde realmente está el norte
        val na = Math.toRadians(-up - 90)
        val nPos = Offset(c.x + (r + 22f) * cos(na).toFloat(), c.y + (r + 22f) * sin(na).toFloat())
        paint.color = android.graphics.Color.argb(220, 255, 77, 94); paint.isFakeBoldText = true
        drawContext.canvas.nativeCanvas.drawText("N", nPos.x - 9f, nPos.y + 10f, paint)
        paint.color = android.graphics.Color.argb(160, 140, 140, 179); paint.isFakeBoldText = false
        drawContext.canvas.nativeCanvas.drawText(Geo.formatDistance(maxD), c.x + r * 0.72f, c.y - r * 0.72f, paint)
        // Tu dirección: arriba si la brújula gira el radar; si no, girada hacia donde miras
        if (heading != null) {
            val p = Path().apply { moveTo(c.x, c.y - 34f); lineTo(c.x - 13f, c.y + 4f); lineTo(c.x + 13f, c.y + 4f); close() }
            drawPath(p, FaroColors.Neon.copy(alpha = 0.6f))
            drawLine(FaroColors.Neon.copy(alpha = 0.25f), c, Offset(c.x, c.y - r), 3f)
        }
        drawCircle(FaroColors.Neon, 10f, c)
        val label = android.graphics.Paint().apply { isAntiAlias = true; textSize = 30f; isFakeBoldText = true }
        blips.forEach { b ->
            val rr = (min(b.distance, maxD) / maxD * r).toFloat()
            val a = Math.toRadians(b.bearing - up - 90)
            val p = Offset(c.x + rr * cos(a).toFloat(), c.y + rr * sin(a).toFloat())
            val alpha = if (b.stale) 0.45f else 1f
            if (b.uncertainty > 0 && b.emoji == null) {
                val ur = (min(b.uncertainty, maxD * 1.2) / maxD * r).toFloat()
                drawCircle(b.color.copy(alpha = 0.10f), ur, p)
                drawCircle(b.color.copy(alpha = 0.35f), ur, p, style = Stroke(2f))
            }
            if (b.emoji != null) {
                label.textSize = 40f; label.color = android.graphics.Color.WHITE
                drawContext.canvas.nativeCanvas.drawText(b.emoji, p.x - 20f, p.y + 14f, label)
            } else {
                drawCircle(b.color.copy(alpha = 0.25f * alpha), 26f, p)
                drawCircle(b.color.copy(alpha = alpha), 13f, p)
                label.textSize = 30f
                label.color = android.graphics.Color.argb((alpha * 255).toInt(), 237, 237, 255)
                drawContext.canvas.nativeCanvas.drawText(b.label, p.x + 20f, p.y + 10f, label)
            }
        }
    }
}

fun niceScale(d: Double): Double {
    val steps = listOf(25.0, 50.0, 100.0, 150.0, 250.0, 400.0, 600.0, 1000.0, 2000.0, 5000.0, 10_000.0, 50_000.0)
    return steps.firstOrNull { it >= d * 1.1 } ?: d * 1.1
}

/** Flecha grande que apunta al objetivo. [relative] en grados respecto a donde miras. */
@Composable
fun CompassArrow(relative: Double, color: Color, aligned: Boolean, modifier: Modifier = Modifier) {
    val rot by animateFloatAsState(relative.toFloat(), tween(220, easing = FastOutSlowInEasing), label = "rot")
    val pulse = rememberInfiniteTransition(label = "p")
    val glow by pulse.animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "g")
    Canvas(modifier) {
        val c = center
        val r = min(size.width, size.height) / 2f
        drawCircle(color.copy(alpha = if (aligned) glow * 0.35f else 0.10f), r, c)
        drawCircle(color.copy(alpha = 0.5f), r * 0.97f, c, style = Stroke(4f))
        for (i in 0 until 36) {
            rotate(i * 10f, c) {
                val long = i % 9 == 0
                drawLine(FaroColors.Muted.copy(alpha = 0.5f), Offset(c.x, c.y - r * 0.97f), Offset(c.x, c.y - r * (if (long) 0.85f else 0.91f)), if (long) 4f else 2f)
            }
        }
        rotate(rot, c) {
            val p = Path().apply {
                moveTo(c.x, c.y - r * 0.78f)
                lineTo(c.x + r * 0.32f, c.y + r * 0.42f)
                lineTo(c.x, c.y + r * 0.22f)
                lineTo(c.x - r * 0.32f, c.y + r * 0.42f)
                close()
            }
            drawPath(p, Brush.verticalGradient(listOf(color, color.copy(alpha = 0.55f)), c.y - r * 0.78f, c.y + r * 0.42f))
        }
    }
}

/** Anillo "frío / caliente" para los últimos metros (por intensidad Bluetooth). */
@Composable
fun WarmthRing(warmth: Float, modifier: Modifier = Modifier) {
    val w by animateFloatAsState(warmth, tween(400), label = "w")
    val pulse = rememberInfiniteTransition(label = "pw")
    val scale by pulse.animateFloat(0.85f, 1f, infiniteRepeatable(tween((1200 - w * 1000).toInt().coerceAtLeast(180)), RepeatMode.Reverse), label = "s")
    val color = lerpColor(FaroColors.Neon, FaroColors.Magenta, w)
    Canvas(modifier) {
        val c = center
        val r = min(size.width, size.height) / 2f
        for (i in 3 downTo 1) drawCircle(color.copy(alpha = 0.12f * i * max(w, 0.2f)), r * scale * (0.4f + 0.2f * i), c)
        drawCircle(color, r * 0.32f * scale, c)
    }
}

fun lerpColor(a: Color, b: Color, t: Float) = Color(
    a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t, 1f,
)

@Composable
fun WarmthBar(warmth: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).background(FaroColors.SurfaceHi)) {
        Box(
            Modifier.fillMaxWidth(warmth.coerceIn(0.02f, 1f)).height(14.dp).clip(RoundedCornerShape(7.dp))
                .background(Brush.horizontalGradient(listOf(FaroColors.Neon, FaroColors.Magenta))),
        )
    }
}

@Composable
fun Chip(text: String, on: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(if (on) FaroColors.Neon.copy(alpha = 0.15f) else FaroColors.SurfaceHi)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            (if (on) "● " else "○ ") + text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            color = if (on) FaroColors.Neon else FaroColors.Muted,
        )
    }
}

fun qrBitmap(text: String, size: Int = 720): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val px = IntArray(size * size)
    for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) 0xFF0B0B14.toInt() else 0xFFFFFFFF.toInt()
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}
