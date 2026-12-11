package com.faro.app.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.faro.app.core.Act
import com.faro.app.core.Expenses
import com.faro.app.core.Geo
import com.faro.app.core.Lineup
import com.faro.app.core.LineupParser
import com.faro.app.core.PoiType
import com.faro.app.core.Places
import com.faro.app.core.untilText
import com.faro.app.data.CheckItem
import com.faro.app.data.FaroRepository
import com.faro.app.data.MedicalCard
import com.faro.app.service.FaroService
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

// ================================================================ navegación inferior

val MAIN_TABS = listOf(Screen.Home, Screen.Lineup, Screen.Map, Screen.Messages, Screen.More)

@Composable
fun BottomBar(current: Screen, unread: Boolean, onSelect: (Screen) -> Unit) {
    NavigationBar(containerColor = FaroColors.Surface) {
        val items = listOf(
            Triple(Screen.Home, Icons.Filled.Home, "Inicio"),
            Triple(Screen.Lineup, Icons.Filled.MusicNote, "Cartel"),
            Triple(Screen.Map, Icons.Filled.Map, "Mapa"),
            Triple(Screen.Messages, Icons.AutoMirrored.Filled.Chat, "Mensajes"),
            Triple(Screen.More, Icons.Filled.Menu, "Más"),
        )
        items.forEach { (s, icon, label) ->
            NavigationBarItem(
                modifier = Modifier.testTag("nav_$label"),
                selected = current == s,
                onClick = { onSelect(s) },
                icon = {
                    Box {
                        Icon(icon, contentDescription = label)
                        if (s == Screen.Messages && unread) Box(Modifier.size(9.dp).clip(CircleShape).background(FaroColors.Magenta).align(Alignment.TopEnd))
                    }
                },
                label = { Text(label, fontSize = 11.sp) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = FaroColors.Bg, indicatorColor = FaroColors.Neon,
                    unselectedIconColor = FaroColors.Muted, selectedTextColor = FaroColors.Neon, unselectedTextColor = FaroColors.Muted,
                ),
            )
        }
    }
}

// ================================================================ "Más"

