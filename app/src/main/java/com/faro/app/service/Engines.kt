package com.faro.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Looper
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.faro.app.core.FixAverager
import com.faro.app.core.Geo
import com.faro.app.core.RadioPlan
import com.faro.app.core.RawPacket
import com.faro.app.core.SmsCodec
import com.faro.app.data.MyFix
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

object Permissions {
    /** "android.hardware.uwb" (la constante es de API 34, pero el chip existe desde Android 12). */
    const val FEATURE_UWB = "android.hardware.uwb"

    fun granted(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED

    fun bluetooth(): List<String> = if (Build.VERSION.SDK_INT >= 31) listOf(
        Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT,
    ) else emptyList()

    fun location() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun notifications(): List<String> =
        if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    fun sms() = listOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)

    /** Wi‑Fi Aware (Android 13+): "Dispositivos Wi‑Fi cercanos". */
    fun nearbyWifi(): List<String> = if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.NEARBY_WIFI_DEVICES) else emptyList()

    /** UWB (Android 12+), solo si el móvil tiene el chip. */
    fun uwb(c: Context): List<String> =
        if (Build.VERSION.SDK_INT >= 31 && c.packageManager.hasSystemFeature(FEATURE_UWB)) listOf(Manifest.permission.UWB_RANGING)
        else emptyList()

    /** Detector de pasos del sistema (Android 10+). Sin él se usa el acelerómetro. */
    fun activity(): List<String> = if (Build.VERSION.SDK_INT >= 29) listOf(Manifest.permission.ACTIVITY_RECOGNITION) else emptyList()

    /** Módulo Ranging de Android 16 (Bluetooth Channel Sounding, UWB y RTT unificados). */
    fun ranging(): List<String> = if (Build.VERSION.SDK_INT >= 36) listOf(Manifest.permission.RANGING) else emptyList()

    fun core() = bluetooth() + location() + notifications()
    fun all(c: Context) = core() + nearbyWifi() + uwb(c) + activity() + ranging()

    fun camera(): List<String> = listOf(Manifest.permission.CAMERA)

    fun hasBluetooth(c: Context) = bluetooth().all { granted(c, it) } &&
        (Build.VERSION.SDK_INT >= 31 || granted(c, Manifest.permission.ACCESS_FINE_LOCATION))
    fun hasLocation(c: Context) = granted(c, Manifest.permission.ACCESS_FINE_LOCATION)
    fun hasSms(c: Context) = sms().all { granted(c, it) }
}

/**
 * GPS adaptativo a través de Fused Location: en reposo usa ubicación aproximada
 * (antenas/Wi‑Fi, casi sin gasto) y solo enciende el GPS de alta precisión al buscar.
 */
@SuppressLint("MissingPermission")
class LocationEngine(context: Context, private val onFix: (MyFix) -> Unit) {
    private val client = LocationServices.getFusedLocationProviderClient(context)
    private var current: Triple<Long, Float, Boolean>? = null
    private val recent = ArrayDeque<Location>()

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val l = result.lastLocation ?: return
            // Descarta lecturas malas (rebotes en escenarios) si ya hay una buena reciente.
            val prev = recent.lastOrNull()
            if (prev != null && l.accuracy > 60 && prev.accuracy < 25 && l.time - prev.time < 60_000) return
            recent.addLast(l)
            while (recent.size > 6) recent.removeFirst()
            val moving = l.hasSpeed() && l.speed > 0.8f
            // Quieto: media ponderada de las últimas lecturas (reduce el error ~a la mitad).
            val avg = if (!moving && stationary) FixAverager.average(
                recent.filter { l.time - it.time < 90_000 }.map { FixAverager.Sample(it.latitude, it.longitude, it.accuracy.toDouble()) },
            ) else null
            onFix(
                MyFix(
                    avg?.lat ?: l.latitude, avg?.lon ?: l.longitude, avg?.accuracy?.toFloat() ?: l.accuracy,
                    l.time / 1000, if (l.hasSpeed()) l.speed else 0f,
                    if (l.hasBearing() && l.hasSpeed() && l.speed > 1.2f) l.bearing else null,
                ),
            )
        }
    }

    /** Estoy quieto si las últimas posiciones caben en un círculo de 15 m. */
    val stationary: Boolean
        get() {
            if (recent.size < 3) return false
            val a = recent.first()
            return recent.all { Geo.distance(a.latitude, a.longitude, it.latitude, it.longitude) < 15 }
        }

    fun apply(plan: RadioPlan) {
        val key = Triple(plan.locationIntervalMs, plan.locationMinDistanceM, plan.highAccuracy)
        if (key == current) return
        current = key
        val req = LocationRequest.Builder(
            if (plan.highAccuracy) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY,
            plan.locationIntervalMs,
        )
            .setMinUpdateIntervalMillis(plan.locationIntervalMs / 2)
            .setMinUpdateDistanceMeters(plan.locationMinDistanceM)
            // En reposo agrupa entregas: el sistema despierta la app menos veces.
            .setMaxUpdateDelayMillis(if (plan.highAccuracy) 0 else plan.locationIntervalMs * 2)
            .setWaitForAccurateLocation(false)
            .build()
        runCatching {
            client.removeLocationUpdates(callback)
            client.requestLocationUpdates(req, callback, Looper.getMainLooper())
        }.onFailure { Log.w("FaroLoc", "requestLocationUpdates", it) }
    }

    fun stop() {
        current = null
        runCatching { client.removeLocationUpdates(callback) }
    }
}

/**
 * Cliente del servidor de relevo opcional. Un único intercambio UDP de ~60 bytes:
 * enviar los míos y recibir los del grupo en la misma ventana de radio. Funciona con
 * media barra de cobertura, donde una petición HTTPS con TLS ni siquiera llegaría a negociar.
 */
class RelayClient(private val context: Context) {
    fun hasNetwork(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun exchange(host: String, port: Int, room: ByteArray, mine: List<RawPacket>): Result<List<RawPacket>> =
        com.faro.app.core.RelayTransport.exchange(host, port, room, mine)
}

class SmsSender(private val context: Context) {
    /** SMS de texto normal (para contactos de emergencia sin Faro). Divide si es largo. */
    fun sendText(numbers: List<String>, text: String): Boolean {
        if (numbers.isEmpty() || !Permissions.granted(context, android.Manifest.permission.SEND_SMS)) return false
        val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        var ok = false
        numbers.forEach { n ->
            runCatching { val parts = sms!!.divideMessage(text); sms.sendMultipartTextMessage(n, null, parts, null, null); ok = true }
                .onFailure { Log.w("FaroSms", "texto", it) }
        }
        return ok
    }

    fun send(numbers: List<String>, packet: RawPacket): Boolean {
        if (numbers.isEmpty() || !Permissions.hasSms(context)) return false
        val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        val body = SmsCodec.encode(packet)
        var ok = false
        numbers.forEach { n ->
            runCatching { sms?.sendTextMessage(n, null, body, null, null); ok = true }
                .onFailure { Log.w("FaroSms", "send", it) }
        }
        return ok
    }
}
