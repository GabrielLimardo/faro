package com.faro.app.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.faro.app.core.Advisor
import com.faro.app.data.FaroRepository
import kotlinx.coroutines.delay
import java.io.File

// =========================================================================== modo registro

@Composable
private fun Box2(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(FaroColors.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

/** Botones para marcar la distancia real con un amigo (también salen en la pantalla de buscar). */
@Composable
fun RecordMarks(repo: FaroRepository, friendId: Int, compact: Boolean = false) {
    val rec = repo.recorder
    var last by remember { mutableIntStateOf(0) }
    val marks = listOf("Juntos" to 0.8, "5 m" to 5.0, "10 m" to 10.0, "20 m" to 20.0, "40 m" to 40.0, "Lo veo" to null)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (compact) Text("● REC", color = FaroColors.Danger, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
        marks.forEachIndexed { i, (label, d) ->
            OutlinedButton({ rec.mark(friendId, d, label); last = i + 1 }, modifier = Modifier.testTag("mark_$label")) {
                Text(if (last == i + 1) "✓ $label" else label, fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun RecordScreen(repo: FaroRepository, a: UiActions) {
    val context = LocalContext.current
    val rec = repo.recorder
    val st by rec.state.collectAsStateWithLifecycle()
    val friends by repo.friends.collectAsStateWithLifecycle()
    var picked by remember { mutableIntStateOf(0) }
    var batteryOnly by remember { androidx.compose.runtime.mutableStateOf(false) }
    val sel = if (picked != 0) picked else friends.firstOrNull()?.memberId ?: 0
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); tick++ } }
    val files = remember(st == null, tick / 10) { rec.files() }

    fun share(f: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, "Grabación de Faro (${f.name}). Contiene ubicaciones: compártela solo con quien la vaya a analizar.")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Compartir grabación"))
    }

    Page("Modo registro", onBack = { a.navigate(Screen.More) }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("scroll"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box2 {
                Text("Graba todo lo que miden los sensores y lo que calcula Faro, con marcas de la distancia real. " +
                    "Con ese archivo se reproduce la búsqueda en el ordenador con el código real y se ajusta el simulador a tus móviles.",
                    color = FaroColors.Muted, fontSize = 13.sp)
                Text("Hacedlo los dos a la vez. Mientras graba, todos los sensores van encendidos (gasta más batería), salvo en «Solo batería».", color = FaroColors.Muted, fontSize = 13.sp)
            }
            val s = st
            if (s == null) {
                Box2 {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Solo batería", fontWeight = FontWeight.Bold)
                            Text("Graba batería, modo, paquetes y huecos del servicio sin encender todos los sensores. " +
                                "Úsalo para medir cuánto gasta Faro de verdad en un día de festival.", color = FaroColors.Muted, fontSize = 13.sp)
                        }
                        androidx.compose.material3.Switch(batteryOnly, { batteryOnly = it }, Modifier.testTag("rec_battery_only"))
                    }
                }
                Button({ rec.start(batteryOnly) }, Modifier.fillMaxWidth().height(56.dp).testTag("rec_start"), colors = ButtonDefaults.buttonColors(containerColor = FaroColors.Danger)) {
                    Text("● Empezar a grabar", fontWeight = FontWeight.Bold)
                }
            } else {
                val secs = (System.currentTimeMillis() - s.startMs) / 1000 + tick * 0
                Box2 {
                    Text("● Grabando  %d:%02d".format(secs / 60, secs % 60), color = FaroColors.Danger, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("%d sucesos · %.1f MB · %d marcas".format(s.events, s.bytes / 1e6, s.marks), color = FaroColors.Muted, fontSize = 13.sp)
                    if (rec.batteryOnly) Text("Modo solo batería: los sensores siguen apagados.", color = FaroColors.Muted, fontSize = 13.sp)
                }
                Text("Marca la distancia real con:", fontWeight = FontWeight.Bold)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    friends.forEach { f -> Chip(f.name, f.memberId == sel, Modifier.clickable { picked = f.memberId }) }
                }
                if (sel != 0) RecordMarks(repo, sel)
                Button({ rec.stop() }, Modifier.fillMaxWidth().height(52.dp).testTag("rec_stop")) { Text("■ Parar y guardar") }
            }
            Box2 {
                Text("Prueba de 30 minutos (en un parque o una plaza)", fontWeight = FontWeight.Bold)
                listOf(
                    "1. Juntos 2 minutos, quietos: marca «Juntos».",
                    "2. Uno se aleja contando pasos (1 paso ≈ 0,75 m): marca 5, 10, 20 y 40 m al llegar a cada uno.",
                    "3. A 20–40 m prueba la baliza de luz y «Medir con sonido».",
                    "4. Separaos 100–200 m sin mirar y buscaos con la app. Marca «Lo veo» al verle y «Juntos» al llegar.",
                    "5. Repetidlo donde haya gente o estructuras metálicas, y de noche.",
                ).forEach { Text(it, fontSize = 13.sp) }
            }
            if (files.isNotEmpty()) {
                Text("Grabaciones", fontWeight = FontWeight.Bold)
                files.take(10).forEach { f ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, fontSize = 13.sp)
                            Text("%.1f MB".format(f.length() / 1e6), color = FaroColors.Muted, fontSize = 12.sp)
                        }
                        TextButton({ share(f) }) { Text("Compartir") }
                        TextButton({ if (st == null || !f.name.equals(st?.file)) f.delete(); tick++ }) { Text("Borrar") }
                    }
                }
                Text("Las grabaciones contienen vuestras ubicaciones y no salen del móvil salvo que las compartas.", color = FaroColors.Muted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// =========================================================================== asesor de compras

@Composable
fun AdvisorScreen(repo: FaroRepository, a: UiActions) {
    val context = LocalContext.current
    val phone = remember {
        val pm = context.packageManager
        val sm = context.getSystemService(SensorManager::class.java)
        Advisor.Phone(
            uwb = pm.hasSystemFeature("android.hardware.uwb"),
            rtt = com.faro.app.data.Recorder.hasWifiRtt(pm),
            aware = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE),
            baro = sm?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null,
            gyro = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null,
            l5 = repo.fusion.seenL5, carrier = repo.fusion.seenCarrier,
        )
    }
    fun yn(b: Boolean?) = when (b) { true -> "✅"; false -> "❌"; null -> "❔" }
    Page("¿Qué comprar?", onBack = { a.navigate(Screen.More) }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("scroll"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box2 {
                Text("Tu móvil", fontWeight = FontWeight.Bold)
                Text("${yn(phone.uwb)} UWB (distancia al cm y flecha a < 10 m)", fontSize = 13.sp)
                Text("${yn(phone.rtt)} Wi‑Fi RTT (distancia ±1–2 m)", fontSize = 13.sp)
                Text("${yn(phone.aware)} Wi‑Fi Aware (radio directa entre móviles)", fontSize = 13.sp)
                Text("${yn(phone.baro)} Barómetro (diferencia de altura)", fontSize = 13.sp)
                Text("${yn(phone.gyro)} Giroscopio (estabiliza la cámara para la baliza)", fontSize = 13.sp)
                Text("${yn(phone.l5)} GPS de doble frecuencia (L5)", fontSize = 13.sp)
                Text("${yn(phone.carrier)} Fase de la portadora GPS (suavizado fino)", fontSize = 13.sp)
                if (phone.l5 == null) Text("❔ = aún no lo sé: abre una búsqueda un minuto al aire libre y vuelve.", color = FaroColors.Muted, fontSize = 12.sp)
            }
            Box2 {
                Text("Cómo se calculan las mejoras", fontWeight = FontWeight.Bold)
                Text("Simulador de festival con el código real de Faro: 40 búsquedas por zona, mismas personas y mismo azar; solo cambia el aparato. " +
                    "Se compara con no comprar nada (Faro 3.1 en dos móviles de gama media). Es una simulación, no una medición en un festival.",
                    color = FaroColors.Muted, fontSize = 12.sp)
            }
            Advisor.ranked(phone).forEach { (item, note) ->
                Box2 {
                    Text("${item.emoji} ${item.name}", fontWeight = FontWeight.Bold)
                    Text(item.price + when (item.needs) { Advisor.Needs.BOTH -> " · hace falta uno cada uno"; Advisor.Needs.ONE -> " · basta con el que hace de baliza"; else -> "" },
                        color = FaroColors.Neon, fontSize = 13.sp)
                    note?.let { Text(it, color = FaroColors.Lime, fontSize = 13.sp) }
                    Text(item.what, fontSize = 13.sp)
                    ImproveRow("Delante del escenario", Advisor.BASELINE.stage, item.result.stage, 300)
                    ImproveRow("Entre barras y torres", Advisor.BASELINE.structures, item.result.structures, 300)
                    ImproveRow("Lejos, sin cobertura", Advisor.BASELINE.far, item.result.far, 900)
                    Text(item.why, color = FaroColors.Muted, fontSize = 12.sp)
                    Text("Cómo usarlo: " + item.how, fontSize = 12.sp)
                    Text("Fiabilidad: " + item.confidence.label, color = if (item.confidence == Advisor.Confidence.LOW) FaroColors.Amber else FaroColors.Muted, fontSize = 12.sp)
                }
            }
            Box2 {
                Text("Gratis", fontWeight = FontWeight.Bold)
                Advisor.FREE_TIPS.forEach { Text(it, fontSize = 13.sp) }
            }
            Text("Precios orientativos de tiendas en noviembre de 2026.", color = FaroColors.Muted, fontSize = 12.sp)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ImproveRow(label: String, base: Pair<Int, Int>, with: Pair<Int, Int>, max: Int) {
    fun t(s: Int) = if (s >= max) "—" else if (s >= 120) "%d min".format((s + 30) / 60) else "$s s"
    val better = with.first > base.first || (with.first == base.first && with.second < base.second - 10)
    val worse = with.first < base.first - 3
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text("${base.first} % → ${with.first} %  (mediana ${t(base.second)} → ${t(with.second)})", fontSize = 12.sp,
            color = if (better) FaroColors.Lime else if (worse) FaroColors.Amber else FaroColors.Muted, fontWeight = if (better) FontWeight.Bold else FontWeight.Normal)
    }
}

// =========================================================================== privacidad

@Composable
fun PrivacyScreen(onBack: () -> Unit) {
    Page("Privacidad", onBack = onBack) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("scroll"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            com.faro.app.core.Legal.PRIVACY.forEach { s ->
                Box2 {
                    Text(s.title, fontWeight = FontWeight.Bold)
                    Text(s.body, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