@Composable
fun MoreScreen(repo: FaroRepository, a: UiActions) {
    val sos by repo.fest.mySos.collectAsStateWithLifecycle()
    Page("Más") {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("scroll"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val items = listOf(
                Triple("🚨", "Seguridad", "SOS, «llegué bien», ficha médica y recordatorios") to Screen.Safety,
                Triple("💶", "Gastos, lista y pulsera", "Quién debe a quién, qué hay que llevar, saldo cashless") to Screen.Expenses,
                Triple("📸", "Fotos y resumen", "Fotos con ubicación, km andados, conciertos vistos, Spotify") to Screen.Summary,
                Triple("👥", "Tu grupo", "Invitar por QR o WhatsApp") to Screen.Group,
                Triple("✅", "Puesta a punto", "Permisos y batería") to Screen.Guide,
                Triple("🛒", "¿Qué comprar para más precisión?", "Lo que tiene tu móvil y cuánto mejora cada aparato") to Screen.Advisor,
                Triple("⏺️", "Modo registro", "Graba una prueba real para mejorar la precisión") to Screen.Record,
                Triple("⚙️", "Ajustes", "Radios, LoRa, SMS, diagnóstico") to Screen.Settings,
            )
            if (sos) Text("🆘 Tu SOS está activo", color = FaroColors.Danger, fontWeight = FontWeight.Bold)
            items.forEach { (t, s) ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(FaroColors.Surface).clickable { a.navigate(s) }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(t.first, fontSize = 28.sp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.second, fontWeight = FontWeight.Bold)
                        Text(t.third, color = FaroColors.Muted, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

// ================================================================ cartel

private val dayFmt = { d: LocalDate -> d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale("es")).replaceFirstChar { it.uppercase() } + " " + d.dayOfMonth }
private fun hm(t: LocalDateTime) = "%02d:%02d".format(t.hour, t.minute)

@Composable
fun LineupScreen(repo: FaroRepository, a: UiActions) {
    val fest = repo.fest
    val lineup by fest.lineup.collectAsStateWithLifecycle()
    val favs by fest.favs.collectAsStateWithLifecycle()
    val gfavs by fest.groupFavs.collectAsStateWithLifecycle()
    val friends by repo.friends.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }
    var importOpen by remember { mutableStateOf(false) }
    val now = LocalDateTime.now()

    Page(lineup?.festival ?: "Cartel", actions = {
        if (lineup != null) {
            TextButton({ a.shareLineup() }) { Text("Compartir") }
            TextButton({ importOpen = true }) { Text("Cambiar") }
        }
    }) {
        val l = lineup
        if (l == null) {
            LineupEmpty(repo, a) { importOpen = true }
        } else {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Ahora", "Cartel", "Mi horario", "Grupo").forEachIndexed { i, t ->
                        Text(
                            t, fontWeight = FontWeight.Bold, fontSize = 14.sp, textAlign = TextAlign.Center,
                            color = if (tab == i) FaroColors.Bg else FaroColors.Text,
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (tab == i) FaroColors.Neon else FaroColors.SurfaceHi)
                                .clickable { tab = i }.padding(vertical = 10.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                when (tab) {
                    0 -> NowTab(l, favs, gfavs, friends, now, repo, a)
                    1 -> FullLineupTab(l, favs, gfavs, friends, now, repo)
                    2 -> MyScheduleTab(l, favs, gfavs, friends, now, repo, a)
                    else -> GroupTab(l, favs, gfavs, friends, repo)
                }
            }
        }
    }
    if (importOpen) ImportLineupDialog(repo, a) { importOpen = false }
}

@Composable
private fun LineupEmpty(repo: FaroRepository, a: UiActions, onImport: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("🎶", fontSize = 48.sp)
        Text("Añade el cartel de tu festival", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Con el cartel tendrás tu horario, avisos 15 min antes de cada concierto, choques de horario y verás a qué conciertos va tu grupo. Todo funciona sin conexión.",
            color = FaroColors.Muted,
        )
        Button(onImport, Modifier.fillMaxWidth().height(52.dp)) { Text("Importar cartel") }
        Text("Si alguien del grupo ya lo tiene, que te lo comparta (Cartel → Compartir) y ábrelo con Faro.", color = FaroColors.Muted, fontSize = 13.sp)
        OutlinedButton({ repo.fest.setLineup(LineupParser.sample(LocalDate.now())); a.toast("Cartel de ejemplo cargado") }, Modifier.fillMaxWidth()) {
            Text("Probar con un cartel de ejemplo")
        }
    }
}

@Composable
private fun ActRow(act: Act, fav: Boolean, who: List<String>, now: LocalDateTime, clash: Boolean, onFav: () -> Unit, extra: (@Composable () -> Unit)? = null) {
    val live = act.isOnAt(now)
    val past = act.end.isBefore(now)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (live) FaroColors.Neon.copy(alpha = 0.12f) else FaroColors.Surface)
            .border(1.dp, if (clash && fav) FaroColors.Amber else Color.Transparent, RoundedCornerShape(14.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(56.dp)) {
            Text(hm(act.start), fontWeight = FontWeight.Bold, color = if (past) FaroColors.Muted else FaroColors.Text)
            Text(hm(act.end), color = FaroColors.Muted, fontSize = 12.sp)
        }
        Column(Modifier.weight(1f)) {
            Text(act.artist, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = if (past) FaroColors.Muted else FaroColors.Text)
            Text(
                act.stage + (if (live) " · 🔴 EN DIRECTO" else "") + (if (clash && fav) " · ⚠ choca" else ""),
                color = if (live) FaroColors.Neon else FaroColors.Muted, fontSize = 12.sp,
            )
            if (who.isNotEmpty()) Text("👥 " + who.joinToString(", "), color = FaroColors.Lime, fontSize = 12.sp)
            extra?.invoke()
        }
        Text(
            if (fav) "★" else "☆", fontSize = 28.sp, color = if (fav) FaroColors.Amber else FaroColors.Muted,
            modifier = Modifier.clickable(onClick = onFav).padding(6.dp),
        )
    }
}

private fun whoNames(actId: Int, gfavs: Map<Int, Set<Int>>, friends: List<com.faro.app.core.Friend>, myId: Int) =
    gfavs[actId].orEmpty().filter { it != myId }.map { id -> friends.firstOrNull { it.memberId == id }?.name ?: "nº $id" }

@Composable
private fun NowTab(l: Lineup, favs: Set<Int>, gfavs: Map<Int, Set<Int>>, friends: List<com.faro.app.core.Friend>, now: LocalDateTime, repo: FaroRepository, a: UiActions) {
    val clashes = remember(l, favs) { l.clashes(favs).flatMap { it.toList() }.map { it.id }.toSet() }
    LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val nextMine = l.acts.filter { it.id in favs && it.end.isAfter(now) }.minByOrNull { it.start }
        nextMine?.let { act ->
            item {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(FaroColors.Magenta.copy(alpha = 0.15f)).padding(14.dp)) {
                    Text(if (act.isOnAt(now)) "Tu concierto, ahora" else "Tu próximo concierto · ${untilText(now, act.start)}", color = FaroColors.Magenta, fontWeight = FontWeight.Bold)
                    Text(act.artist, style = MaterialTheme.typography.headlineMedium)
                    Text("${act.stage} · ${hm(act.start)}–${hm(act.end)}", color = FaroColors.Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton({ repo.fest.announceGoing(act.id); a.startService(null); a.toast("Avisado al grupo") }) { Text("📣 Aviso que voy") }
                        stageTarget(repo, act.stage)?.let { t -> TextButton({ a.navigate(Screen.FindSpot(t.id)) }) { Text("🧭 Llévame") } }
                    }
                }
            }
        }
        item { Text("Ahora en cada escenario", style = MaterialTheme.typography.titleMedium) }
        items(l.nowAndNext(now)) { (stage, cur, next) ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(FaroColors.Surface).padding(12.dp)) {
                Text(stage, color = FaroColors.Neon, fontWeight = FontWeight.Bold)
                Text(cur?.let { "🔴 ${it.artist} · hasta ${hm(it.end)}" } ?: "— nada ahora —", fontSize = 16.sp)
                next?.let { Text("Después: ${it.artist} · ${untilText(now, it.start)}", color = FaroColors.Muted, fontSize = 13.sp) }
            }
        }
        item { Spacer(Modifier.height(4.dp)) }
        if (clashes.isNotEmpty()) item {
            Text("⚠ Tienes ${clashes.size / 2} choque(s) en tu horario: míralo en «Mi horario».", color = FaroColors.Amber)
        }
    }
}

