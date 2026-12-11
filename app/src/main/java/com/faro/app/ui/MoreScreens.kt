package com.faro.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.faro.app.core.ControlPoint
import com.faro.app.core.Geo
import com.faro.app.core.GeoPoint
import com.faro.app.core.ImgPoint
import com.faro.app.core.PlanCalibration
import com.faro.app.core.QuickPhrases
import com.faro.app.core.TextPayload
import com.faro.app.data.FaroRepository
import com.faro.app.service.LoraBridge
import com.faro.app.service.Permissions
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint as OsmPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

// ================================================================ mensajes

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessagesScreen(repo: FaroRepository, a: UiActions) {
    val messages by repo.messages.collectAsStateWithLifecycle()
    val friends by repo.friends.collectAsStateWithLifecycle()
    var code by remember { mutableIntStateOf(0) }
    var free by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size) }
    var pollDialog by remember { mutableStateOf(false) }
    if (pollDialog) NewPollDialog(repo, a) { pollDialog = false }
    LaunchedEffect(Unit) { repo.dismissIncomingMessage() }

    Page("Mensajes sin conexión", onBack = { a.navigate(Screen.Home) }) {
        Column(Modifier.fillMaxSize().imePadding()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { PollsBlock(repo, a) }
                if (messages.isEmpty()) item {
                    Text(
                        "Mensajes muy cortos que viajan como una posición más: por Bluetooth, la malla, Wi‑Fi Aware, LoRa, internet o SMS. " +
                            "Se repiten hasta que tu grupo confirma que los ha recibido (✓✓).",
                        color = FaroColors.Muted,
                    )
                }
                items(messages, key = { "${it.fromMember}-${it.seq}-${it.atMs}" }) { m ->
                    val who = if (m.mine) "Tú" else friends.firstOrNull { it.memberId == m.fromMember }?.name ?: "Amigo ${m.fromMember}"
                    val color = if (m.mine) FaroColors.Neon else FaroColors.member(m.fromMember)
                    Box(Modifier.fillMaxWidth(), contentAlignment = if (m.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                        Column(
                            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp))
                                .background(if (m.mine) FaroColors.Neon.copy(alpha = 0.14f) else FaroColors.Surface).padding(12.dp),
                        ) {
                            Text(who, color = color, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(m.text, fontSize = 16.sp)
                            val status = if (m.mine) {
                                val total = friends.size
                                when {
                                    total > 0 && m.ackedBy.size >= total -> " · ✓✓ recibido"
                                    m.ackedBy.isNotEmpty() -> " · ✓✓ ${m.ackedBy.size}/$total"
                                    else -> " · ✓ enviando…"
                                }
                            } else ""
                            Text(fmt.format(Date(m.atMs)) + status, color = FaroColors.Muted, fontSize = 11.sp)
                        }
                    }
                }
            }
            Column(Modifier.background(FaroColors.Surface).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(
                    Modifier.fillMaxWidth().height(116.dp).verticalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QuickPhrases.all.forEachIndexed { i, ph ->
                        if (i == 0) return@forEachIndexed
                        val sel = code == i
                        Text(
                            ph, fontSize = 13.sp, color = if (sel) FaroColors.Bg else FaroColors.Text,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(if (sel) FaroColors.Neon else FaroColors.SurfaceHi)
                                .clickable { code = if (sel) 0 else i }.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val bytes = free.toByteArray().size
                    OutlinedTextField(
                        free, { v -> if (v.toByteArray().size <= TextPayload.MAX_FREE_BYTES) free = v },
                        label = { Text("Detalle (${TextPayload.MAX_FREE_BYTES - bytes})") }, placeholder = { Text("Barra 3") },
                        singleLine = true, modifier = Modifier.weight(1f),
                    )
                    TextButton({ pollDialog = true }) { Text("📊") }
                    Button(
                        onClick = {
                            if (code == 0 && free.isBlank()) { a.toast("Elige una frase o escribe algo"); return@Button }
                            if (repo.sendText(code, free)) { code = 0; free = ""; a.startService(null) }
                        },
                        modifier = Modifier.height(56.dp), shape = RoundedCornerShape(16.dp),
                    ) { Text("Enviar") }
                }
                if (code != 0 || free.isNotBlank()) Text("Se enviará: «${QuickPhrases.text(code, free)}»", color = FaroColors.Muted, fontSize = 12.sp)
            }
        }
    }
}

