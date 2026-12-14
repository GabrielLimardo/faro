package com.faro.app.ui

import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.faro.app.core.BleSweep
import com.faro.app.core.Direction
import com.faro.app.core.Friend
import com.faro.app.core.Geo
import com.faro.app.core.Invite
import com.faro.app.core.Mode
import com.faro.app.data.FaroRepository
import com.faro.app.data.MyFix
import com.faro.app.service.FaroService
import com.faro.app.service.Permissions
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

// ---------------------------------------------------------------- utilidades

@Composable
private fun rememberNow(periodMs: Long = 1000): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(periodMs) { while (true) { now = System.currentTimeMillis(); delay(periodMs) } }
    return now
}

/** true cuando la pantalla va dentro de la barra de navegación inferior (ella gestiona el margen de abajo). */
val LocalBottomBar = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
internal fun Page(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    val insets = if (LocalBottomBar.current) androidx.compose.foundation.layout.WindowInsets.safeDrawing.only(
        androidx.compose.foundation.layout.WindowInsetsSides.Top + androidx.compose.foundation.layout.WindowInsetsSides.Horizontal,
    ) else androidx.compose.foundation.layout.WindowInsets.safeDrawing
    Column(Modifier.fillMaxSize().background(FaroColors.Bg).windowInsetsPadding(insets)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver", tint = FaroColors.Text) }
            else Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            actions()
        }
        content()
    }
}

@Composable
private fun NeonButton(text: String, modifier: Modifier = Modifier, color: Color = FaroColors.Neon, onClick: () -> Unit) {
    Button(
        onClick = onClick, modifier = modifier.height(56.dp), shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = FaroColors.Bg),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
private fun Card(modifier: Modifier = Modifier, border: Color? = null, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(FaroColors.Surface)
            .let { if (border != null) it.border(1.5.dp, border, RoundedCornerShape(20.dp)) else it }
            .padding(16.dp),
    ) { content() }
}

private fun distanceTo(fix: MyFix?, lat: Double?, lon: Double?): Double? =
    if (fix == null || lat == null || lon == null) null else Geo.distance(fix.lat, fix.lon, lat, lon)

// ---------------------------------------------------------------- bienvenida

@Composable
fun OnboardingScreen(repo: FaroRepository, hasCore: Boolean, a: UiActions) {
    var name by remember { mutableStateOf(repo.prefs.nickname) }
    Column(
        Modifier.fillMaxSize().background(FaroColors.Bg).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Text("Faro", style = MaterialTheme.typography.displayLarge, color = FaroColors.Neon)
        Text("Encuentra a tu gente en el festival, aunque no haya cobertura.", style = MaterialTheme.typography.titleMedium)
        Card {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Cómo funciona", fontWeight = FontWeight.Bold)
                Text("• Los móviles con Faro se hablan por Bluetooth y se pasan las posiciones de unos a otros.", color = FaroColors.Muted)
                Text(if (com.faro.app.BuildConfig.SMS_DIRECT) "• Si hay un instante de datos, también por internet. Y si no, por SMS (opcional)." else "• Si hay un instante de datos, también por internet.", color = FaroColors.Muted)
                Text("• Todo va cifrado: solo tu grupo puede leer dónde estás.", color = FaroColors.Muted)
                Text("• En reposo casi no gasta batería. Al pulsar Buscar se activa todo durante 10 min.", color = FaroColors.Muted)
            }
        }
        OutlinedTextField(name, { name = it.take(14) }, label = { Text("Tu apodo (lo verá tu grupo)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (!hasCore) {
            // Divulgación destacada (requisito de Google Play antes de pedir la ubicación)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(FaroColors.Surface).padding(14.dp).testTag("disclosure"),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Antes de dar permisos", fontWeight = FontWeight.Bold)
                Text(com.faro.app.core.Legal.DISCLOSURE, color = FaroColors.Muted, fontSize = 13.sp)
                TextButton({ a.navigate(Screen.Privacy) }) { Text("Leer la política de privacidad") }
            }
            NeonButton("Dar permisos", modifier = Modifier.fillMaxWidth()) { repo.prefs.nickname = name; a.requestCorePermissions() }
        } else {
            NeonButton("Empezar", modifier = Modifier.fillMaxWidth()) {
                if (name.isBlank()) { a.toast("Escribe un apodo"); return@NeonButton }
                repo.prefs.nickname = name
                a.finishOnboarding()
                if (!a.batteryExempt()) a.requestBatteryExemption()
            }
        }
    }
}

// ---------------------------------------------------------------- grupo

