package com.faro.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.faro.app.core.LightCode
import com.faro.app.core.LightDetector
import com.faro.app.data.FaroRepository
import com.faro.app.service.Permissions
import kotlinx.coroutines.delay
import kotlin.math.atan

// =========================================================================== baliza (quien es buscado)

/**
 * Pantalla a pleno brillo que parpadea con el código de Faro (y la linterna a la vez si se
 * quiere). Sigue sirviendo a simple vista: el amigo ve un destello blanco irregular.
 */
@Composable
fun BeaconScreen(onClose: () -> Unit, onStart: () -> Unit) {
    val context = LocalContext.current
    val colors = listOf(Color.White, FaroColors.Neon, FaroColors.Magenta, FaroColors.Lime, FaroColors.Amber)
    var idx by remember { mutableIntStateOf(0) }
    var coded by remember { mutableStateOf(true) }
    var torch by remember { mutableStateOf(false) }
    var on by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { onStart() }
    val torchId = remember {
        runCatching {
            val cm = context.getSystemService(CameraManager::class.java)
            cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        }.getOrNull()
    }
    LaunchedEffect(coded, torch) {
        val cm = context.getSystemService(CameraManager::class.java)
        var last: Boolean? = null
        while (true) {
            on = !coded || LightCode.isOn(System.currentTimeMillis())
            if (torch && torchId != null && on != last) runCatching { cm.setTorchMode(torchId, on) }
            last = on
            delay(15)
        }
    }
    DisposableEffect(Unit) {
        onDispose { torchId?.let { id -> runCatching { context.getSystemService(CameraManager::class.java).setTorchMode(id, false) } } }
    }
    androidx.activity.compose.BackHandler(onBack = onClose)
    Box(
        Modifier.fillMaxSize().background(if (on) colors[idx] else Color.Black).clickable { idx = (idx + 1) % colors.size },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.safeDrawingPadding().padding(20.dp).background(Color.Black.copy(alpha = 0.55f), androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                if (coded) "Levanta el móvil por encima de la cabeza, con la pantalla hacia donde está tu amigo. Su cámara reconoce este destello entre todas las luces."
                else "Luz fija. Toca la pantalla para cambiar de color.",
                color = Color.White, textAlign = TextAlign.Center, fontSize = 14.sp,
            )
            Text("Destellos lentos (≤ 1,5 por segundo). Si tienes fotosensibilidad, usa la luz fija.", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp, textAlign = TextAlign.Center)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                val bc = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)
                Button({ coded = !coded }, colors = bc) { Text(if (coded) "Fija" else "Código") }
                if (torchId != null) Button({ torch = !torch }, colors = bc) { Text(if (torch) "Sin linterna" else "+ Linterna") }
                Button(onClose, colors = bc) { Text("Cerrar") }
            }
        }
    }
}

// =========================================================================== buscador (quien busca)

/** Lo que la pantalla necesita de la cámara. */
private class LightCamera(private val context: Context, private val onBlocks: (Long, FloatArray) -> Unit) {
    val cols = 24; val rows = 32           // rejilla en vertical (retrato)
    var hfovDeg = 60.0; private set
    private var thread: HandlerThread? = null
    private var device: CameraDevice? = null
    private var reader: ImageReader? = null
    private var session: CameraCaptureSession? = null
    private var sensorOrientation = 90