// ================================================================ mapa

@Composable
fun MapScreen(repo: FaroRepository, a: UiActions) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(if (repo.prefs.planFile.isNotBlank() || !mapTilesAvailable) 1 else 0) }
    Page("Mapa", onBack = { a.navigate(Screen.Home) }) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Mapa de la zona", "Plano del festival").forEachIndexed { i, t ->
                    if (i == 0 && !mapTilesAvailable) return@forEachIndexed
                    Text(
                        t, fontWeight = FontWeight.Bold, color = if (tab == i) FaroColors.Bg else FaroColors.Text,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (tab == i) FaroColors.Neon else FaroColors.SurfaceHi)
                            .clickable { tab = i }.padding(12.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            if (tab == 0 && mapTilesAvailable) OsmMap(repo, context) else PlanView(repo, a)
        }
    }
}

private fun dot(context: Context, color: Color, label: String, emoji: String? = null): BitmapDrawable {
    val d = context.resources.displayMetrics.density
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d; isFakeBoldText = true }
    val textW = p.measureText(label)
    val w = (28 * d + textW + 8 * d).toInt()
    val h = (30 * d).toInt()
    val bmp = createBitmap(w, h)
    val c = Canvas(bmp)
    if (emoji != null) {
        p.textSize = 20 * d; c.drawText(emoji, 0f, 22 * d, p); p.textSize = 13 * d
    } else {
        p.color = color.copy(alpha = 0.3f).toArgb(); c.drawCircle(14 * d, 15 * d, 13 * d, p)
        p.color = color.toArgb(); c.drawCircle(14 * d, 15 * d, 7 * d, p)
    }
    p.color = android.graphics.Color.BLACK; p.style = Paint.Style.STROKE; p.strokeWidth = 3 * d
    c.drawText(label, 28 * d, 20 * d, p)
    p.style = Paint.Style.FILL; p.color = android.graphics.Color.WHITE
    c.drawText(label, 28 * d, 20 * d, p)
    return bmp.toDrawable(context.resources)
}

/**
 * Mapa de OpenStreetMap. Las teselas que ves con datos quedan guardadas en el móvil y
 * se muestran después sin conexión: abre esta pantalla antes del festival y recorre la zona.
 * (Respetamos la política de OSM: sin descargas masivas automáticas.)
 */
/**
 * Fuente de los mapas. Con un servidor configurado (Stadia Maps, MapTiler…) se usa ese; si no,
 * la versión completa usa los servidores de OpenStreetMap (uso personal ligero) y la de Google
 * Play no carga mapa de fondo (la política de OSM prohíbe distribuir una app que los use).
 */
internal fun mapTileSource(): org.osmdroid.tileprovider.tilesource.ITileSource {
    val template = com.faro.app.BuildConfig.MAP_TILES
    if (template.isBlank()) return if (com.faro.app.BuildConfig.SMS_DIRECT) TileSourceFactory.MAPNIK else EmptyTiles
    return object : org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase(
        "FaroTiles", 0, 20, 256, "", arrayOf(template), com.faro.app.BuildConfig.MAP_ATTRIBUTION,
    ) {
        override fun getTileURLString(index: Long): String = template
            .replace("{z}", org.osmdroid.util.MapTileIndex.getZoom(index).toString())
            .replace("{x}", org.osmdroid.util.MapTileIndex.getX(index).toString())
            .replace("{y}", org.osmdroid.util.MapTileIndex.getY(index).toString())
    }
}

