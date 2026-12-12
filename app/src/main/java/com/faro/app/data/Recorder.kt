package com.faro.app.data

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Timer
import java.util.concurrent.Executors
import kotlin.concurrent.fixedRateTimer

/**
 * Modo registro: graba en un archivo todo lo que miden los sensores y todo lo que entra al
 * filtro de posición, más las marcas que pone el usuario con la distancia real. Con ese
 * archivo se puede reproducir la búsqueda en el ordenador con el código real
 * ([Recording.replay]) y ajustar el simulador a la realidad.
 */
class Recorder(context: Context, private val repo: FaroRepository) {
    private val app = context.applicationContext
    private val io = Executors.newSingleThreadExecutor()
    private var out: BufferedWriter? = null
    private var file: File? = null
    private var timer: Timer? = null
    private var startMs = 0L
    @Volatile private var lines = 0

    data class State(val file: String, val startMs: Long, val events: Int, val bytes: Long, val marks: Int)
    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()
    private var marks = 0

    val dir: File get() = File(app.filesDir, "recordings").also { it.mkdirs() }
    val active get() = out != null

    fun files(): List<File> = dir.listFiles { f -> f.name.endsWith(".jsonl") }?.sortedByDescending { it.lastModified() } ?: emptyList()

    /**
     * "Solo batería": graba batería, modo, paquetes, huecos del servicio y fallos de radio SIN forzar
     * todos los sensores (el gasto medido es el de uso normal). El modo queda en la cabecera.
     */
    @Volatile var batteryOnly = false
        private set

    /** true si grabar obliga a encender todos los sensores (modo registro completo). */
    val forcesSensors: Boolean get() = active && !batteryOnly

    @Synchronized fun start(batteryOnly: Boolean = false) {
        if (out != null) return
        this.batteryOnly = batteryOnly
        val name = "faro_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date()) + ".jsonl"
        val f = File(dir, name)
        file = f; out = f.bufferedWriter(); startMs = System.currentTimeMillis(); lines = 0; marks = 0
        _state.value = State(name, startMs, 0, 0, 0)
        write(Recording.line("header", startMs, startMs, header()))
        repo.fusion.tap = NearFusion.Tap { type, nowMs, fields -> write(Recording.line(type, nowMs, System.currentTimeMillis(), fields)) }
        var n = 0
        timer = fixedRateTimer("faro-rec", daemon = true, initialDelay = 1_000, period = 1_000) {
            val now = System.currentTimeMillis()
            snapshot(now)
            if (n++ % 60 == 0) battery(now)
            if (now - startMs > MAX_MS) stop()   // como mucho 4 h por archivo
        }
    }

    @Synchronized fun stop() {
        val w = out ?: return
        repo.fusion.tap = null
        timer?.cancel(); timer = null
        out = null
        io.execute { runCatching { w.flush(); w.close() } }
        _state.value = null
    }

    /** El usuario marca la distancia real ("estamos juntos" = 0,8 m). */
    fun mark(member: Int, distance: Double?, label: String) {
        if (!active) return
        marks++
        _state.value = _state.value?.copy(marks = marks)
        val now = System.currentTimeMillis()
        write(Recording.line("mark", now, now, mapOf("m" to member, "dist" to distance, "label" to label)))
    }

    /** Otros sucesos útiles para analizar (paquetes, luz, sonido…). */
    fun log(type: String, fields: Map<String, Any?>) {
        if (!active) return
        val now = System.currentTimeMillis()
        write(Recording.line(type, now, now, fields))
    }

    private fun write(s: String) {
        val w = out ?: return
        lines++
        io.execute {
            runCatching {
                w.write(s); w.newLine()
                if (lines % 50 == 0) w.flush()
            }
        }
        if (lines % 10 == 0) _state.value = State(file?.name ?: "", startMs, lines, file?.length() ?: 0, marks)
    }

    /** Lo que estima la app cada segundo, y la flecha simple del GPS para comparar. */
    private fun snapshot(now: Long) {
        val my = repo.myFix.value
        for ((id, info) in repo.fusion.estimates.value) {
            val e = info.estimate
            val f = repo.friends.value.firstOrNull { it.memberId == id }
            val gps = if (my != null && f?.hasFix == true) com.faro.app.core.Geo.distance(my.lat, my.lon, f.lat!!, f.lon!!) else null
            write(Recording.line("est", now, now, mapOf(
                "m" to id, "dist" to e.distance, "sd" to e.distanceSigma, "brg" to e.bearing, "sb" to e.bearingSigma,
                "e" to e.east, "n" to e.north, "src" to e.sources.toList(), "gps" to gps, "hd" to info.heightDiff,
            )))
        }
    }

    private fun battery(now: Long) {
        val bm = app.getSystemService(BatteryManager::class.java) ?: return
        write(Recording.line("battery", now, now, mapOf(
            "pct" to bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            "uA" to bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
            "mode" to repo.mode.value.name,
            "rec_mode" to if (batteryOnly) "battery" else "full",
        )))
        val st = repo.status.value
        write(Recording.line("status", now, now, mapOf(
            "heard" to st.packetsHeard, "relayed" to st.packetsRelayed, "gaps" to st.tickGaps,
            "ble_adv_err" to st.bleAdvErrors, "ble_scan_err" to st.bleScanErrors,
            "adv" to st.advertising, "scan" to st.scanning, "bt" to st.bluetoothOn,
        )))
    }

    private fun header(): Map<String, Any?> {
        val pm = app.packageManager
        val sm = app.getSystemService(SensorManager::class.java)
        val cal = repo.friends.value.mapNotNull { f -> repo.prefs.pairCalibration(f.memberId)?.let { f.memberId.toString() to it } }.toMap()
        return mapOf(
            "v" to Recording.VERSION,
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "android" to Build.VERSION.SDK_INT,
            "app" to runCatching { pm.getPackageInfo(app.packageName, 0).versionName }.getOrNull(),
            "rec_mode" to if (batteryOnly) "battery" else "full",
            "member" to repo.prefs.memberId,
            "uwb" to pm.hasSystemFeature("android.hardware.uwb"),
            "rtt" to hasWifiRtt(pm),
            "aware" to pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE),
            "baro" to (sm?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null),
            "gyro" to (sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null),
            "cal" to cal,
        )
    }

    companion object {
        const val MAX_MS = 4 * 3600_000L

        /** FEATURE_WIFI_RTT existe desde Android 9 (API 28); el minSdk es 26. */
        fun hasWifiRtt(pm: PackageManager): Boolean =
            Build.VERSION.SDK_INT >= 28 && pm.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT)
    }
}