    @SuppressLint("MissingPermission")
    fun open(texture: SurfaceTexture) {
        val cm = context.getSystemService(CameraManager::class.java) ?: return
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: return
        val ch = cm.getCameraCharacteristics(id)
        sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        // Campo de visión horizontal con el móvil en vertical
        val size = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val f = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        if (size != null && f != null && f > 0) {
            val across = if (sensorOrientation % 180 == 90) size.height else size.width
            hfovDeg = Math.toDegrees(2 * atan(across / (2.0 * f)))
        }
        val t = HandlerThread("faro-light").also { it.start() }; thread = t
        val h = Handler(t.looper)
        val r = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 3); reader = r
        r.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val p = img.planes[0]
                onBlocks(img.timestamp / 1_000_000, blocks(p.buffer, p.rowStride, img.width, img.height))
            } finally { img.close() }
        }, h)
        texture.setDefaultBufferSize(640, 480)
        val preview = Surface(texture)
        cm.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) {
                device = d
                runCatching {
                    @Suppress("DEPRECATION")
                    d.createCaptureSession(listOf(preview, r.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            session = s
                            val req = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(preview); addTarget(r.surface)
                                // De noche la cámara sube la exposición y "quema" las luces: la bajo
                                ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let { set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, (it.lower / 2)) }
                                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, android.util.Range(15, 30))
                            }.build()
                            runCatching { s.setRepeatingRequest(req, null, h) }
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) = Unit
                    }, h)
                }.onFailure { Log.w("FaroLight", "session", it) }
            }
            override fun onDisconnected(d: CameraDevice) { d.close() }
            override fun onError(d: CameraDevice, error: Int) { d.close() }
        }, h)
    }

    /** Brillo máximo de cada bloque, ya girado a vertical. */
    private fun blocks(buf: java.nio.ByteBuffer, stride: Int, w: Int, h: Int): FloatArray {
        val out = FloatArray(cols * rows)
        // Rejilla en coordenadas del sensor (apaisado): rows × cols intercambiados
        val sc = if (sensorOrientation % 180 == 90) rows else cols
        val sr = if (sensorOrientation % 180 == 90) cols else rows
        val raw = FloatArray(sc * sr)
        for (y in 0 until h step 2) {
            val by = y * sr / h
            for (x in 0 until w step 2) {
                val v = (buf.get(y * stride + x).toInt() and 0xFF) / 255f
                val i = by * sc + x * sc / w
                if (v > raw[i]) raw[i] = v
            }
        }
        for (y in 0 until rows) for (x in 0 until cols) {
            // Paso del sensor a la pantalla en vertical
            val (sx, sy) = when (sensorOrientation) {
                90 -> y to (sr - 1 - x)
                270 -> (sc - 1 - y) to x
                180 -> (sc - 1 - x) to (sr - 1 - y)
                else -> x to y
            }
            out[y * cols + x] = raw[sy.coerceIn(0, sr - 1) * sc + sx.coerceIn(0, sc - 1)]
        }
        return out
    }

    fun close() {
        runCatching { session?.close(); device?.close(); reader?.close() }
        thread?.quitSafely()
    }
}