private object EmptyTiles : org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase("Vacio", 0, 20, 256, "", arrayOf("http://localhost/")) {
    override fun getTileURLString(index: Long) = ""
}

internal val mapTilesAvailable get() = com.faro.app.BuildConfig.MAP_TILES.isNotBlank() || com.faro.app.BuildConfig.SMS_DIRECT

@Composable
private fun OsmMap(repo: FaroRepository, context: Context) {
    val friends by repo.friends.collectAsStateWithLifecycle()
    val spots by repo.spots.collectAsStateWithLifecycle()
    val fix by repo.myFix.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var centered by remember { mutableStateOf(false) }
    val map = remember {
        Configuration.getInstance().apply {
            userAgentValue = context.packageName
            osmdroidBasePath = File(context.filesDir, "osmdroid")
            osmdroidTileCache = File(context.filesDir, "osmdroid/tiles")
            tileFileSystemCacheMaxBytes = 300L * 1024 * 1024
        }
        MapView(context).apply {
            setTileSource(mapTileSource())
            setMultiTouchControls(true)
            controller.setZoom(17.0)
            isTilesScaledToDpi = true
        }
    }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) map.onResume()
            if (e == Lifecycle.Event.ON_PAUSE) map.onPause()
        }
        lifecycle.addObserver(obs)
        map.onResume()
        onDispose { lifecycle.removeObserver(obs); map.onPause(); map.onDetach() }
    }
    Column {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView({ map }, Modifier.fillMaxSize()) { mv ->
                mv.overlays.clear()
                fun add(lat: Double, lon: Double, icon: BitmapDrawable, title: String) {
                    mv.overlays.add(Marker(mv).apply {
                        position = OsmPoint(lat, lon); this.icon = icon; this.title = title
                        setAnchor(0.08f, 0.5f)
                    })
                }
                val trk = repo.fest.track()
                if (trk.size >= 2) mv.overlays.add(org.osmdroid.views.overlay.Polyline(mv).apply {
                    setPoints(trk.map { OsmPoint(it.first, it.second) })
                    outlinePaint.color = FaroColors.Magenta.toArgb(); outlinePaint.strokeWidth = 8f
                })
                repo.fest.memories.value.filter { it.lat != null }.forEach { add(it.lat!!, it.lon!!, dot(context, FaroColors.Amber, "", "📸"), "Foto") }
                repo.fest.lineup.value?.pois?.forEach { add(it.lat, it.lon, dot(context, FaroColors.Lime, it.name.ifBlank { it.type.label }, it.type.emoji), it.name) }
                spots.forEach { add(it.lat, it.lon, dot(context, FaroColors.Lime, it.label, it.emoji), it.label) }
                friends.filter { it.hasFix }.forEach { add(it.lat!!, it.lon!!, dot(context, FaroColors.member(it.memberId), it.name), it.name) }
                fix?.let {
                    add(it.lat, it.lon, dot(context, FaroColors.Neon, "Tú"), "Tú")
                    if (!centered) { mv.controller.setCenter(OsmPoint(it.lat, it.lon)); centered = true }
                }
                mv.invalidate()
            }
            Text(
                "© OpenStreetMap", fontSize = 10.sp, color = Color.Black,
                modifier = Modifier.align(Alignment.BottomEnd).background(Color.White.copy(alpha = 0.7f)).padding(horizontal = 4.dp),
            )
        }
        Text(
            "Sin datos se ve lo que ya hayas abierto antes: recorre la zona del festival en este mapa con cobertura para que quede guardada.",
            color = FaroColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(12.dp),
        )
    }
}