@Composable
private fun FullLineupTab(l: Lineup, favs: Set<Int>, gfavs: Map<Int, Set<Int>>, friends: List<com.faro.app.core.Friend>, now: LocalDateTime, repo: FaroRepository) {
    val days = l.days
    var day by remember(l) { mutableStateOf(days.firstOrNull { it == now.toLocalDate() || (now.hour < 7 && it == now.toLocalDate().minusDays(1)) } ?: days.firstOrNull()) }
    var stage by remember(l) { mutableStateOf<String?>(null) }
    val clashes = remember(l, favs) { l.clashes(favs).flatMap { it.toList() }.map { it.id }.toSet() }
    Column {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            days.forEach { d -> SmallChip(dayFmt(d), d == day) { day = d } }
            Spacer(Modifier.width(10.dp))
            SmallChip("Todos", stage == null) { stage = null }
            l.stages.forEach { s -> SmallChip(s, stage == s) { stage = s } }
        }
        LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(l.acts.filter { it.day == day && (stage == null || it.stage == stage) }.sortedBy { it.start }, key = { it.id }) { act ->
                ActRow(act, act.id in favs, whoNames(act.id, gfavs, friends, repo.memberId), now, act.id in clashes, { repo.fest.toggleFav(act.id) })
            }
        }
    }
}

