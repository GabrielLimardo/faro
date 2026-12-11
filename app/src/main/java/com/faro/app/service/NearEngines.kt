package com.faro.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssMeasurement
import android.location.GnssMeasurementRequest
import android.location.GnssMeasurementsEvent
import android.location.GnssStatus
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.faro.app.core.Acoustic
import com.faro.app.core.Geo
import com.faro.app.core.Gnss
import com.faro.app.core.Near
import com.faro.app.core.StepCalibrator
import com.faro.app.data.MyFix
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// =========================================================================== GNSS bruto

/**
 * Medidas brutas de satélites (Android 7+). Con "seguimiento completo" (Android 12+) el
 * chip no apaga la radio entre medidas, más estable pero más gasto: solo en búsqueda fina.
 */
@SuppressLint("MissingPermission")
class GnssRawEngine(context: Context, private val onEpoch: (Long, List<Gnss.Obs>, Map<Int, Gnss.SatGeom>) -> Unit) {
    private val lm = context.getSystemService(LocationManager::class.java)
    private val geom = HashMap<Int, Gnss.SatGeom>()
    private var running = false
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val smoother = Gnss.CodeSmoother()

    private fun sys(c: Int): Gnss.Sys? = when (c) {
        GnssStatus.CONSTELLATION_GPS -> Gnss.Sys.GPS
        GnssStatus.CONSTELLATION_GALILEO -> Gnss.Sys.GALILEO
        GnssStatus.CONSTELLATION_BEIDOU -> Gnss.Sys.BEIDOU
        GnssStatus.CONSTELLATION_QZSS -> Gnss.Sys.QZSS
        else -> null
    }

    private val status = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            synchronized(geom) {
                for (i in 0 until s.satelliteCount) {
                    val sy = sys(s.getConstellationType(i)) ?: continue
                    val key = Gnss.satKey(sy, s.getSvid(i)) ?: continue
                    geom[key] = Gnss.SatGeom(s.getAzimuthDegrees(i).toDouble(), s.getElevationDegrees(i).toDouble())
                }
            }
        }
    }

    private val measCb = object : GnssMeasurementsEvent.Callback() {
        override fun onGnssMeasurementsReceived(e: GnssMeasurementsEvent) {
            val clock = e.clock
            if (!clock.hasFullBiasNanos()) return
            val list = e.measurements.mapNotNull { m ->
                val sy = sys(m.constellationType) ?: return@mapNotNull null
                val st = m.state
                val tow = (st and GnssMeasurement.STATE_TOW_DECODED) != 0 || (st and GnssMeasurement.STATE_TOW_KNOWN) != 0
                val code = (st and GnssMeasurement.STATE_CODE_LOCK) != 0
                val adrSt = m.accumulatedDeltaRangeState
                val adrOk = (adrSt and GnssMeasurement.ADR_STATE_VALID) != 0 &&
                    (adrSt and (GnssMeasurement.ADR_STATE_RESET or GnssMeasurement.ADR_STATE_CYCLE_SLIP)) == 0
                Gnss.RawMeas(
                    sy, m.svid, clock.timeNanos, clock.fullBiasNanos, if (clock.hasBiasNanos()) clock.biasNanos else 0.0,
                    m.timeOffsetNanos, m.receivedSvTimeNanos, m.receivedSvTimeUncertaintyNanos, tow && code,
                    m.cn0DbHz, m.pseudorangeRateMetersPerSecond, if (m.hasCarrierFrequencyHz()) m.carrierFrequencyHz.toDouble() else null,
                    m.accumulatedDeltaRangeMeters, adrOk,
                )
            }
            val ep = Gnss.epoch(list) ?: return
            val g = synchronized(geom) { HashMap(geom) }
            // Suavizado con la fase de la portadora (o el Doppler si no hay fase)
            onEpoch(ep.first, smoother.process(ep.first, ep.second, clock.hardwareClockDiscontinuityCount), g)
        }
    }

    fun start() {
        if (running || lm == null) return
        runCatching {
            lm.registerGnssStatusCallback(status, handler)
            if (Build.VERSION.SDK_INT >= 31) {
                lm.registerGnssMeasurementsCallback(GnssMeasurementRequest.Builder().setFullTracking(true).build(), executor, measCb)
            } else {
                @Suppress("DEPRECATION") lm.registerGnssMeasurementsCallback(measCb, handler)
            }
            running = true
        }.onFailure { Log.w("FaroGnss", "raw", it) }
    }

    fun stop() {
        if (!running) return
        smoother.reset()
        runCatching { lm?.unregisterGnssMeasurementsCallback(measCb); lm?.unregisterGnssStatusCallback(status) }
        running = false
    }
}

// =========================================================================== pasos (PDR)

/**
 * Navegación por pasos: detector de pasos del sistema (o acelerómetro si no hay permiso)
 * + rumbo de la brújula, corregido con el rumbo del GPS al andar (aprende cómo llevas el
 * móvil) y longitud de paso calibrada con el GPS.
 */