/** Plano oficial del festival (foto o imagen) calibrado con dos puntos reales. */
@Composable
private fun PlanView(repo: FaroRepository, a: UiActions) {
    val context = LocalContext.current
    val friends by repo.friends.collectAsStateWithLifecycle()
    val spots by repo.spots.collectAsStateWithLifecycle()
    val fix by repo.myFix.collectAsStateWithLifecycle()
    var file by remember { mutableStateOf(repo.prefs.planFile) }
    val points = remember { mutableStateListOf<ControlPoint>().apply { addAll(repo.prefs.planPoints) } }
    var tapped by remember { mutableStateOf<ImgPoint?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val dest = File(context.filesDir, "plano.img")
        runCatching { context.contentResolver.openInputStream(uri)!!.use { i -> dest.outputStream().use { i.copyTo(it) } } }
            .onSuccess {
                repo.prefs.planFile = dest.absolutePath; repo.prefs.planPoints = emptyList()
                points.clear(); file = dest.absolutePath + "#" + System.currentTimeMillis(); zoom = 1f; pan = Offset.Zero
            }
            .onFailure { a.toast("No se pudo abrir la imagen") }
    }
    val bitmap = remember(file) { file.substringBefore("#").takeIf { it.isNotBlank() }?.let { decodeSampled(it, 2048) } }
    val cal = remember(points.toList()) { if (points.size == 2) runCatching { PlanCalibration(points[0], points[1]) }.getOrNull() else null }

    if (bitmap == null) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Usa el plano oficial del festival", style = MaterialTheme.typography.titleMedium)
            Text(
                "Haz una foto al plano (o descarga la imagen de la web del festival) y cárgala aquí. Funciona 100 % sin conexión " +
                    "y es mucho más útil que un mapa de calles: muestra escenarios, barras y salidas.",
                color = FaroColors.Muted,
            )
            Button({ picker.launch("image/*") }, Modifier.fillMaxWidth().height(52.dp)) { Text("Cargar plano") }
        }
        return
    }
    val iw = bitmap.width.toFloat(); val ih = bitmap.height.toFloat()
    val fit = if (size.width == 0) 1f else min(size.width / iw, size.height / ih)
    val total = fit * zoom
    // Centrado inicial: el desplazamiento del usuario (pan) se suma al centrado.
    val base = Offset((size.width - iw * fit) / 2f, (size.height - ih * fit) / 2f)
    val origin = base + pan
    fun toScreen(p: ImgPoint) = Offset(origin.x + p.x.toFloat() * total, origin.y + p.y.toFloat() * total)

    Column {
        Box(
            Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(0.dp)).background(Color.Black)
                .testTag("plan")
                .onSizeChanged { size = it }
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, p, z, _ ->
                        val nz = (zoom * z).coerceIn(0.5f, 8f)
                        val o = base + pan
                        pan = centroid - (centroid - o) * (nz / zoom) + p - base
                        zoom = nz
                    }
                }
                .pointerInput(cal == null, total, origin) {
                    detectTapGestures { o -> if (cal == null) tapped = ImgPoint(((o.x - origin.x) / total).toDouble(), ((o.y - origin.y) / total).toDouble()) }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawImage(bitmap.asImageBitmap(), dstOffset = IntOffset(origin.x.toInt(), origin.y.toInt()), dstSize = IntSize((iw * total).toInt(), (ih * total).toInt()))
                val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = 36f; isFakeBoldText = true }
                fun mark(g: GeoPoint, c: Color, label: String) {
                    val s = toScreen(cal!!.toImage(g))
                    drawCircle(c.copy(alpha = 0.35f), 30f, s); drawCircle(c, 14f, s)
                    paint.color = android.graphics.Color.BLACK; paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = 6f
                    drawContext.canvas.nativeCanvas.drawText(label, s.x + 22f, s.y + 12f, paint)
                    paint.color = android.graphics.Color.WHITE; paint.style = android.graphics.Paint.Style.FILL
                    drawContext.canvas.nativeCanvas.drawText(label, s.x + 22f, s.y + 12f, paint)
                }
                if (cal != null) {
                    spots.forEach { mark(GeoPoint(it.lat, it.lon), FaroColors.Lime, "${it.emoji} ${it.label}") }
                    friends.filter { it.hasFix }.forEach { mark(GeoPoint(it.lat!!, it.lon!!), FaroColors.member(it.memberId), it.name) }
                    fix?.let { mark(GeoPoint(it.lat, it.lon), FaroColors.Neon, "Tú") }
                } else {
                    points.forEach { cp -> drawCircle(FaroColors.Lime, 16f, toScreen(cp.img), style = Stroke(6f)) }
                    tapped?.let { t ->
                        val s = toScreen(t)
                        drawLine(FaroColors.Magenta, s - Offset(40f, 0f), s + Offset(40f, 0f), 5f)
                        drawLine(FaroColors.Magenta, s - Offset(0f, 40f), s + Offset(0f, 40f), 5f)
                    }
                }
            }
        }
        Column(Modifier.background(FaroColors.Surface).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cal == null) {
                Text("Calibrar (${points.size}/2)", fontWeight = FontWeight.Bold)
                Text(
                    if (points.isEmpty()) "1) Ve a un sitio fácil de reconocer (una entrada, un escenario). 2) Toca ese punto en el plano. 3) Pulsa «Estoy aquí»."
                    else "Ahora ve a otro sitio reconocible, cuanto más lejos mejor (100 m o más), tócalo en el plano y pulsa «Estoy aquí».",
                    color = FaroColors.Muted, fontSize = 13.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val f = fix ?: run { a.toast("Esperando al GPS…"); return@Button }
                            val t = tapped ?: run { a.toast("Primero toca en el plano dónde estás"); return@Button }
                            if (f.accuracy > 30) a.toast("GPS poco preciso (±${f.accuracy.toInt()} m): mejor esperar unos segundos")
                            val cp = ControlPoint(t, GeoPoint(f.lat, f.lon))
                            if (points.size == 1) {
                                val test = runCatching { PlanCalibration(points[0], cp) }
                                if (test.isFailure) { a.toast(test.exceptionOrNull()?.message ?: "Puntos no válidos"); return@Button }
                            }
                            points.add(cp); tapped = null
                            repo.prefs.planPoints = points.toList()
                        },
                        enabled = tapped != null,
                        modifier = Modifier.weight(1f),
                    ) { Text("Estoy aquí") }
                    OutlinedButton({ picker.launch("image/*") }) { Text("Otro plano") }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("✓ Plano calibrado", color = FaroColors.Lime, modifier = Modifier.weight(1f))
                    TextButton({ points.clear(); repo.prefs.planPoints = emptyList() }) { Text("Recalibrar") }
                    TextButton({ picker.launch("image/*") }) { Text("Otro plano") }
                }
            }
        }
    }
}