@Composable
private fun MyScheduleTab(l: Lineup, favs: Set<Int>, gfavs: Map<Int, Set<Int>>, friends: List<com.faro.app.core.Friend>, now: LocalDateTime, repo: FaroRepository, a: UiActions) {
    val mine = l.acts.filter { it.id in favs }.sortedBy { it.start }
    val clashes = remember(l, favs) { l.clashes(favs) }
    val clashIds = clashes.flatMap { it.toList() }.map { it.id }.toSet()
    LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (mine.isEmpty()) item { Text("Marca conciertos con ☆ en «Cartel» y aparecerán aquí. Te avisaré ${repo.fest.reminderMinutes} min antes.", color = FaroColors.Muted) }
        clashes.forEach { (x, y) ->
            item {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(FaroColors.Amber.copy(alpha = 0.12f)).padding(12.dp)) {
                    Text("⚠ Choque: ${x.artist} y ${y.artist}", color = FaroColors.Amber, fontWeight = FontWeight.Bold)
                    Text("${x.stage} ${hm(x.start)}–${hm(x.end)}  vs  ${y.stage} ${hm(y.start)}–${hm(y.end)}", color = FaroColors.Muted, fontSize = 12.sp)
                    TextButton({
                        repo.fest.createPoll(x.artist.take(20), y.artist.take(20), x.id, y.id); a.startService(null); a.toast("Votación enviada al grupo")
                    }) { Text("📊 Que vote el grupo") }
                }
            }
        }
        var lastDay: LocalDate? = null
        mine.forEach { act ->
            if (act.day != lastDay) { lastDay = act.day; item(key = "d${act.day}") { Text(dayFmt(act.day), style = MaterialTheme.typography.titleMedium) } }
            item(key = act.id) {
                ActRow(act, true, whoNames(act.id, gfavs, friends, repo.memberId), now, act.id in clashIds, { repo.fest.toggleFav(act.id) }) {
                    if (!act.end.isBefore(now)) TextButton({ repo.fest.announceGoing(act.id); a.startService(null); a.toast("Avisado al grupo") }, contentPadding = PaddingValues(0.dp)) {
                        Text("📣 Aviso que voy", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupTab(l: Lineup, favs: Set<Int>, gfavs: Map<Int, Set<Int>>, friends: List<com.faro.app.core.Friend>, repo: FaroRepository) {
    val me = repo.memberId
    val together = l.acts.filter { a -> val n = gfavs[a.id].orEmpty().count { it != me } + (if (a.id in favs) 1 else 0); n >= 2 }.sortedBy { it.start }
    val now = LocalDateTime.now()
    LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(
                "Dónde coincidís: conciertos marcados por 2 o más del grupo. Los favoritos se comparten solos por Bluetooth, malla, internet o LoRa.",
                color = FaroColors.Muted, fontSize = 13.sp,
            )
        }
        if (together.isEmpty()) item { Text("Todavía no coincidís en ninguno.", color = FaroColors.Muted) }
        items(together, key = { it.id }) { act ->
            val names = (if (act.id in favs) listOf("tú") else emptyList()) + whoNames(act.id, gfavs, friends, me)
            Column {
                Text(dayFmt(act.day), color = FaroColors.Muted, fontSize = 12.sp)
                ActRow(act, act.id in favs, names, now, false, { repo.fest.toggleFav(act.id) })
            }
        }
    }
}

@Composable
private fun SmallChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text, fontSize = 13.sp, color = if (selected) FaroColors.Bg else FaroColors.Text,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (selected) FaroColors.Neon else FaroColors.SurfaceHi).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

fun stageTarget(repo: FaroRepository, stage: String): Places.Target? =
    repo.fest.targets(repo.spots.value).firstOrNull { it.type == PoiType.STAGE && Act.norm(it.label).contains(Act.norm(stage)) }

@Composable
private fun ImportLineupDialog(repo: FaroRepository, a: UiActions, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val preview = remember(text) { if (text.isBlank()) null else LineupParser.parse(text) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        text = runCatching { context.contentResolver.openInputStream(uri)!!.bufferedReader().readText() }.getOrDefault("")
    }
    var engineInfo by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableStateOf(repo.prefs.geminiKey) }
    var model by remember { mutableStateOf(repo.prefs.geminiModel) }
    var showKey by remember { mutableStateOf(false) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val r = PosterReader.read(context, uri, repo.prefs.geminiKey, repo.prefs.geminiModel) { engineInfo = it }
            busy = false
            if (r == null) { engineInfo = null; a.toast("No se pudo leer la foto") }
            else { text = r.text; engineInfo = "Leído con: ${r.engine.label}. Revísalo antes de importar." }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Importar cartel") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton({ filePicker.launch("*/*") }, Modifier.weight(1f)) { Text("📄 Archivo", maxLines = 1) }
                    OutlinedButton({ photoPicker.launch("image/*") }, Modifier.weight(1f)) { Text("📷 Foto", maxLines = 1) }
                }
                if (busy) Text(engineInfo ?: "Leyendo la foto…", color = FaroColors.Neon)
                else engineInfo?.let { Text(it, color = FaroColors.Lime, fontSize = 12.sp) }
                TextButton({ showKey = !showKey }) { Text(if (showKey) "Ocultar IA en la nube" else "⚙ IA en la nube (opcional, gratis)", fontSize = 12.sp) }
                if (showKey) {
                    Text(
                        "Si tu móvil no tiene IA propia, pega una clave gratuita de aistudio.google.com (Google AI Studio → Get API key). " +
                            "Solo se usa al leer la foto, con datos, y la clave se queda en tu móvil.",
                        color = FaroColors.Muted, fontSize = 12.sp,
                    )
                    OutlinedTextField(key, { key = it; repo.prefs.geminiKey = it }, label = { Text("Clave de Gemini API") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(model, { model = it; repo.prefs.geminiModel = it }, label = { Text("Modelo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                Text(
                    "O pega/escribe el texto. Formato: una línea con el día (p. ej. «Viernes 10/07/2026») y debajo «22:00-23:30 Artista @ Escenario». Revisa el texto si viene de una foto.",
                    color = FaroColors.Muted, fontSize = 12.sp,
                )
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().height(200.dp), placeholder = { Text("Viernes 10/07/2026\n22:00-23:30 Artista @ Principal") })
                when {
                    preview != null -> Text("✓ ${preview.acts.size} conciertos · ${preview.days.size} días · ${preview.stages.size} escenarios", color = FaroColors.Lime)
                    text.isNotBlank() -> Text("No reconozco el formato todavía.", color = FaroColors.Amber)
                }
            }
        },
        confirmButton = {
            TextButton({
                val p = preview ?: return@TextButton
                scope.launch { repo.fest.setLineup(p); a.toast("Cartel importado: ${p.acts.size} conciertos"); onDismiss() }
            }, enabled = preview != null) { Text("Importar") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}

// ================================================================ "Lo más cercano"

@Composable
fun NearestRow(repo: FaroRepository, a: UiActions) {
    val spots by repo.spots.collectAsStateWithLifecycle()
    val lineup by repo.fest.lineup.collectAsStateWithLifecycle()
    val fix by repo.myFix.collectAsStateWithLifecycle()
    val targets = remember(spots, lineup) { repo.fest.targets(spots) }
    val types = PoiType.entries.filter { t -> targets.any { it.type == t } && t != PoiType.OTHER }
    if (types.isEmpty()) return
    Column {
        Text("Lo más cercano", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            types.forEach { t ->
                SmallChip("${t.emoji} ${t.label}", false) {
                    val f = fix ?: run { a.toast("Esperando al GPS…"); return@SmallChip }
                    Places.nearest(targets, t, f.lat, f.lon)?.let { (tg, _) -> a.navigate(Screen.FindSpot(tg.id)) }
                }
            }
        }
    }
}

// ================================================================ SOS (mantener pulsado)

@Composable
fun SosButton(repo: FaroRepository, a: UiActions, modifier: Modifier = Modifier) {
    val active by repo.fest.mySos.collectAsStateWithLifecycle()
    var pressing by remember { mutableStateOf(false) }
    val progress by animateFloatAsState(if (pressing) 1f else 0f, tween(if (pressing) 2000 else 150), label = "sos")
    LaunchedEffect(progress) {
        if (progress >= 1f && pressing) {
            pressing = false
            val f = repo.myFix.value
            repo.fest.triggerSos(f?.lat, f?.lon)
            repo.setMode(com.faro.app.core.Mode.SEARCH)
            a.startService(FaroService.ACTION_SOS)
            a.toast("SOS enviado a tu grupo")
        }
    }
    if (active) {
        Row(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(FaroColors.Danger).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("🆘 SOS ACTIVO: tu grupo te está buscando", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton({ repo.fest.cancelSos(); a.startService(null) }) { Text("Estoy bien", color = Color.White) }
        }
        return
    }
    Box(
        modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(18.dp)).background(FaroColors.Danger.copy(alpha = 0.18f))
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(); pressing = true
                    waitForUpOrCancellation(); pressing = false
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth(progress).height(52.dp).background(FaroColors.Danger))
        Text(
            if (pressing) "Sigue pulsando…" else "🆘 SOS · mantén pulsado 2 s", color = Color.White, fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        )
    }
}

// ================================================================ seguridad

@Composable
fun SafetyScreen(repo: FaroRepository, a: UiActions) {
    val fest = repo.fest
    val med by fest.medical.collectAsStateWithLifecycle()
    val sos by fest.sos.collectAsStateWithLifecycle()
    val friends by repo.friends.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var m by remember(med) { mutableStateOf(med) }
    var hydrate by remember { mutableStateOf(fest.hydrationReminders) }
    var remMin by remember { mutableStateOf(fest.reminderMinutes.toString()) }
    var contacts by remember { mutableStateOf(fest.emergencyContacts) }
    var iceName by remember { mutableStateOf("") }
    var icePhone by remember { mutableStateOf("") }

    Page("Seguridad", onBack = { fest.setMedical(m); a.navigate(Screen.More) }) {
        Column(Modifier.testTag("scroll").verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            sos.keys.forEach { id ->
                val name = friends.firstOrNull { it.memberId == id }?.name ?: "nº $id"
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(FaroColors.Danger).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("🆘 $name necesita ayuda", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton({ a.navigate(Screen.FindFriend(id)) }) { Text("Ir", color = Color.White) }
                    TextButton({ fest.clearSos(id) }) { Text("✕", color = Color.White) }
                }
            }
            SosButton(repo, a)
            Text(
                "El SOS avisa a todo tu grupo por todos los canales (Bluetooth, malla, Wi‑Fi Aware, LoRa, internet" + (if (com.faro.app.BuildConfig.SMS_DIRECT) " y SMS si lo tienes activado), " else "), ") +
                    "les suena una alarma y su Faro pasa a modo Buscar hacia ti.",
                color = FaroColors.Muted, fontSize = 13.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ context.startActivity(Intent(Intent.ACTION_DIAL, "tel:112".toUri())) }, Modifier.weight(1f)) { Text("📞 Llamar al 112") }
                Button({ fest.arrived(); a.startService(null); a.toast("Tu grupo sabrá que has llegado bien") }, Modifier.weight(1f)) { Text("🏠 Llegué bien") }
            }

            HorizontalDivider(color = FaroColors.SurfaceHi)
            Text("Contactos de emergencia", style = MaterialTheme.typography.titleMedium)
            Text(
                "Personas de confianza (no hace falta que tengan Faro). " + if (com.faro.app.BuildConfig.SMS_DIRECT)
                    "Si activas el SOS reciben un SMS con tu ubicación en Google Maps y actualizaciones cada 2 min o cuando te muevas, durante 90 min o hasta que pulses «Estoy bien»."
                    else "Si activas el SOS, Faro te prepara un SMS para ellos con tu ubicación en Google Maps (solo tienes que pulsar enviar) y te ofrece uno nuevo si te mueves.",
                color = FaroColors.Muted, fontSize = 13.sp,
            )
            contacts.forEach { (n, ph) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("📞 $n · $ph", Modifier.weight(1f))
                    TextButton({ contacts = contacts - (n to ph); fest.emergencyContacts = contacts }) { Text("✕", color = FaroColors.Muted) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(iceName, { iceName = it.take(20) }, Modifier.weight(0.45f), label = { Text("Nombre") }, singleLine = true)
                OutlinedTextField(icePhone, { icePhone = it.filter { c -> c.isDigit() || c == '+' }.take(16) }, Modifier.weight(0.55f), label = { Text("Teléfono") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
            }
            OutlinedButton({
                if (icePhone.length < 6) { a.toast("Teléfono no válido"); return@OutlinedButton }
                contacts = contacts + (iceName.ifBlank { "Contacto" } to icePhone); fest.emergencyContacts = contacts
                iceName = ""; icePhone = ""
                if (com.faro.app.BuildConfig.SMS_DIRECT) a.requestPermission(android.Manifest.permission.SEND_SMS)
            }, Modifier.fillMaxWidth()) { Text("Añadir contacto de emergencia") }
            if (!com.faro.app.BuildConfig.SMS_DIRECT) Text(
                "Al activar el SOS, tus amigos del grupo lo reciben al momento. A tus contactos de emergencia les llega por SMS: " +
                    "Faro te deja el mensaje con tu ubicación preparado en la notificación y solo tienes que pulsar enviar.",
                color = FaroColors.Muted, fontSize = 13.sp,
            )
            Text(
                "Con el móvil bloqueado: en la notificación de Faro pulsa «🆘 SOS» y luego «CONFIRMAR». También puedes añadir el botón «SOS Faro» " +
                    "a los ajustes rápidos (desliza dos veces desde arriba → editar) y tocarlo dos veces.",
                color = FaroColors.Muted, fontSize = 13.sp,
            )

            HorizontalDivider(color = FaroColors.SurfaceHi)
            Text("Recordatorios", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Agua y crema solar")
                    Text("Cada ~1 h 40 entre las 12:00 y las 00:00", color = FaroColors.Muted, fontSize = 13.sp)
                }
                Switch(hydrate, { hydrate = it; fest.hydrationReminders = it })
            }
            OutlinedTextField(
                remMin, { v -> remMin = v.filter(Char::isDigit).take(2); remMin.toIntOrNull()?.let { if (it in 1..90) { fest.reminderMinutes = it; com.faro.app.data.Reminders.schedule(context, fest) } } },
                label = { Text("Avisar antes de mis conciertos (min)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )

            HorizontalDivider(color = FaroColors.SurfaceHi)
            Text("Ficha médica", style = MaterialTheme.typography.titleMedium)
            Text("Solo se guarda en tu móvil. Puedes mostrarla en la pantalla de bloqueo para que la vea un sanitario.", color = FaroColors.Muted, fontSize = 13.sp)
            listOf(
                Triple("Nombre", m.name) { v: String -> m = m.copy(name = v) },
                Triple("Alergias", m.allergies) { v: String -> m = m.copy(allergies = v) },
                Triple("Medicación", m.meds) { v: String -> m = m.copy(meds = v) },
                Triple("Grupo sanguíneo", m.blood) { v: String -> m = m.copy(blood = v) },
                Triple("Contacto de emergencia", m.iceName) { v: String -> m = m.copy(iceName = v) },
                Triple("Teléfono de emergencia", m.icePhone) { v: String -> m = m.copy(icePhone = v) },
                Triple("Otras notas", m.notes) { v: String -> m = m.copy(notes = v) },
            ).forEach { (label, value, set) ->
                OutlinedTextField(value, set, label = { Text(label) }, singleLine = label != "Otras notas", modifier = Modifier.fillMaxWidth())
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Mostrar en la pantalla de bloqueo", Modifier.weight(1f))
                Switch(m.onLockScreen, { m = m.copy(onLockScreen = it); fest.setMedical(m); a.startService(null) })
            }
            Button({ fest.setMedical(m); a.startService(null); a.toast("Ficha guardada") }, Modifier.fillMaxWidth()) { Text("Guardar ficha") }
        }
    }
}

// ================================================================ gastos, lista, pulsera

@Composable
fun ExpensesScreen(repo: FaroRepository, a: UiActions) {
    var tab by remember { mutableIntStateOf(0) }
    Page("Gastos y lista", onBack = { a.navigate(Screen.More) }) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Gastos del grupo", "Lista", "Mi pulsera").forEachIndexed { i, t ->
                    Text(
                        t, fontWeight = FontWeight.Bold, fontSize = 14.sp, textAlign = TextAlign.Center,
                        color = if (tab == i) FaroColors.Bg else FaroColors.Text,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (tab == i) FaroColors.Neon else FaroColors.SurfaceHi)
                            .clickable { tab = i }.padding(vertical = 10.dp),
                    )
                }
            }
            when (tab) {
                0 -> GroupExpenses(repo, a)
                1 -> Checklist(repo, a)
                else -> Wallet(repo, a)
            }
        }
    }
}

@Composable
private fun GroupExpenses(repo: FaroRepository, a: UiActions) {
    val list by repo.fest.expenses.collectAsStateWithLifecycle()
    val friends by repo.friends.collectAsStateWithLifecycle()
    var amount by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    // Participantes: 0 = yo. null = todavía no tocado (todos)
    var chosen by remember { mutableStateOf<Set<Int>?>(null) }
    val everyone = (listOf(0) + friends.map { it.memberId }).toSet()
    val parts = chosen ?: everyone
    fun name(id: Int) = if (id == 0) "Tú" else friends.firstOrNull { it.memberId == id }?.name ?: "nº $id"
    val balances = Expenses.balances(list)
    val transfers = Expenses.settle(balances)
    LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(Modifier.clip(RoundedCornerShape(16.dp)).background(FaroColors.Surface).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Pagué algo", fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(amount, { amount = it.take(8) }, Modifier.weight(0.4f), label = { Text("€") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    OutlinedTextField(desc, { desc = it.take(9) }, Modifier.weight(0.6f), label = { Text("Concepto") }, singleLine = true)
                }
                Text("¿Entre quiénes? (toca para quitar o poner)", color = FaroColors.Muted, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    everyone.forEach { id ->
                        SmallChip((if (id in parts) "✓ " else "") + name(id), id in parts) {
                            chosen = if (id in parts) parts - id else parts + id
                        }
                    }
                }
                Button({
                    val c = Expenses.parseAmount(amount) ?: run { a.toast("Importe no válido"); return@Button }
                    if (parts.isEmpty()) { a.toast("Elige al menos a una persona"); return@Button }
                    repo.fest.addExpense(c, desc.ifBlank { "Gasto" }, parts); amount = ""; desc = ""; chosen = null; a.startService(null)
                }, Modifier.fillMaxWidth()) { Text("Añadir y avisar (entre ${parts.size})") }
                Text("Cada uno ve exactamente el mismo reparto; se sincroniza sin cobertura. Si te equivocas, bórralo y se borra en todos.", color = FaroColors.Muted, fontSize = 12.sp)
            }
        }
        if (transfers.isNotEmpty()) {
            item { Text("Para quedar en paz", style = MaterialTheme.typography.titleMedium) }
            items(transfers) { t ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${name(t.from)} → ${name(t.to)}: ${Expenses.format(t.cents)}", Modifier.weight(1f), fontWeight = FontWeight.Bold,
                        color = if (t.from == 0) FaroColors.Amber else if (t.to == 0) FaroColors.Lime else FaroColors.Text)
                    if (t.from == 0) TextButton({ repo.fest.markPaid(t.to, t.cents, name(t.to)); a.startService(null) }) { Text("Ya pagué") }
                }
            }
            item {
                TextButton({
                    a.shareText(
                        "💶 Cuentas del festival:\n" + transfers.joinToString("\n") { "${name(it.from)} → ${name(it.to)}: ${Expenses.format(it.cents)}" },
                        "Compartir cuentas",
                    )
                }) { Text("Compartir por WhatsApp") }
            }
        }
        item { Text("Gastos", style = MaterialTheme.typography.titleMedium) }
        if (list.isEmpty()) item { Text("Sin gastos todavía.", color = FaroColors.Muted) }
        items(list.sortedByDescending { it.atMs }, key = { it.id }) { e ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${e.desc} · ${Expenses.format(e.cents)}")
                    Text("Pagó ${name(e.payer)} · entre ${e.participants.size}", color = FaroColors.Muted, fontSize = 12.sp)
                }
                if (e.payer == 0) TextButton({ repo.fest.removeExpense(e.id) }) { Text("Borrar", color = FaroColors.Muted) }
            }
        }
    }
}

@Composable
private fun Checklist(repo: FaroRepository, a: UiActions) {
    val list by repo.fest.checklist.collectAsStateWithLifecycle()
    val friends by repo.friends.collectAsStateWithLifecycle()
    var newItem by remember { mutableStateOf("") }
    var assigning by remember { mutableStateOf<CheckItem?>(null) }
    fun name(id: Int?) = when (id) { null -> null; repo.memberId -> "yo"; else -> friends.firstOrNull { it.memberId == id }?.name ?: "nº $id" }
    LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(list, key = { it.id }) { c ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(c.done, { v -> repo.fest.setChecklist(list.map { if (it.id == c.id) it.copy(done = v) else it }) })
                Column(Modifier.weight(1f).clickable { assigning = c }) {
                    Text(c.text, color = if (c.done) FaroColors.Muted else FaroColors.Text)
                    Text(name(c.owner)?.let { "lo lleva: $it" } ?: "toca para asignar", color = FaroColors.Muted, fontSize = 12.sp)
                }
                TextButton({ repo.fest.setChecklist(list.filterNot { it.id == c.id }) }) { Text("✕", color = FaroColors.Muted) }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(newItem, { newItem = it.take(40) }, Modifier.weight(1f), label = { Text("Añadir") }, singleLine = true)
                TextButton({ if (newItem.isNotBlank()) { repo.fest.setChecklist(list + CheckItem(UUID.randomUUID().toString(), newItem.trim())); newItem = "" } }) { Text("+") }
            }
        }
        item {
            TextButton({
                a.shareText("🎒 Lista para el festival:\n" + list.joinToString("\n") { (if (it.done) "✅ " else "⬜ ") + it.text + (name(it.owner)?.let { n -> " ($n)" } ?: "") }, "Compartir lista")
            }) { Text("Compartir lista por WhatsApp") }
        }
    }
    assigning?.let { c ->
        AlertDialog(
            onDismissRequest = { assigning = null },
            title = { Text("¿Quién lleva «${c.text}»?") },
            text = {
                Column {
                    (listOf(repo.memberId to "Yo") + friends.map { it.memberId to it.name }).forEach { (id, n) ->
                        Text(n, Modifier.fillMaxWidth().clickable { repo.fest.setChecklist(list.map { if (it.id == c.id) it.copy(owner = id) else it }); assigning = null }.padding(12.dp))
                    }
                }
            },
            confirmButton = { TextButton({ assigning = null }) { Text("Cerrar") } },
        )
    }
}

@Composable
private fun Wallet(repo: FaroRepository, a: UiActions) {
    val list by repo.fest.wallet.collectAsStateWithLifecycle()
    var amount by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    val balance = list.sumOf { it.cents }
    LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("Saldo de la pulsera", color = FaroColors.Muted)
            Text(Expenses.format(balance), style = MaterialTheme.typography.displayLarge, color = if (balance >= 0) FaroColors.Lime else FaroColors.Danger)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(amount, { amount = it.take(8) }, Modifier.weight(0.4f), label = { Text("€") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(desc, { desc = it.take(20) }, Modifier.weight(0.6f), label = { Text("Qué") }, singleLine = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button({ Expenses.parseAmount(amount)?.let { repo.fest.addWallet(it, desc.ifBlank { "Recarga" }); amount = ""; desc = "" } ?: a.toast("Importe no válido") }, Modifier.weight(1f)) { Text("+ Recarga") }
                OutlinedButton({ Expenses.parseAmount(amount)?.let { repo.fest.addWallet(-it, desc.ifBlank { "Gasto" }); amount = ""; desc = "" } ?: a.toast("Importe no válido") }, Modifier.weight(1f)) { Text("− Gasto") }
            }
        }
        items(list.sortedByDescending { it.atMs }, key = { it.id }) { w ->
            Row { Text(w.desc, Modifier.weight(1f)); Text(Expenses.format(w.cents), color = if (w.cents >= 0) FaroColors.Lime else FaroColors.Text) }
        }
    }
}

// ================================================================ fotos y resumen

@Composable
fun SummaryScreen(repo: FaroRepository, a: UiActions) {
    val fest = repo.fest
    val context = LocalContext.current
    val memories by fest.memories.collectAsStateWithLifecycle()
    val walked by fest.walked.collectAsStateWithLifecycle()
    val lineup by fest.lineup.collectAsStateWithLifecycle()
    val favs by fest.favs.collectAsStateWithLifecycle()
    val messages by repo.messages.collectAsStateWithLifecycle()
    val now = LocalDateTime.now()
    val seen = lineup?.acts?.filter { it.id in favs && it.end.isBefore(now) }.orEmpty()
    val artists = lineup?.acts?.filter { it.id in favs }?.map { it.artist }?.distinct().orEmpty()
    var pendingPhoto by remember { mutableStateOf<File?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = pendingPhoto
        if (ok && f != null) { val fix = repo.myFix.value; fest.addMemory(f.absolutePath, fix?.lat, fix?.lon) } else f?.delete()
        pendingPhoto = null
    }
    Page("Fotos y resumen", onBack = { a.navigate(Screen.More) }) {
        LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat("🚶", "%.1f km".format(walked / 1000), "andados", Modifier.weight(1f))
                    Stat("🎤", "${seen.size}", "conciertos", Modifier.weight(1f))
                    Stat("📸", "${memories.size}", "fotos", Modifier.weight(1f))
                }
            }
            item {
                Button({
                    val dir = File(context.filesDir, "photos").apply { mkdirs() }
                    val f = File(dir, "IMG_${System.currentTimeMillis()}.jpg")
                    pendingPhoto = f
                    camera.launch(FileProvider.getUriForFile(context, context.packageName + ".files", f))
                }, Modifier.fillMaxWidth().height(52.dp)) { Text("📸 Hacer foto (se guarda dónde estabais)") }
            }
            if (memories.isNotEmpty()) item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    memories.sortedByDescending { it.atMs }.forEach { m ->
                        val bmp = remember(m.path) { runCatching { BitmapFactory.decodeFile(m.path, BitmapFactory.Options().apply { inSampleSize = 8 }) }.getOrNull() }
                        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size(110.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                    }
                }
            }
            if (seen.isNotEmpty()) {
                item { Text("Conciertos vistos", style = MaterialTheme.typography.titleMedium) }
                items(seen.sortedBy { it.start }) { act -> Text("• ${act.artist} · ${act.stage} · ${dayFmt(act.day)}") }
            }
            if (artists.isNotEmpty()) {
                item { Text("Tu playlist del festival", style = MaterialTheme.typography.titleMedium) }
                item {
                    Text(
                        "Spotify no deja crear listas sin iniciar sesión en su web, así que te dejo cada artista a un toque y la lista para copiar.",
                        color = FaroColors.Muted, fontSize = 12.sp,
                    )
                }
                items(artists) { ar ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(ar, Modifier.weight(1f))
                        TextButton({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, ("https://open.spotify.com/search/" + Uri.encode(ar)).toUri())) } }) { Text("▶ Spotify") }
                    }
                }
            }
            item {
                OutlinedButton({
                    val txt = "🎉 Mi festival${lineup?.festival?.let { " ($it)" } ?: ""}\n🚶 %.1f km andados\n🎤 %d conciertos\n💬 %d mensajes con el grupo\n\n".format(walked / 1000, seen.size, messages.size) +
                        (if (artists.isNotEmpty()) "Mis artistas:\n" + artists.joinToString("\n") else "")
                    a.shareText(txt, "Compartir resumen")
                }, Modifier.fillMaxWidth()) { Text("Compartir resumen") }
            }
            item { TextButton({ fest.resetStats(); a.toast("Contadores reiniciados") }) { Text("Reiniciar km (nuevo festival)", color = FaroColors.Muted) } }
        }
    }
}

@Composable
private fun Stat(emoji: String, value: String, label: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(FaroColors.Surface).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(emoji, fontSize = 24.sp)
        Text(value, fontWeight = FontWeight.Black, fontSize = 20.sp, color = FaroColors.Neon)
        Text(label, color = FaroColors.Muted, fontSize = 12.sp)
    }
}

// ================================================================ votaciones (en Mensajes)

@Composable
fun PollsBlock(repo: FaroRepository, a: UiActions) {
    val polls by repo.fest.polls.collectAsStateWithLifecycle()
    val friends by repo.friends.collectAsStateWithLifecycle()
    val recent = polls.filter { System.currentTimeMillis() - it.atMs < 8 * 3600_000L }.sortedByDescending { it.atMs }
    if (recent.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        recent.forEach { p ->
            val (va, vb) = p.tally()
            val mine = p.votes[0]
            val who = if (p.creator == 0) "Tu votación" else (friends.firstOrNull { it.memberId == p.creator }?.name ?: "Alguien") + " pregunta"
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(FaroColors.SurfaceHi).padding(12.dp)) {
                Text("📊 $who", color = FaroColors.Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(p.a to va, p.b to vb).forEachIndexed { i, (opt, n) ->
                        Button(
                            { repo.fest.vote(p, i); a.startService(null) }, Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = if (mine == i) FaroColors.Neon else FaroColors.Surface, contentColor = if (mine == i) FaroColors.Bg else FaroColors.Text),
                        ) { Text("$opt · $n", maxLines = 1) }
                    }
                }
            }
        }
    }
}

@Composable
fun NewPollDialog(repo: FaroRepository, a: UiActions, onDismiss: () -> Unit) {
    var x by remember { mutableStateOf("") }
    var y by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Votación rápida") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Dos opciones muy cortas (6 letras): viajan sin cobertura.", color = FaroColors.Muted, fontSize = 13.sp)
                OutlinedTextField(x, { if (it.toByteArray().size <= 6) x = it }, label = { Text("Opción A (p. ej. Norte)") }, singleLine = true)
                OutlinedTextField(y, { if (it.toByteArray().size <= 6) y = it }, label = { Text("Opción B (p. ej. Carpa)") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton({ if (x.isNotBlank() && y.isNotBlank()) { repo.fest.createPoll(x.trim(), y.trim()); a.startService(null); onDismiss() } }) { Text("Enviar") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}