class PdrEngine(private val context: Context) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val calib = StepCalibrator()
    private var running = false
    private val matrix = FloatArray(9); private val remapped = FloatArray(9); private val orient = FloatArray(3)
    private var upright = false
    @Volatile var deviceHeading = 0.0; private set
    private var offset = 0.0
    private var offsetSamples = 0
    @Volatile var east = 0.0; private set
    @Volatile var north = 0.0; private set
    @Volatile var steps = 0; private set
    private var usingAccel = false
    private var accLp = 9.81; private var lastPeakMs = 0L; private var above = false
    private var anchor: Triple<MyFix, Int, Pair<Double, Double>>? = null

    val walkingHeading get() = (deviceHeading + offset + 360) % 360
    fun odo() = Near.Odo(east, north, steps, walkingHeading)

    fun start() {
        if (running || sm == null) return
        val stepSensor = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val canSteps = stepSensor != null && (Build.VERSION.SDK_INT < 29 || Permissions.granted(context, Manifest.permission.ACTIVITY_RECOGNITION))
        if (canSteps) sm.registerListener(this, stepSensor, SensorManager.SENSOR_DELAY_NORMAL)
        else sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { usingAccel = true; sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        running = true
    }

    fun stop() { if (running) sm?.unregisterListener(this); running = false; usingAccel = false }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(matrix, e.values)
                val tilt = abs(matrix[8])
                if (upright && tilt > 0.75f) upright = false else if (!upright && tilt < 0.6f) upright = true
                if (upright) { SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped); SensorManager.getOrientation(remapped, orient) }
                else SensorManager.getOrientation(matrix, orient)
                deviceHeading = (Math.toDegrees(orient[0].toDouble()) + 360) % 360
            }
            Sensor.TYPE_STEP_DETECTOR -> step()
            Sensor.TYPE_ACCELEROMETER -> {
                val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2].toDouble())
                accLp = 0.98 * accLp + 0.02 * m
                val now = System.currentTimeMillis()
                if (!above && m - accLp > 1.3 && now - lastPeakMs > 300) { above = true; lastPeakMs = now; step() }
                if (above && m - accLp < 0.3) above = false
            }
        }
    }

    private fun step() {
        val h = Math.toRadians(walkingHeading)
        east += calib.length * sin(h); north += calib.length * cos(h); steps++
    }

    /** Con cada posición GPS: aprende el desfase móvil↔marcha y la longitud de paso. */
    fun onFix(f: MyFix) {
        if (f.bearing != null && f.speed > 0.9 && f.accuracy < 15) {
            val d = Geo.relativeAngle(f.bearing.toDouble(), deviceHeading)
            offset = if (offsetSamples == 0) d else (offset + 0.1 * Geo.relativeAngle(d, offset) + 360) % 360
            offsetSamples++
        }
        val a = anchor
        if (a == null) { anchor = Triple(f, steps, east to north); return }
        val gps = Geo.distance(a.first.lat, a.first.lon, f.lat, f.lon)
        if (gps > 30) {
            val pdr = kotlin.math.hypot(east - a.third.first, north - a.third.second)
            val path = (steps - a.second) * calib.length
            if (path > 0 && pdr / path > 0.9) calib.observe(gps, steps - a.second, maxOf(f.accuracy, a.first.accuracy).toDouble())
            anchor = Triple(f, steps, east to north)
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
}

// =========================================================================== barómetro

class BaroEngine(context: Context) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    @Volatile var hPa: Double? = null; private set
    private var running = false
    val available get() = sm?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null

    fun start() { if (!running) sm?.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL); running = true } }
    fun stop() { if (running) sm?.unregisterListener(this); running = false }
    override fun onSensorChanged(e: SensorEvent) { val v = e.values[0].toDouble(); hPa = hPa?.let { 0.9 * it + 0.1 * v } ?: v }
    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
}

// =========================================================================== sonido (BeepBeep)

/**
 * Graba y emite el pitido. El iniciador graba 6 s y pita a los 2 s; el respondedor, al
 * recibir la propuesta por Bluetooth, graba 4 s y pita a los 2,8 s. Así los dos pitidos
 * caen dentro de ambas grabaciones aunque el aviso tarde ~1,5 s en llegar.
 */
@SuppressLint("MissingPermission")
class AcousticEngine(private val context: Context) {
    @Volatile var busy = false; private set

    fun available() = Permissions.granted(context, Manifest.permission.RECORD_AUDIO)

    fun run(initiator: Boolean, onDone: (Pair<Double, Double>?) -> Unit) {
        if (busy || !available()) { onDone(null); return }
        busy = true
        Thread {
            val res = runCatching { measure(initiator) }.onFailure { Log.w("FaroSound", "medida", it) }.getOrNull()
            busy = false
            Handler(Looper.getMainLooper()).post { onDone(res) }
        }.start()
    }

    private fun measure(initiator: Boolean): Pair<Double, Double>? {
        val fs = Acoustic.FS
        val totalS = if (initiator) 6.0 else 4.0
        val beepAtS = if (initiator) 2.0 else 2.8
        val am = context.getSystemService(AudioManager::class.java)
        val src = if (am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") MediaRecorder.AudioSource.UNPROCESSED
        else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val minBuf = AudioRecord.getMinBufferSize(fs, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val rec = AudioRecord(src, fs, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(minBuf, fs / 5 * 4))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        val chirp = Acoustic.chirp(up = initiator)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(fs).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(chirp.size * 4).build()
        track.write(chirp, 0, chirp.size, AudioTrack.WRITE_BLOCKING)
        track.setVolume(1f)
        val out = FloatArray((fs * totalS).toInt())
        var read = 0
        rec.startRecording()
        val beepAt = (fs * beepAtS).toInt()
        var played = false
        while (read < out.size) {
            val n = rec.read(out, read, minOf(2048, out.size - read), AudioRecord.READ_BLOCKING)
            if (n <= 0) break
            read += n
            if (!played && read >= beepAt) { track.play(); played = true }
        }
        rec.stop(); rec.release(); track.release()
        return Acoustic.delta(out.copyOf(read), initiator)
    }
}