@Composable
fun GroupScreen(repo: FaroRepository, a: UiActions, firstTime: Boolean) {
    val group by repo.group.collectAsStateWithLifecycle()
    val friends by repo.friends.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Friend?>(null) }
    Page("Tu grupo", onBack = if (firstTime) null else ({ a.navigate(Screen.Home) })) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val g = group
            if (g == null) {
                Text("Crea un grupo y que tu amigo escanee el QR, o escanea tú el suyo.", color = FaroColors.Muted)
                OutlinedTextField(newName, { newName = it.take(24) }, label = { Text("Nombre del grupo (p. ej. Festi 2026)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                NeonButton("Crear grupo", modifier = Modifier.fillMaxWidth()) { repo.createGroup(newName); a.startService(null) }
                OutlinedButton(onClick = a.scanQr, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(18.dp)) {
                    Icon(Icons.Filled.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("Escanear QR de un amigo")
                }
                OutlinedButton(onClick = a.pasteInvite, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(18.dp)) {
                    Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(8.dp)); Text("Pegar invitación recibida")
                }
                Text("¿Te han mandado la invitación por WhatsApp? Copia el mensaje entero y pulsa «Pegar», o compártelo directamente a Faro.", color = FaroColors.Muted, fontSize = 13.sp)
            } else {
                Text(g.name, style = MaterialTheme.typography.headlineMedium, color = FaroColors.Neon)
                Text("Invita a tus amigos con el QR (en persona) o mandándoles la invitación por WhatsApp, Telegram, SMS… Compártela solo con gente de confianza: es la llave del grupo.", color = FaroColors.Muted)
                NeonButton("Enviar invitación (WhatsApp…)", Modifier.fillMaxWidth()) { a.shareInvite() }
                val bmp = remember(g) { qrBitmap(Invite.encode(g.name, g.key)).asImageBitmap() }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(bmp, "QR del grupo", Modifier.size(260.dp).clip(RoundedCornerShape(16.dp)))
                }
                Text("Código de comprobación: ${repo.keys?.fingerprint}  ·  tú eres el nº ${repo.memberId}", color = FaroColors.Muted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = a.scanQr, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(18.dp)) {
                        Icon(Icons.Filled.QrCodeScanner, null); Spacer(Modifier.width(6.dp)); Text("Escanear", maxLines = 1)
                    }
                    OutlinedButton(onClick = a.pasteInvite, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(18.dp)) {
                        Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(6.dp)); Text("Pegar", maxLines = 1)
                    }
                }
                Text("Miembros oídos", style = MaterialTheme.typography.titleMedium)
                if (friends.isEmpty()) Text("Aún nadie. En cuanto un amigo abra Faro cerca o con datos, aparecerá aquí.", color = FaroColors.Muted)
                friends.forEach { f ->
                    Row(Modifier.fillMaxWidth().clickable { renaming = f }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(14.dp).clip(CircleShape).background(FaroColors.member(f.memberId)))
                        Spacer(Modifier.width(10.dp))
                        Text(f.name, modifier = Modifier.weight(1f))
                        Text("nº ${f.memberId} · renombrar", color = FaroColors.Muted, fontSize = 12.sp)
                    }
                }
                if (firstTime) NeonButton("Listo", modifier = Modifier.fillMaxWidth()) { a.navigate(Screen.Home) }
            }
        }
    }
    renaming?.let { f ->
        var n by remember(f) { mutableStateOf(f.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Renombrar") },
            text = { OutlinedTextField(n, { n = it.take(20) }, singleLine = true) },
            confirmButton = { TextButton({ repo.renameFriend(f.memberId, n); renaming = null }) { Text("Guardar") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancelar") } },
        )
    }
}

// ---------------------------------------------------------------- inicio

@Composable
fun HomeScreen(repo: FaroRepository, a: UiActions) {
    val friends by repo.friends.collectAsStateWithLifecycle()
    val spots by repo.spots.collectAsStateWithLifecycle()
    val fix by repo.myFix.collectAsStateWithLifecycle()
    val mode by repo.mode.collectAsStateWithLifecycle()
    val status by repo.status.collectAsStateWithLifecycle()
    val group by repo.group.collectAsStateWithLifecycle()
    val alert by repo.alerts.collectAsStateWithLifecycle()
    val heading = rememberHeading(fix)
    val now = rememberNow()
    var saveDialog by remember { mutableStateOf(false) }

    val incoming by repo.incomingMessage.collectAsStateWithLifecycle()
    val sosMap by repo.fest.sos.collectAsStateWithLifecycle()
    val fusedHome by repo.fusion.estimates.collectAsStateWithLifecycle()
    val arrivedMap by repo.fest.arrived.collectAsStateWithLifecycle()
    val lineupNow by repo.fest.lineup.collectAsStateWithLifecycle()
    val favsNow by repo.fest.favs.collectAsStateWithLifecycle()
    val nextAct = lineupNow?.acts?.filter { it.id in favsNow && it.end.isAfter(java.time.LocalDateTime.now()) }?.minByOrNull { it.start }
    Page(group?.name ?: "Faro", actions = {
        IconButton({ a.navigate(Screen.Group) }) { Icon(Icons.Filled.Group, "Grupo", tint = FaroColors.Text) }
        IconButton({ a.navigate(Screen.Settings) }) { Icon(Icons.Filled.Settings, "Ajustes", tint = FaroColors.Text) }
    }) {
        LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Chip("Bluetooth", status.bluetoothOn && status.advertising) }
                    item { Chip(if (fix != null) "GPS ±${fix!!.accuracy.toInt()} m" else "GPS…", fix != null) }
                    item { Chip("Internet", now - status.relayLastOkMs < 5 * 60_000) }
                    item { Chip("${status.strangersNearby} Faros cerca", status.strangersNearby > 0) }
                    if (status.battery >= 0) item { Chip("🔋 ${status.battery}%", status.battery > 15) }
                }
            }
            if (!status.bluetoothOn) item {
                Card(border = FaroColors.Amber) {
                    Column {
                        Text("Bluetooth apagado", fontWeight = FontWeight.Bold, color = FaroColors.Amber)
                        Text(if (com.faro.app.BuildConfig.SMS_DIRECT) "Sin Bluetooth solo funcionarán internet y SMS." else "Sin Bluetooth solo funcionará internet.", color = FaroColors.Muted)
                        TextButton(a.openBluetoothSettings) { Text("Activar Bluetooth") }
                    }
                }
            }
            sosMap.keys.forEach { id ->
                item {
                    val name = friends.firstOrNull { it.memberId == id }?.name ?: "Alguien"
                    Card(border = FaroColors.Danger, modifier = Modifier.clickable { a.navigate(Screen.FindFriend(id)) }) {
                        Text("🆘 $name necesita ayuda. Toca para ir hacia su posición.", color = FaroColors.Danger, fontWeight = FontWeight.Black)
                    }
                }
            }
            nextAct?.let { act ->
                item {
                    val nowT = java.time.LocalDateTime.now()
                    Card(modifier = Modifier.clickable { a.navigate(Screen.Lineup) }) {
                        Column {
                            Text(if (act.isOnAt(nowT)) "🔴 Tu concierto, ahora" else "🎶 Tu próximo concierto · ${com.faro.app.core.untilText(nowT, act.start)}", color = FaroColors.Magenta, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("${act.artist} · ${act.stage}", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        }
                    }
                }
            }
            incoming?.let { m ->
                item {
                    val who = friends.firstOrNull { it.memberId == m.fromMember }?.name ?: "Tu grupo"
                    Card(border = FaroColors.Neon, modifier = Modifier.clickable { a.navigate(Screen.Messages) }) {
                        Text("💬 $who: ${m.text}", color = FaroColors.Neon, fontWeight = FontWeight.Bold)
                    }
                }
            }
            alert?.let { f ->
                item {
                    Card(border = FaroColors.Magenta, modifier = Modifier.clickable { repo.dismissAlert(); a.navigate(Screen.FindFriend(f.memberId)) }) {
                        Text("📣 ${f.name} te está buscando. Toca para ir hacia él.", color = FaroColors.Magenta, fontWeight = FontWeight.Bold)
                    }
                }
            }
            spots.firstOrNull { it.deadlineEpochSeconds > 0 && it.deadlineEpochSeconds * 1000 > now - 10 * 60_000 }?.let { meet ->
                item {
                    val left = meet.deadlineEpochSeconds - now / 1000
                    Card(border = FaroColors.Lime, modifier = Modifier.clickable { a.navigate(Screen.FindSpot(meet.id)) }) {
                        Text(
                            if (left > 0) "${meet.emoji} Punto de encuentro en ${left / 60}:${"%02d".format(left % 60)}" else "${meet.emoji} ¡Hora de ir al punto de encuentro!",
                            color = FaroColors.Lime, fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            item {
                val blips = buildList {
                    friends.forEach { f ->
                        val d = distanceTo(fix, f.lat, f.lon)
                        val fu = fusedHome[f.memberId]?.takeIf { now - it.updatedMs < 20_000 && it.estimate.sources.any { s -> s != "GPS" } }?.estimate
                        if (fu != null) {
                            add(RadarBlip(f.name, FaroColors.member(f.memberId), fu.bearing, fu.distance, false, uncertainty = fu.major))
                        } else if (d != null) {
                            val age = now / 1000 - f.fixEpochSeconds
                            val u = Direction.uncertaintyMeters(fix!!.accuracy.toDouble(), f.accuracyM.toDouble(), age)
                            add(RadarBlip(f.name, FaroColors.member(f.memberId), Geo.bearing(fix!!.lat, fix!!.lon, f.lat!!, f.lon!!), d, age > 300, uncertainty = u))
                        }
                    }
                    spots.forEach { s ->
                        val d = distanceTo(fix, s.lat, s.lon) ?: return@forEach
                        add(RadarBlip(s.label, FaroColors.Lime, Geo.bearing(fix!!.lat, fix!!.lon, s.lat, s.lon), d, false, s.emoji))
                    }
                }
                Radar(blips, if (heading.reliable || heading.interference) heading.degrees else null, Modifier.fillMaxWidth().aspectRatio(1f))
            }
            item { SearchButton(repo, mode, now, a) }
            item { NearestRow(repo, a) }
            items(friends, key = { it.memberId }) { f ->
                FriendCard(f, fix, now, sos = f.memberId in sosMap, arrivedMs = arrivedMap[f.memberId]) { a.navigate(Screen.FindFriend(f.memberId)) }
            }
            if (friends.isEmpty()) item {
                Card { Text("Todavía no has oído a nadie de tu grupo. Comparte el QR desde el icono de grupo ↗", color = FaroColors.Muted) }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tus puntos", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton({ if (fix == null) a.toast("Esperando al GPS…") else saveDialog = true }) {
                        Icon(Icons.Filled.Add, null); Text("Guardar aquí")
                    }
                }
            }
            items(spots, key = { it.id }) { s ->
                val d = distanceTo(fix, s.lat, s.lon)
                Card(modifier = Modifier.clickable { a.navigate(Screen.FindSpot(s.id)) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.emoji, fontSize = 28.sp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.label, fontWeight = FontWeight.Bold)
                            Text(d?.let { Geo.formatDistance(it) } ?: "—", color = FaroColors.Muted)
                        }
                        IconButton({ repo.removeSpot(s.id) }) { Icon(Icons.Filled.Delete, "Borrar", tint = FaroColors.Muted) }
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { a.navigate(Screen.Messages) }, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(18.dp)) {
                        Text("💬 Mensaje", maxLines = 1)
                    }
                    OutlinedButton(onClick = { a.navigate(Screen.Beacon) }, modifier = Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(18.dp)) {
                        Text("🔦 Baliza", maxLines = 1)
                    }
                }
            }
            item { SosButton(repo, a) }
            item {
                OutlinedButton(
                    onClick = { fix?.let { a.shareLocation(it.lat, it.lon, null) } ?: a.toast("Esperando al GPS…") },
                    modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(18.dp),
                ) { Text("📍 Compartir mi ubicación (WhatsApp, SMS…)", maxLines = 1) }
            }
        }
    }
    if (saveDialog) SaveSpotDialog(onDismiss = { saveDialog = false }) { label, emoji, minutes ->
        fix?.let { repo.addSpot(label, emoji, it.lat, it.lon, if (minutes > 0) System.currentTimeMillis() / 1000 + minutes * 60 else 0) }
        saveDialog = false
    }
}

