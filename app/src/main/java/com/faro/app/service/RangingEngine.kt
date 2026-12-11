package com.faro.app.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.CancellationSignal
import android.ranging.RangingCapabilities
import android.ranging.RangingData
import android.ranging.RangingDevice
import android.ranging.RangingManager
import android.ranging.RangingMeasurement
import android.ranging.RangingPreference
import android.ranging.RangingSession
import android.ranging.SessionConfig
import android.ranging.oob.DeviceHandle
import android.ranging.oob.OobInitiatorRangingConfig
import android.ranging.oob.OobResponderRangingConfig
import android.ranging.oob.TransportHandle
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.faro.app.core.Near
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Módulo Ranging de Android 16 (API 36): una sola interfaz para Bluetooth Channel Sounding
 * (BLE 6.0, ~0,3 m con fase y tiempo de ida y vuelta), UWB y Wi‑Fi RTT. El sistema elige la
 * mejor tecnología que tengan LOS DOS móviles (modo "alta precisión si se puede").
 *
 * La negociación previa (qué sabe hacer cada uno, claves de sesión) viaja por nuestro propio
 * canal cifrado, troceada en paquetes [Near.OOB]: así funciona sin emparejar los móviles y
 * sin Internet. El que tiene el número de miembro menor inicia, el otro responde.
 *
 * Es experimental: hoy solo lo traen algunos móviles recientes (Pixel 10, Galaxy S25+…);
 * en el resto [supported] es false y no se gasta nada.
 */