@Composable
fun LightFinderScreen(repo: FaroRepository, a: UiActions, friendId: Int, onClose: () -> Unit) {
    val context = LocalContext.current
    val hasCam = Permissions.granted(context, Manifest.permission.CAMERA)
    LaunchedEffect(Unit) { if (!hasCam) a.requestPermission(Manifest.permission.CAMERA) }
    val friends by repo.friends.collectAsStateWithLifecycle()
    val myFix by repo.myFix.collectAsStateWithLifecycle()
    val friend = friends.firstOrNull { it.memberId == friendId }
    val heading = rememberHeading(myFix)
    val headingNow = rememberUpdated(heading)
    var found by remember { mutableStateOf<LightDetector.Detection?>(null) }
    var confirmed by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var weak by remember { mutableDoubleStateOf(0.0) }
    androidx.activity.compose.BackHandler(onBack = onClose)

    // Giroscopio: cuánto gira la cámara (para estabilizar la imagen)
    val pan = remember { doubleArrayOf(0.0, 0.0) }
    val camRef = remember { arrayOfNulls<LightCamera>(1) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(SensorManager::class.java)
        val gyro = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        var lastT = 0L
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                if (lastT != 0L) {
                    val dt = (e.timestamp - lastT) / 1e9
                    val cam = camRef[0]
                    val kx = (cam?.cols ?: 24) / Math.toRadians(cam?.hfovDeg ?: 60.0)
                    val ky = (cam?.rows ?: 32) / Math.toRadians((cam?.hfovDeg ?: 60.0) * 4 / 3)
                    synchronized(pan) {
                        pan[0] -= e.values[1] * dt * kx   // giro a la izquierda: la escena se va a la derecha
                        pan[1] -= e.values[0] * dt * ky   // levantar el móvil: la escena baja
                    }
                }
                lastT = e.timestamp
            }
            override fun onAccuracyChanged(s: Sensor?, acc: Int) = Unit
        }
        gyro?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_GAME) }
        onDispose { sm?.unregisterListener(l) }
    }

    val detector = remember { LightDetector(24, 32) }
    var lastDetect by remember { mutableLongStateOf(0L) }
    var prev by remember { mutableStateOf<LightDetector.Detection?>(null) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (hasCam) {
            Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).align(Alignment.Center)) {
                AndroidView(factory = { ctx ->
                    TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                val cam = LightCamera(ctx) { t, blocks ->
                                    val (px, py) = synchronized(pan) { pan[0] to pan[1] }
                                    synchronized(detector) {
                                        detector.addFrame(t, blocks, px, py)
                                        progress = (detector.ready.let { if (it) 1f else 0.5f })
                                        if (t - lastDetect > 1_000) {
                                            lastDetect = t
                                            val d = detector.detect()
                                            weak = detector.lastScore
                                            // Dos detecciones seguidas en el mismo sitio antes de señalar
                                            val same = d != null && prev != null && kotlin.math.abs(d.x - prev!!.x) < 0.12 && kotlin.math.abs(d.y - prev!!.y) < 0.12
                                            prev = d
                                            if (d != null && same) {
                                                // La posición en la imagen está referida al inicio (estabilizada): la paso al ahora
                                                val camC = camRef[0]
                                                val cx = d.x - px / (camC?.cols ?: 24)
                                                val cy = d.y - py / (camC?.rows ?: 32)
                                                found = d.copy(x = cx, y = cy); confirmed = true
                                                val h = headingNow.value
                                                if (h.reliable) {
                                                    val bearing = (h.degrees + LightCode.offsetDeg(cx, camC?.hfovDeg ?: 60.0) + 360) % 360
                                                    repo.fusion.onBearing(friendId, bearing, 5.0, "Luz", System.currentTimeMillis())
                                                }
                                            } else if (d == null) confirmed = false
                                        }
                                    }
                                }
                                camRef[0] = cam
                                runCatching { cam.open(st) }
                            }
                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { camRef[0]?.close(); camRef[0] = null; return true }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                    }
                }, modifier = Modifier.fillMaxSize())
                // Marca encima de la luz del amigo
                val f = found
                if (f != null && confirmed) Canvas(Modifier.fillMaxSize()) {
                    val c = Offset((f.x * size.width).toFloat(), (f.y * size.height).toFloat())
                    drawCircle(FaroColors.Neon, radius = 46f, center = c, style = Stroke(width = 8f))
                    drawCircle(FaroColors.Neon, radius = 10f, center = c)
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp).background(Color.Black.copy(alpha = 0.6f), androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val name = friend?.name ?: "tu amigo"
            Text(
                when {
                    !hasCam -> "Necesito la cámara para buscar la luz de $name."
                    confirmed -> "¡Ahí está $name! Camina hacia el círculo."
                    progress < 1f -> "Apunta hacia donde crees que está y quédate quieto unos segundos…"
                    weak > 0.25 -> "Veo algo parecido… sigue apuntando ahí (o acercaos)."
                    else -> "Buscando el destello de $name. Pídele que levante el móvil con la baliza encendida."
                },
                color = if (confirmed) FaroColors.Lime else Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            Text("Funciona con línea de vista: a unos 10–40 m, de noche mucho mejor.", color = FaroColors.Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                Button({ a.findWithLight(friendId) }, colors = ButtonDefaults.buttonColors(containerColor = FaroColors.SurfaceHi, contentColor = Color.White)) { Text("Avisar otra vez") }
                Button(onClose, colors = ButtonDefaults.buttonColors(containerColor = FaroColors.SurfaceHi, contentColor = Color.White)) { Text("Volver") }
            }
        }
    }
}