@Composable
private fun SearchButton(repo: FaroRepository, mode: Mode, now: Long, a: UiActions) {
    val searching = mode == Mode.SEARCH
    val pulse = rememberInfiniteTransition(label = "sb")
    val s by pulse.animateFloat(1f, if (searching) 1.04f else 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "s")
    val brush = if (searching) Brush.horizontalGradient(listOf(FaroColors.Magenta, Color(0xFFFF6B3D)))
    else Brush.horizontalGradient(listOf(FaroColors.Neon, Color(0xFF3D7BFF)))
    Box(
        Modifier.fillMaxWidth().height(76.dp).scale(s).clip(RoundedCornerShape(24.dp)).background(brush)
            .clickable {
                repo.setMode(if (searching) Mode.REST else Mode.SEARCH)
                a.startService(if (searching) FaroService.ACTION_REST else FaroService.ACTION_SEARCH)
            },
        contentAlignment = Alignment.Center,
    ) {
        if (searching) {
            val left = ((repo.searchUntilMs - now) / 1000).coerceAtLeast(0)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("BUSCANDO…  ${left / 60}:${"%02d".format(left % 60)}", color = FaroColors.Bg, fontWeight = FontWeight.Black, fontSize = 22.sp)
                Text("Toca para parar", color = FaroColors.Bg.copy(alpha = 0.7f), fontSize = 12.sp)
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("¿DÓNDE ESTÁIS?", color = FaroColors.Bg, fontWeight = FontWeight.Black, fontSize = 22.sp)
                Text("Activa la búsqueda intensiva 10 min y avisa a tu grupo", color = FaroColors.Bg.copy(alpha = 0.7f), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun FriendCard(f: Friend, fix: MyFix?, now: Long, sos: Boolean = false, arrivedMs: Long? = null, onClick: () -> Unit) {
    val d = distanceTo(fix, f.lat, f.lon)
    val bleFresh = f.bleDistanceM != null && now - f.bleSeenAtMs < 15_000
    val c = FaroColors.member(f.memberId)
    Card(border = if (sos) FaroColors.Danger else if (f.searchingMe) FaroColors.Magenta else null, modifier = Modifier.clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(c.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                Text(f.name.take(1).uppercase(), color = c, fontWeight = FontWeight.Black, fontSize = 20.sp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                val bits = buildList {
                    if (f.fixEpochSeconds > 0) add("posición " + Geo.formatAge(now / 1000 - f.fixEpochSeconds))
                    if (now - f.heardAtMs < 15_000 && now / 1000 - f.fixEpochSeconds > 30) add("señal ahora")
                    f.channel?.let { add(it.label) }
                    if (f.battery >= 0) add("🔋${f.battery}%")
                }
                Text(bits.joinToString(" · "), color = FaroColors.Muted, fontSize = 13.sp)
                if (f.lastBeforeDying) Text("⚠ Se quedó sin batería aquí", color = FaroColors.Amber, fontSize = 13.sp)
                if (f.searchingMe) Text("Te está buscando", color = FaroColors.Magenta, fontSize = 13.sp)
                if (sos) Text("🆘 NECESITA AYUDA", color = FaroColors.Danger, fontWeight = FontWeight.Black, fontSize = 13.sp)
                if (arrivedMs != null && now - arrivedMs < 12 * 3600_000L) Text("🏠 Llegó bien", color = FaroColors.Lime, fontSize = 13.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    when {
                        bleFresh && (d == null || (f.bleDistanceM!! < 25 && d < 40)) -> "~${Geo.formatDistance(f.bleDistanceM!!)}"
                        d != null -> Geo.formatDistance(d)
                        else -> "—"
                    },
                    fontWeight = FontWeight.Black, fontSize = 22.sp, color = c,
                )
                if (bleFresh) Text("cerca por BT", color = FaroColors.Neon, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun SaveSpotDialog(onDismiss: () -> Unit, onSave: (String, String, Int) -> Unit) {
    var choice by remember { mutableIntStateOf(0) }
    var minutes by remember { mutableIntStateOf(30) }
    var custom by remember { mutableStateOf("") }
    val options = listOf("⛺" to "Tienda", "🚗" to "Coche", "📍" to "Punto de encuentro", "⭐" to "Otro") +
        listOf(com.faro.app.core.PoiType.WC, com.faro.app.core.PoiType.WATER, com.faro.app.core.PoiType.MEDICAL, com.faro.app.core.PoiType.BAR,
            com.faro.app.core.PoiType.FOOD, com.faro.app.core.PoiType.CHARGE, com.faro.app.core.PoiType.ATM, com.faro.app.core.PoiType.EXIT,
            com.faro.app.core.PoiType.STAGE).map { it.emoji to it.label }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Guardar este sitio") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                options.forEachIndexed { i, (e, l) ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (choice == i) FaroColors.Neon.copy(alpha = 0.15f) else Color.Transparent)
                            .clickable { choice = i }.padding(10.dp),
                    ) { Text("$e  $l") }
                }
                if (choice == 2) {
                    Text("Si os perdéis, quedad aquí en:", color = FaroColors.Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0, 15, 30, 60).forEach { m ->
                            OutlinedButton({ minutes = m }, border = if (minutes == m) androidx.compose.foundation.BorderStroke(2.dp, FaroColors.Lime) else ButtonDefaults.outlinedButtonBorder(true)) {
                                Text(if (m == 0) "—" else "$m'", fontSize = 13.sp)
                            }
                        }
                    }
                }
                if (choice == 3 || choice == options.lastIndex) OutlinedTextField(custom, { custom = it.take(20) }, label = { Text(if (choice == 3) "Nombre" else "Nombre del escenario") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton({
                val (e, l) = options[choice]
                onSave(if ((choice == 3 || choice == options.lastIndex) && custom.isNotBlank()) custom.trim() else if (choice == 3) "Mi punto" else l, e, if (choice == 2) minutes else 0)
            }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}

// ---------------------------------------------------------------- buscar (brújula)

@Composable
fun FindScreen(repo: FaroRepository, a: UiActions, friendId: Int?, spotId: String?) {
    val friends by repo.friends.collectAsStateWithLifecycle()
    val spots by repo.spots.collectAsStateWithLifecycle()
    val fix by repo.myFix.collectAsStateWithLifecycle()
    val heading = rememberHeading(fix)
    val headingNow by rememberUpdatedState(heading)
    val now = rememberNow(500)
    val context = LocalContext.current
    var haptics by remember { mutableStateOf(repo.prefs.haptics) }

    val friend = friendId?.let { id -> friends.firstOrNull { it.memberId == id } }
    val spot = spotId?.let { id ->
        spots.firstOrNull { it.id == id } ?: repo.fest.targets(spots).firstOrNull { it.id == id }?.let { t ->
            com.faro.app.core.Spot(t.id, t.label, t.emoji, t.lat, t.lon, 0)
        }
    }
    val title = friend?.name ?: spot?.let { "${it.emoji} ${it.label}" } ?: "Objetivo"
    val color = friend?.let { FaroColors.member(it.memberId) } ?: FaroColors.Lime
    val tLat = friend?.lat ?: spot?.lat
    val tLon = friend?.lon ?: spot?.lon
    val gpsDist = distanceTo(fix, tLat, tLon)
    val bearing = if (fix != null && tLat != null && tLon != null) Geo.bearing(fix!!.lat, fix!!.lon, tLat, tLon) else null
    val bleFresh = friend?.bleDistanceM != null && now - friend.bleSeenAtMs < 10_000
    val uwbFresh = friend?.uwbDistanceM != null && now - friend.uwbSeenAtMs < 3_000

    // ¿Se puede fiar la dirección del GPS? Errores de los dos GPS + lo que se haya podido mover.
    val friendAge = friend?.let { if (it.fixEpochSeconds > 0) now / 1000 - it.fixEpochSeconds else 0 } ?: 0
    val uncertainty = Direction.uncertaintyMeters((fix?.accuracy ?: 15f).toDouble(), (friend?.accuracyM ?: 0).toDouble(), friendAge)
    val gpsReliable = gpsDist != null && bearing != null && Direction.reliable(gpsDist, uncertainty)
    // Estimación fusionada (filtro de partículas con todas las señales). Se prefiere en
    // cuanto aporta algo más que el GPS normal: RTT, sonido, pasos, GNSS diferencial…
    val fusedMap by repo.fusion.estimates.collectAsStateWithLifecycle()
    val fused = friendId?.let { fusedMap[it] }?.takeIf { now - it.updatedMs < 20_000 }
    val fe = fused?.estimate
    val useFused = fe != null && fe.betterThanGps
    val fusedNoDir = useFused && !fe!!.showArrow
    val near = if (useFused) fusedNoDir else !gpsReliable && (bleFresh || gpsDist != null)
    val soundStatus by repo.soundStatus.collectAsStateWithLifecycle()
    val soundResult by repo.soundResult.collectAsStateWithLifecycle()

    // "Gira para localizar" (dirección por Bluetooth a pocos metros)
    var sweeping by remember { mutableStateOf(false) }
    var sweep by remember { mutableStateOf(BleSweep()) }
    var sweepProgress by remember { mutableIntStateOf(0) }
    var sweepResult by remember { mutableStateOf<BleSweep.Result?>(null) }
    var sweepAt by remember { mutableLongStateOf(0L) }
    var sweepFailed by remember { mutableStateOf(false) }
    LaunchedEffect(sweeping) {
        if (!sweeping || friendId == null) return@LaunchedEffect
        val started = System.currentTimeMillis()
        val job = launch {
            repo.rssiSamples.collect { (id, rssi) ->
                if (id == friendId) { sweep.add(headingNow.degrees, rssi); sweepProgress = sweep.coverage }
            }
        }
        while (sweep.coverage < 12 && System.currentTimeMillis() - started < 30_000) delay(250)
        job.cancel()
        val r = sweep.result()
        sweeping = false
        if (r != null && r.confidenceDb >= BleSweep.MIN_CONFIDENCE_DB) {
            sweepResult = r; sweepAt = System.currentTimeMillis(); sweepFailed = false
            repo.fusion.onBearing(friendId, r.bearing, 30.0, "Gira para localizar", System.currentTimeMillis())
        }
        else sweepFailed = true
    }
    val sweepValid = sweepResult != null && now - sweepAt < 90_000

    val rel: Double? = when {
        useFused && fe!!.showArrow -> Geo.relativeAngle(fe.bearing, heading.degrees)
        sweepValid && !gpsReliable -> Geo.relativeAngle(sweepResult!!.bearing, heading.degrees)
        !useFused && gpsReliable -> Geo.relativeAngle(bearing!!, heading.degrees)
        else -> null
    }
    val aligned = rel != null && abs(rel) < (if ((sweepValid && !gpsReliable) || (useFused && !fe!!.directionKnown)) 25 else 15)

    DisposableEffect(friendId) {
        repo.setUwbTarget(friendId)
        onDispose { repo.setUwbTarget(null) }
    }
    LaunchedEffect(friendId) {
        if (friendId != null && repo.mode.value != Mode.SEARCH) {
            repo.setMode(Mode.SEARCH)
            a.startService(FaroService.ACTION_SEARCH)
        }
    }

    // Guía por vibración: más rápida cuanto más cerca; doble toque al apuntar bien.
    val uwbAligned = uwbFresh && friend!!.uwbAzimuthDeg?.let { abs(it) < 12 } == true
    LaunchedEffect(haptics, near, uwbFresh, sweeping, (gpsDist ?: -1.0).toInt() / 5, aligned, uwbAligned, ((friend?.uwbDistanceM ?: 0.0) * 2).toInt()) {
        if (!haptics || sweeping) return@LaunchedEffect
        val vib = vibrator(context) ?: return@LaunchedEffect
        while (true) {
            if (uwbFresh) {
                val d = friend!!.uwbDistanceM!!
                vib.vibrate(VibrationEffect.createOneShot(if (uwbAligned) 50 else 25, if (uwbAligned) 255 else 120))
                delay((d * 120).toLong().coerceIn(90, 1200))
                continue
            }
            val d = if (useFused) fe!!.distance else if (near) friend?.bleDistanceM ?: gpsDist ?: 20.0 else gpsDist ?: break
            val interval = (d * 15).toLong().coerceIn(140, 2000)
            vib.vibrate(VibrationEffect.createOneShot(if (aligned || near) 45 else 20, if (aligned || near) 255 else 90))
            if (aligned) { delay(110); vib.vibrate(VibrationEffect.createOneShot(30, 200)) }
            delay(interval)
        }
    }

    Page(title, onBack = { a.navigate(Screen.Home) }) {
        Column(
            Modifier.fillMaxSize().testTag("scroll").verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val bigText = when {
                uwbFresh -> "%.1f m".format(friend!!.uwbDistanceM!!)
                useFused -> if (fe!!.distance < 10) "%.1f m".format(fe.distance) else Geo.formatDistance(fe.distance)
                near && bleFresh -> "~${Geo.formatDistance(friend!!.bleDistanceM!!)}"
                near && gpsDist != null -> "< ${Geo.formatDistance(maxOf(gpsDist, uncertainty))}"
                gpsDist != null -> Geo.formatDistance(gpsDist)
                bleFresh -> "~${Geo.formatDistance(friend!!.bleDistanceM!!)}"
                else -> "Sin datos"
            }
            Text(bigText, style = MaterialTheme.typography.displayLarge, color = color)
            val sub = buildList {
                if (uwbFresh) add("UWB · precisión de ~10 cm")
                else if (useFused) {
                    add("±%.1f m".format(fe!!.distanceSigma.coerceAtLeast(0.05)))
                    add(fe.sources.joinToString(" + "))
                } else friend?.let { f ->
                    if (f.fixEpochSeconds > 0) add("posición ${Geo.formatAge(friendAge)}")
                    if (now - f.heardAtMs < 15_000) add("señal ahora")
                    f.channel?.let { add("vía ${it.label.lowercase()}") }
                }
                if (gpsReliable && !useFused) add("±${uncertainty.toInt()}\u00A0m")
            }
            Text(sub.joinToString(" · "), color = FaroColors.Muted, textAlign = TextAlign.Center)

            Box(Modifier.fillMaxWidth(0.88f).aspectRatio(1f), contentAlignment = Alignment.Center) {
                when {
                    uwbFresh && friend!!.uwbAzimuthDeg != null -> CompassArrow(friend.uwbAzimuthDeg!!, FaroColors.Neon, uwbAligned, Modifier.fillMaxSize())
                    uwbFresh -> WarmthRing(((10 - friend!!.uwbDistanceM!!) / 10).toFloat().coerceIn(0f, 1f), Modifier.fillMaxSize())
                    sweeping -> {
                        WarmthRing(sweepProgress / 12f, Modifier.fillMaxSize())
                        Text("$sweepProgress / 12", color = FaroColors.Bg, fontWeight = FontWeight.Black, fontSize = 22.sp)
                    }
                    rel != null -> CompassArrow(rel, if (sweepValid && !gpsReliable) FaroColors.Neon else color, aligned, Modifier.fillMaxSize())
                    near -> WarmthRing(if (bleFresh) friend!!.bleWarmth else 0.5f, Modifier.fillMaxSize())
                    else -> Text("Esperando su posición…\nSi está cerca, el Bluetooth lo detectará.", color = FaroColors.Muted, textAlign = TextAlign.Center)
                }
            }

            fused?.heightDiff?.let { h ->
                if (kotlin.math.abs(h) > (if (fused.heightCalibrated) 2.5 else 6.0)) Text(
                    "${if (h > 0) "⬆" else "⬇"} Está ~${kotlin.math.abs(h).toInt()} m más ${if (h > 0) "arriba" else "abajo"} (grada, plataforma o planta)",
                    color = FaroColors.Amber, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                )
            }
            when {
                uwbFresh && friend!!.uwbAzimuthDeg != null ->
                    Text(if (uwbAligned) "¡De frente! Sigue recto" else "Sostén el móvil en vertical y sigue la flecha", textAlign = TextAlign.Center, color = FaroColors.Neon)
                uwbFresh -> Text("Tu móvil mide la distancia exacta pero no el ángulo: camina y mira si baja.", textAlign = TextAlign.Center)
                sweeping -> Text(
                    "Pon el móvil delante del pecho y gira despacio sobre ti mismo, una vuelta completa (unos 15 s). Tu cuerpo tapa la señal por detrás: así sé de dónde viene.",
                    textAlign = TextAlign.Center, color = FaroColors.Neon,
                )
                fusedNoDir && !sweeping && !sweepValid -> Text(
                    "Sé la distancia (${if (fe!!.distance < 10) "%.1f m".format(fe.distance) else Geo.formatDistance(fe.distance)}) pero aún no la dirección. Camina 5–10 m en línea recta y luego gira a un lado: con tus pasos lo triangulo, sin brújula.",
                    textAlign = TextAlign.Center, color = FaroColors.Neon,
                )
                useFused && rel != null && !aligned -> Text("Dirección calculada con ${fe!!.sources.joinToString(", ")} (±${fe.bearingSigma.toInt()}°)", color = FaroColors.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
                sweepValid && !gpsReliable -> Text(
                    if (aligned) "¡Por ahí! Avanza unos pasos y vuelve a girar si hace falta" else "Dirección por Bluetooth (aprox. ±30°). Gira hasta que la flecha apunte arriba.",
                    textAlign = TextAlign.Center, color = FaroColors.Neon,
                )
                near -> Text(
                    (if (bleFresh) "Está muy cerca (~${Geo.formatDistance(friend!!.bleDistanceM!!)} según el Bluetooth). "
                    else "Está cerca (menos de ~${maxOf(uncertainty, gpsDist ?: 0.0).toInt()} m). ") +
                        "A esta distancia el GPS se equivoca más de lo que os separa y no puede saber la dirección: usa «Gira para localizar».",
                    textAlign = TextAlign.Center,
                )
                aligned -> Text("¡Bien! Sigue recto", color = color, fontWeight = FontWeight.Bold)
            }
            if (sweepFailed && !sweeping) Text("La vuelta no fue concluyente: gira más despacio, con el móvil pegado al pecho, o prueba la baliza.", color = FaroColors.Amber, fontSize = 13.sp, textAlign = TextAlign.Center)
            if (friend != null && near && !uwbFresh && !sweeping) {
                NeonButton(if (sweepValid) "🔄 Volver a girar" else "🔄 Gira para localizar", Modifier.fillMaxWidth()) {
                    if (!bleFresh) { a.toast("Aún no le oigo por Bluetooth: acércate un poco"); return@NeonButton }
                    sweep = BleSweep(); sweepProgress = 0; sweepResult = null; sweepFailed = false; sweeping = true
                }
            }
            val recState by repo.recorder.state.collectAsStateWithLifecycle()
            if (friend != null && recState != null) RecordMarks(repo, friend.memberId, compact = true)
            if (friend != null && !sweeping && (bleFresh || (fe?.distance ?: 999.0) < 80)) {
                OutlinedButton({ a.findWithLight(friend.memberId) }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
                    Text("💡 Buscar su luz con la cámara", maxLines = 1)
                }
            }
            if (friend != null && !uwbFresh && !sweeping && (bleFresh || (fe?.distance ?: 99.0) < 20)) {
                OutlinedButton({ a.measureSound(friend.memberId) }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
                    Text("🔊 Medir con sonido (cm)", maxLines = 1)
                }
                soundStatus?.let { Text(it, color = FaroColors.Neon, fontSize = 13.sp, textAlign = TextAlign.Center) }
                soundResult?.takeIf { it.first == friend.memberId }?.let { (_, d) ->
                    Text("Por sonido: %.2f m".format(d), color = FaroColors.Lime, fontWeight = FontWeight.Bold)
                }
            }
            if (bleFresh && !sweeping) {
                Text("Señal Bluetooth (frío → caliente)", color = FaroColors.Muted, fontSize = 13.sp)
                WarmthBar(friend!!.bleWarmth)
            }
            if (rel != null || sweeping) {
                if (heading.interference) Text("⚠ Interferencia magnética (escenario/altavoces/metal). Aléjate un par de metros o camina: usaré la dirección del GPS.", color = FaroColors.Amber, fontSize = 13.sp, textAlign = TextAlign.Center)
                else if (!heading.reliable) Text("Brújula poco precisa: mueve el móvil haciendo un ∞ en el aire 3–4 veces para calibrarla.", color = FaroColors.Amber, fontSize = 13.sp, textAlign = TextAlign.Center)
                else Text(
                    if (heading.upright) "Móvil de pie: la flecha usa hacia donde mira la cámara trasera" else "Móvil tumbado: la flecha usa hacia donde apunta la parte de arriba",
                    color = FaroColors.Muted, fontSize = 12.sp, textAlign = TextAlign.Center,
                )
            }
            friend?.takeIf { it.lastBeforeDying }?.let { Text("⚠ Su móvil se apagó aquí. Ve a este punto.", color = FaroColors.Amber) }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton({ haptics = !haptics; repo.prefs.haptics = haptics }, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp)) {
                    Text(if (haptics) "📳 Vibrar" else "📴 Silencio", maxLines = 1)
                }
                OutlinedButton({ a.navigate(Screen.Beacon) }, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp)) { Text("🔦 Baliza", maxLines = 1) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton({ a.navigate(Screen.Messages) }, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp)) { Text("💬 Mensaje", maxLines = 1) }
                if (tLat != null && tLon != null && friend != null) {
                    OutlinedButton({ a.shareLocation(tLat, tLon, friend.name) }, Modifier.weight(1f).height(52.dp), shape = RoundedCornerShape(16.dp)) { Text("📍 Compartir", maxLines = 1) }
                }
            }
            if (friend != null) {
                NeonButton("¡Lo encontré!", Modifier.fillMaxWidth(), FaroColors.Lime) {
                    repo.markFound(friend.memberId)
                    repo.fusion.foundTogether(friend.memberId) // juntos: calibra barómetro, Bluetooth y Wi‑Fi de la pareja
                    repo.setMode(Mode.REST)
                    a.startService(FaroService.ACTION_FOUND)
                    a.navigate(Screen.Home)
                }
            }
        }
    }
}

private fun vibrator(context: android.content.Context): Vibrator? =
    if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)

// ---------------------------------------------------------------- baliza

// ---------------------------------------------------------------- ajustes

@Composable
fun SettingsScreen(repo: FaroRepository, a: UiActions) {
    val status by repo.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val p = repo.prefs
    var nick by remember { mutableStateOf(p.nickname) }
    var host by remember { mutableStateOf(p.relayHost) }
    var port by remember { mutableStateOf(p.relayPort.toString()) }
    var smsOn by remember { mutableStateOf(p.smsEnabled && Permissions.hasSms(context)) }
    var numbers by remember { mutableStateOf(p.smsNumbers.joinToString(", ")) }
    var mesh by remember { mutableStateOf(p.meshRelay) }
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmWipe by remember { mutableStateOf(false) }
    var aware by remember { mutableStateOf(p.awareEnabled) }
    var uwbOn by remember { mutableStateOf(p.uwbEnabled) }
    var loraDialog by remember { mutableStateOf(false) }
    val now = rememberNow()

    Page("Ajustes", onBack = {
        p.nickname = nick; p.relayHost = host; port.toIntOrNull()?.let { p.relayPort = it }
        p.smsNumbers = numbers.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        a.navigate(Screen.Home)
    }) {
        Column(Modifier.testTag("scroll").verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            OutlinedTextField(nick, { nick = it.take(14) }, label = { Text("Tu apodo") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            Text("Malla", style = MaterialTheme.typography.titleMedium)
            SettingRow("Ayudar a otros reenviando sus paquetes cifrados", "Cuanta más gente lo active, más lejos llega la señal de todos. Coste de batería mínimo.", mesh) {
                mesh = it; p.meshRelay = it
            }

            OutlinedButton({ a.navigate(Screen.Guide) }, Modifier.fillMaxWidth()) { Text("✅ Guía de permisos y batería") }

            HorizontalDivider(color = FaroColors.SurfaceHi)
            Text("Radios extra", style = MaterialTheme.typography.titleMedium)
            SettingRow("Wi‑Fi Aware", "Más alcance que Bluetooth sin router. Solo se enciende al buscar o con mensajes pendientes.", aware) {
                aware = it; p.awareEnabled = it
            }
            SettingRow("UWB (banda ultraancha)", if (Permissions.uwb(context).isNotEmpty()) "Tu móvil lo tiene: flecha exacta en los últimos metros." else "Tu móvil no tiene UWB (se usará Bluetooth).", uwbOn) {
                uwbOn = it; p.uwbEnabled = it
            }
            Text("Nodo LoRa (Meshtastic)", fontWeight = FontWeight.Bold)
            Text(
                if (p.loraAddress.isBlank()) "Opcional: un nodo LoRa de 868 MHz da 1–5 km de alcance sin cobertura."
                else "Vinculado: ${p.loraName} · ${if (status.loraConnected) "conectado" else "buscando…"} · ${status.loraSent} enviados",
                color = if (status.loraConnected) FaroColors.Lime else FaroColors.Muted, fontSize = 13.sp,
            )
            OutlinedButton({ loraDialog = true }) { Text(if (p.loraAddress.isBlank()) "Vincular nodo LoRa" else "Cambiar nodo") }

            HorizontalDivider(color = FaroColors.SurfaceHi)
            Text("Internet (opcional)", style = MaterialTheme.typography.titleMedium)
            Text("Servidor de relevo UDP. Con media barra de datos basta. Déjalo vacío si no tienes uno (ver README).", color = FaroColors.Muted, fontSize = 13.sp)
            OutlinedTextField(host, { host = it }, label = { Text("Servidor (ip o dominio)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Puerto") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())

            if (com.faro.app.BuildConfig.SMS_DIRECT) {
            HorizontalDivider(color = FaroColors.SurfaceHi)
            Text("SMS de respaldo (opcional)", style = MaterialTheme.typography.titleMedium)
            SettingRow("Enviar mi posición por SMS", "Solo al buscar sin señal de datos durante 3 min (máx. 1 SMS cada 5 min) o con la batería al 5 %. Puede tener coste según tu tarifa.", smsOn) {
                if (it && !Permissions.hasSms(context)) a.requestSmsPermissions()
                smsOn = it; p.smsEnabled = it
            }
            if (smsOn) OutlinedTextField(numbers, { numbers = it }, label = { Text("Teléfonos del grupo (separados por coma)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
            }

            HorizontalDivider(color = FaroColors.SurfaceHi)
            Text("Privacidad", style = MaterialTheme.typography.titleMedium)
            OutlinedButton({ a.navigate(Screen.Privacy) }, Modifier.fillMaxWidth()) { Text("Política de privacidad") }

            HorizontalDivider(color = FaroColors.SurfaceHi)
            Text("Batería", style = MaterialTheme.typography.titleMedium)
            val exempt = a.batteryExempt()
            Text(
                if (exempt) "✓ Faro puede funcionar con la pantalla apagada." else "Tu móvil puede cerrar Faro en segundo plano. Quita la optimización de batería (en Xiaomi, Samsung y Huawei es imprescindible).",
                color = if (exempt) FaroColors.Lime else FaroColors.Amber,
            )
            if (!exempt) OutlinedButton(a.requestBatteryExemption) { Text("Quitar optimización de batería") }

            HorizontalDivider(color = FaroColors.SurfaceHi)
            Text("Diagnóstico", style = MaterialTheme.typography.titleMedium)
            val diag = listOf(
                "Servicio" to if (status.serviceRunning) "activo" else "parado",
                "Anunciando por BT" to if (status.advertising) "sí" else "no",
                "Escuchando BT" to if (status.scanning) "sí" else "en pausa (ahorro)",
                "Paquetes oídos" to status.packetsHeard.toString(),
                "Reenviados (malla)" to status.packetsRelayed.toString(),
                "Móviles Faro cerca" to status.strangersNearby.toString(),
                "Wi‑Fi Aware" to if (status.awareOn) "activo · ${status.awarePeers} móviles" else "apagado",
                "LoRa" to if (status.loraConnected) "conectado" else if (p.loraAddress.isBlank()) "sin nodo" else "desconectado",
                "UWB" to if (status.uwbActive) "midiendo" else "en espera",
                "Internet" to when {
                    status.relayLastOkMs > 0 -> "último OK ${Geo.formatAge((now - status.relayLastOkMs) / 1000)}"
                    status.relayLastError != null -> "error: ${status.relayLastError}"
                    else -> "sin configurar / sin uso"
                },
                "Último SMS" to if (status.smsLastSentMs > 0) Geo.formatAge((now - status.smsLastSentMs) / 1000) else "nunca",
                "Temperatura batería" to "%.0f °C".format(status.temperatureC),
                "Huecos del servicio (>5 s)" to if (status.tickGaps == 0) "ninguno" else "${status.tickGaps} · último ${status.lastGapMs / 1000} s",
                "Fallos Bluetooth" to if (status.bleAdvErrors + status.bleScanErrors == 0) "ninguno" else "anuncio ${status.bleAdvErrors} · escaneo ${status.bleScanErrors} · último código ${status.bleLastErrorCode}",
            )
            diag.forEach { (k, v) ->
                Row { Text(k, color = FaroColors.Muted, modifier = Modifier.weight(1f)); Text(v) }
            }

            HorizontalDivider(color = FaroColors.SurfaceHi)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton({ if (status.serviceRunning) a.stopService() else a.startService(null) }) {
                    Text(if (status.serviceRunning) "Apagar Faro" else "Encender Faro")
                }
                OutlinedButton({ confirmLeave = true }) { Text("Salir del grupo", color = FaroColors.Danger) }
            }
            OutlinedButton({ confirmWipe = true }, Modifier.fillMaxWidth().testTag("wipe_all")) { Text("Borrar todos mis datos", color = FaroColors.Danger) }
            Text("Faro ${com.faro.app.BuildConfig.VERSION_NAME} · los datos nunca salen de tu grupo sin cifrar", color = FaroColors.Muted, fontSize = 12.sp)
        }
    }
    if (loraDialog) LoraPickerDialog(repo) { loraDialog = false }
    if (confirmWipe) AlertDialog(
        onDismissRequest = { confirmWipe = false },
        title = { Text("¿Borrar todos mis datos?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Se borrará de este móvil:", fontWeight = FontWeight.Bold)
                com.faro.app.core.DataWipe.WIPED.forEach { Text("• $it", fontSize = 13.sp) }
                Text("No se puede borrar desde aquí:", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                com.faro.app.core.DataWipe.KEPT.forEach { Text("• $it", fontSize = 13.sp, color = FaroColors.Muted) }
                Text("Esto no se puede deshacer. Faro volverá a la pantalla de bienvenida.", modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = {
            TextButton({
                confirmWipe = false
                a.stopService()
                repo.wipeAll(context)
                a.toast("Datos borrados")
                a.navigate(Screen.Home)
            }, Modifier.testTag("wipe_confirm")) { Text("Borrar todo", color = FaroColors.Danger) }
        },
        dismissButton = { TextButton({ confirmWipe = false }) { Text("Cancelar") } },
    )
    if (confirmLeave) AlertDialog(
        onDismissRequest = { confirmLeave = false },
        title = { Text("¿Salir del grupo?") },
        text = { Text("Dejarás de ver a tus amigos hasta que vuelvas a escanear su QR.") },
        confirmButton = { TextButton({ repo.leaveGroup(); confirmLeave = false; a.navigate(Screen.Home) }) { Text("Salir", color = FaroColors.Danger) } },
        dismissButton = { TextButton({ confirmLeave = false }) { Text("Cancelar") } },
    )
}

@Composable
private fun SettingRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(sub, color = FaroColors.Muted, fontSize = 13.sp)
        }
        Switch(checked, onChange)
    }
}