class RangingEngine(
    private val context: Context,
    /** Manda un paquete de campo cercano al grupo (con prioridad). */
    private val send: (ByteArray) -> Unit,
    /** Distancia medida a un amigo: (amigo, tecnología, metros, σ). */
    private val onRange: (Int, Near.Tech, Double, Double) -> Unit,
) {
    private val exec: Executor = Executors.newSingleThreadExecutor()
    private val assemblers = HashMap<Int, Near.OobAssembler>()
    @Volatile var capable = false; private set
    @Volatile var status: String? = null; private set
    private var impl: Any? = null

    val supported: Boolean
        get() = Build.VERSION.SDK_INT >= 36 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RANGING) == PackageManager.PERMISSION_GRANTED &&
            capable

    /** Comprueba qué tecnologías hay (se llama al arrancar el servicio). */
    fun probe() {
        if (Build.VERSION.SDK_INT < 36) return
        runCatching { api36().probe() }.onFailure { Log.w(TAG, "probe", it) }
    }

    /** Arranca (si no lo está ya) la sesión con [member]. */
    fun ensure(member: Int, myId: Int) {
        if (!supported || Build.VERSION.SDK_INT < 36) return
        runCatching { api36().ensure(member, initiator = myId < member) }.onFailure { Log.w(TAG, "start", it); status = "No se pudo iniciar" }
    }

    fun stop() {
        if (Build.VERSION.SDK_INT < 36) return
        runCatching { (impl as? Api36)?.stopAll() }
    }

    /** Llega un trozo de negociación de [from]. */
    fun onOob(from: Int, myId: Int, data: ByteArray) {
        val f = Near.readOob(data)
        if (f.target != myId) return
        val msg = synchronized(assemblers) { assemblers.getOrPut(from) { Near.OobAssembler() }.add(f) } ?: return
        if (Build.VERSION.SDK_INT >= 36) (impl as? Api36)?.deliver(from, msg, myId)
    }

    @RequiresApi(36)
    private fun api36(): Api36 = (impl as? Api36) ?: Api36().also { impl = it }

    @RequiresApi(36)
    private inner class Api36 {
        private val manager = context.getSystemService(RangingManager::class.java)
        private val sessions = HashMap<Int, Pair<RangingSession, CancellationSignal?>>()
        private val transports = HashMap<Int, Transport>()

        fun probe() {
            val m = manager ?: return
            m.registerCapabilitiesCallback(exec, object : RangingManager.RangingCapabilitiesCallback {
                override fun onRangingCapabilities(c: RangingCapabilities) {
                    val av = c.technologyAvailability
                    capable = listOf(RangingManager.BLE_CS, RangingManager.UWB, RangingManager.WIFI_NAN_RTT)
                        .any { av[it] == RangingCapabilities.ENABLED }
                }
            })
        }

        @Synchronized fun ensure(member: Int, initiator: Boolean) {
            if (sessions.containsKey(member)) return
            val m = manager ?: return
            val transport = transports.getOrPut(member) { Transport(member) }
            val device = RangingDevice.Builder().setUuid(UUID.nameUUIDFromBytes("faro-$member".toByteArray())).build()
            val handle = DeviceHandle.Builder(device, transport).build()
            val config = if (initiator) {
                OobInitiatorRangingConfig.Builder()
                    .addDeviceHandle(handle)
                    .setRangingMode(OobInitiatorRangingConfig.RANGING_MODE_HIGH_ACCURACY_PREFERRED)
                    .setSecurityLevel(OobInitiatorRangingConfig.SECURITY_LEVEL_BASIC)
                    .setFastestRangingInterval(Duration.ofMillis(240))
                    .setSlowestRangingInterval(Duration.ofSeconds(1))
                    .build()
            } else OobResponderRangingConfig.Builder(handle).build()
            val pref = RangingPreference.Builder(
                if (initiator) RangingPreference.DEVICE_ROLE_INITIATOR else RangingPreference.DEVICE_ROLE_RESPONDER, config,
            ).setSessionConfig(SessionConfig.Builder().setAngleOfArrivalNeeded(true).build()).build()
            val session = m.createRangingSession(exec, Callback(member)) ?: return
            sessions[member] = session to session.start(pref)
            status = "Negociando…"
        }

        @Synchronized fun stopAll() {
            sessions.values.forEach { (s, c) -> runCatching { c?.cancel(); s.stop(); s.close() } }
            sessions.clear(); transports.clear()
        }

        fun deliver(from: Int, msg: ByteArray, myId: Int) {
            // Si el amigo inicia y yo aún no tenía sesión, respondo
            if (!sessions.containsKey(from)) ensure(from, initiator = myId < from)
            transports[from]?.deliver(msg)
        }

        private inner class Callback(val member: Int) : RangingSession.Callback {
            override fun onOpened() { status = "Midiendo" }
            override fun onOpenFailed(reason: Int) { status = "El otro móvil no es compatible ($reason)"; drop() }
            override fun onStarted(peer: RangingDevice, technology: Int) { status = "Midiendo con ${techName(technology)}" }
            override fun onResults(peer: RangingDevice, data: RangingData) {
                val tech = when (data.rangingTechnology) {
                    RangingManager.BLE_CS -> Near.Tech.CS
                    RangingManager.UWB -> Near.Tech.UWB
                    RangingManager.WIFI_NAN_RTT -> Near.Tech.RTT
                    else -> return   // RSSI: ya lo tenemos por los anuncios
                }
                val d = data.distance ?: return
                val k = when (d.confidence) { RangingMeasurement.CONFIDENCE_HIGH -> 1.0; RangingMeasurement.CONFIDENCE_MEDIUM -> 1.6; else -> 3.0 }
                onRange(member, tech, d.measurement, tech.sigma * k)
            }
            override fun onStopped(peer: RangingDevice, technology: Int) = Unit
            override fun onClosed(reason: Int) { drop() }
            private fun drop() { synchronized(this@Api36) { sessions.remove(member); transports.remove(member) } }
        }

        private fun techName(t: Int) = when (t) {
            RangingManager.BLE_CS -> "Bluetooth Channel Sounding"; RangingManager.UWB -> "UWB"; RangingManager.WIFI_NAN_RTT -> "Wi‑Fi RTT"; else -> "RSSI"
        }

        /** El "cable" de la negociación: nuestros paquetes cifrados. */
        private inner class Transport(val peer: Int) : TransportHandle {
            private var cb: TransportHandle.ReceiveCallback? = null
            private var cbExec: Executor? = null
            private var msgId = 0

            override fun sendData(data: ByteArray) {
                msgId = (msgId + 1) and 0xF
                runCatching { Near.oobFragments(peer, msgId, data) }
                    .onSuccess { it.forEach(send) }
                    .onFailure { cbExec?.execute { cb?.onSendFailed() } }
            }

            override fun registerReceiveCallback(executor: Executor, callback: TransportHandle.ReceiveCallback) { cbExec = executor; cb = callback }
            override fun close() { cbExec?.execute { cb?.onClose() } }
            fun deliver(msg: ByteArray) { cbExec?.execute { cb?.onReceiveData(msg) } }
        }
    }

    companion object { private const val TAG = "FaroRanging" }
}