private fun decodeSampled(path: String, max: Int): Bitmap? = runCatching {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, o)
    var s = 1
    while (o.outWidth / s > max || o.outHeight / s > max) s *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })
}.getOrNull()

// ================================================================ guía de permisos y batería

data class GuideItem(val title: String, val why: String, val ok: Boolean, val action: String?, val onAction: (() -> Unit)?)

@Composable
fun SetupGuideScreen(repo: FaroRepository, a: UiActions, permsVersion: Int) {
    val context = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val v = permsVersion
    val pm = context.getSystemService(PowerManager::class.java)
    val exempt = pm.isIgnoringBatteryOptimizations(context.packageName)
    val bt = context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == true
    val lm = context.getSystemService(android.location.LocationManager::class.java)
    val locOn = lm != null && androidx.core.location.LocationManagerCompat.isLocationEnabled(lm)
    val wifiOn = context.getSystemService(android.net.wifi.WifiManager::class.java)?.isWifiEnabled == true
    val hasUwb = Permissions.uwb(context).isNotEmpty()

    val items = buildList {
        add(GuideItem("Ubicación precisa", "Para saber dónde estás. Elige «Mientras se usa la app» y deja activada «Ubicación precisa». No hace falta «Todo el tiempo»: Faro sigue funcionando con su notificación fija.",
            Permissions.hasLocation(context), "Permitir", a.requestAllPermissions))
        if (Build.VERSION.SDK_INT >= 31) add(GuideItem("Dispositivos cercanos (Bluetooth)", "Para hablar con los móviles de tu grupo y con la malla sin internet.",
            Permissions.hasBluetooth(context), "Permitir", a.requestAllPermissions))
        if (Build.VERSION.SDK_INT >= 33) add(GuideItem("Notificaciones", "Para avisarte cuando alguien te busca o te escribe, y para la notificación fija que mantiene Faro vivo.",
            Permissions.notifications().all { Permissions.granted(context, it) }, "Permitir", a.requestAllPermissions))
        if (Build.VERSION.SDK_INT >= 33) add(GuideItem("Dispositivos Wi‑Fi cercanos", "Para Wi‑Fi Aware: más alcance que Bluetooth sin necesitar router.",
            Permissions.nearbyWifi().all { Permissions.granted(context, it) }, "Permitir", a.requestAllPermissions))
        if (hasUwb) add(GuideItem("Banda ultraancha (UWB)", "Tu móvil tiene UWB: flecha exacta en los últimos metros.",
            Permissions.uwb(context).all { Permissions.granted(context, it) }, "Permitir", a.requestAllPermissions))
        add(GuideItem("Batería sin restricciones", "Imprescindible: si no, Android cierra Faro con la pantalla apagada y dejas de recibir a tu grupo.",
            exempt, "Quitar optimización", a.requestBatteryExemption))
        add(GuideItem("Bluetooth activado", "Déjalo encendido todo el festival.", bt, "Abrir ajustes") { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) })
        add(GuideItem("Ubicación del sistema activada", "El interruptor general de ubicación del móvil.", locOn, "Abrir ajustes") { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) })
        add(GuideItem("Wi‑Fi activado (aunque no estés conectado)", "Necesario para Wi‑Fi Aware. No gasta datos.", wifiOn, "Abrir ajustes") { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) })
        add(GuideItem("SMS (opcional)", "Solo si activas el respaldo por SMS en Ajustes.", Permissions.hasSms(context), null, null))
        add(GuideItem("Cámara (solo para el QR)", "Se pide al escanear. Si prefieres, usa la invitación por enlace.", true, null, null))
    }
    val pending = items.count { !it.ok && it.action != null }

    Page("Puesta a punto", onBack = { a.navigate(Screen.Home) }) {
        LazyColumn(Modifier.testTag("scroll"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(
                    if (pending == 0) "✓ Todo listo. Faro funcionará con la pantalla apagada." else "Faltan $pending ajustes para que Faro funcione bien sin cobertura.",
                    color = if (pending == 0) FaroColors.Lime else FaroColors.Amber, fontWeight = FontWeight.Bold,
                )
            }
            items(items) { it ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(FaroColors.Surface)
                        .border(1.dp, if (it.ok) FaroColors.Lime.copy(alpha = 0.4f) else FaroColors.Amber.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                        .padding(14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (it.ok) "✓" else "•", color = if (it.ok) FaroColors.Lime else FaroColors.Amber, fontWeight = FontWeight.Black, fontSize = 18.sp)
                        Spacer(Modifier.width(10.dp))
                        Text(it.title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (!it.ok && it.action != null) TextButton({ it.onAction?.invoke() }) { Text(it.action) }
                    }
                    Text(it.why, color = FaroColors.Muted, fontSize = 13.sp)
                }
            }
            item { ManufacturerTips(context) }
        }
    }
}

@Composable
private fun ManufacturerTips(context: Context) {
    val brand = Build.MANUFACTURER.lowercase(Locale.ROOT)
    val (name, steps) = when {
        "xiaomi" in brand || "redmi" in brand || "poco" in brand -> "Xiaomi / Redmi / POCO" to listOf(
            "Ajustes → Apps → Gestionar apps → Faro → Ahorro de batería → «Sin restricciones».",
            "En la misma pantalla: «Inicio automático» → activado.",
            "Abre las apps recientes, mantén pulsado Faro y toca el candado 🔒 para que no se cierre al limpiar.",
        )
        "samsung" in brand -> "Samsung" to listOf(
            "Ajustes → Aplicaciones → Faro → Batería → «Sin restricciones».",
            "Ajustes → Mantenimiento del dispositivo → Batería → Límites de uso en segundo plano: quita Faro de «Aplicaciones en suspensión» y «en suspensión profunda».",
            "Desactiva «Poner aplicaciones no usadas en suspensión».",
        )
        "huawei" in brand || "honor" in brand -> "Huawei / Honor" to listOf(
            "Ajustes → Batería → Inicio de aplicaciones → Faro: desactiva «Gestionar automáticamente» y activa las tres opciones (inicio automático, inicio secundario y ejecución en segundo plano).",
            "Bloquea Faro en apps recientes (desliza hacia abajo sobre la tarjeta).",
        )
        "oppo" in brand || "realme" in brand || "oneplus" in brand -> "OPPO / realme / OnePlus" to listOf(
            "Ajustes → Batería → Más ajustes / Optimización de batería → Faro → «No optimizar».",
            "Ajustes → Apps → Faro → Uso de batería → permite «Actividad en segundo plano» e «Inicio automático».",
            "Bloquea Faro en apps recientes.",
        )
        "vivo" in brand -> "vivo" to listOf(
            "Ajustes → Batería → Consumo en segundo plano alto → activa Faro.",
            "i Manager → Gestor de apps → Inicio automático → Faro activado.",
        )
        "google" in brand -> "Google Pixel" to listOf("Con «Batería sin restricciones» es suficiente.")
        else -> Build.MANUFACTURER to listOf(
            "Ajustes → Apps → Faro → Batería → «Sin restricciones».",
            "Si tu móvil tiene «Inicio automático» o «Apps protegidas», activa Faro ahí también.",
        )
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(FaroColors.SurfaceHi).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Extra para tu móvil ($name)", fontWeight = FontWeight.Bold)
        steps.forEachIndexed { i, s -> Text("${i + 1}. $s", color = FaroColors.Muted, fontSize = 13.sp) }
        Row {
            TextButton({
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }) { Text("Abrir ajustes de Faro") }
            TextButton({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://dontkillmyapp.com/$brand".toUri())) } }) { Text("Más ayuda") }
        }
        Text("Consejo: si quitas los datos móviles ahorrarás batería y Faro seguirá funcionando por Bluetooth, Wi‑Fi Aware y LoRa (perderás internet y SMS).", color = FaroColors.Muted, fontSize = 12.sp)
    }
}

// ================================================================ selector de nodo LoRa

@Composable
fun LoraPickerDialog(repo: FaroRepository, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val found = remember { mutableStateListOf<Pair<String, String>>() }
    var scanning by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        LoraBridge.scan(context, onFound = { n, ad -> if (found.none { it.second == ad }) found.add(n to ad) }, onEnd = { scanning = false })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nodo LoRa Meshtastic") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Enciende el nodo cerca del móvil. La primera vez Android pedirá un PIN: es el que muestra la pantalla del nodo (o 123456 si no tiene pantalla). " +
                        "Recuerda configurar la región EU_868 en la app Meshtastic.",
                    color = FaroColors.Muted, fontSize = 13.sp,
                )
                if (scanning) Text("Buscando…", color = FaroColors.Neon)
                if (!scanning && found.isEmpty()) Text("No se ha encontrado ningún nodo.", color = FaroColors.Amber)
                found.forEach { (n, ad) ->
                    Text(
                        "📡 $n  ($ad)",
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(FaroColors.SurfaceHi)
                            .clickable { repo.prefs.loraAddress = ad; repo.prefs.loraName = n; onDismiss() }.padding(12.dp),
                    )
                }
            }
        },
        confirmButton = {
            if (repo.prefs.loraAddress.isNotBlank()) TextButton({ repo.prefs.loraAddress = ""; repo.prefs.loraName = ""; onDismiss() }) {
                Text("Desvincular", color = FaroColors.Danger)
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cerrar") } },
    )
}

