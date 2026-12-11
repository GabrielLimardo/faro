package com.faro.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import android.util.Log
import com.faro.app.core.Protocol
import com.faro.app.core.RawPacket

/**
 * Wi‑Fi Aware (NAN): los móviles se descubren por Wi‑Fi sin router ni internet, con más
 * alcance que Bluetooth (~50–100 m entre gente). Nuestros paquetes viajan dentro del
 * propio anuncio de descubrimiento y en mensajes de hasta 255 bytes (varios paquetes a la vez).
 * Solo está activo en modo Buscar o con mensajes pendientes, porque gasta más que BLE.
 */
@SuppressLint("MissingPermission")
class AwareEngine(private val context: Context, private val onPacket: (RawPacket, PeerHandle) -> Unit) {
    private val manager = context.getSystemService(WifiAwareManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var session: WifiAwareSession? = null
    private var publish: PublishDiscoverySession? = null
    private var subscribe: SubscribeDiscoverySession? = null
    private val peers = LinkedHashMap<PeerHandle, Long>()
    private var attaching = false
    private var lastSsi: ByteArray? = null
    private var msgId = 0

    @Volatile var running = false
        private set
    val peerCount get() = peers.size

    fun supported(): Boolean {
        if (manager == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)) return false
        return if (Build.VERSION.SDK_INT >= 33) Permissions.granted(context, Manifest.permission.NEARBY_WIFI_DEVICES)
        else Permissions.hasLocation(context)
    }

    fun start(initial: RawPacket?) {
        if (running || attaching || !supported() || manager?.isAvailable != true) return
        attaching = true
        manager.attach(object : AttachCallback() {
            override fun onAttached(s: WifiAwareSession) {
                attaching = false
                session = s
                running = true
                startPublish(initial)
                startSubscribe()
            }
            override fun onAttachFailed() { attaching = false; Log.w(TAG, "attach falló") }
        }, handler)
    }

    private fun startPublish(p: RawPacket?) {
        val ssi = p?.encode() ?: ByteArray(0)
        lastSsi = ssi
        session?.publish(publishConfig(ssi), object : DiscoverySessionCallback() {
            override fun onPublishStarted(s: PublishDiscoverySession) { publish = s }
            override fun onMessageReceived(peer: PeerHandle, message: ByteArray) { peers[peer] = now(); split(message, peer) }
        }, handler)
    }

    private fun startSubscribe() {
        val cfg = SubscribeConfig.Builder().setServiceName(SERVICE).setSubscribeType(SubscribeConfig.SUBSCRIBE_TYPE_PASSIVE).build()
        session?.subscribe(cfg, object : DiscoverySessionCallback() {
            override fun onSubscribeStarted(s: SubscribeDiscoverySession) { subscribe = s }
            override fun onServiceDiscovered(peer: PeerHandle, ssi: ByteArray?, filter: MutableList<ByteArray>?) {
                peers[peer] = now()
                ssi?.let { split(it, peer) }
            }
            override fun onMessageReceived(peer: PeerHandle, message: ByteArray) { peers[peer] = now(); split(message, peer) }
        }, handler)
    }

    private fun publishConfig(ssi: ByteArray) = PublishConfig.Builder()
        .setServiceName(SERVICE)
        .setPublishType(PublishConfig.PUBLISH_TYPE_UNSOLICITED)
        .setServiceSpecificInfo(ssi)
        // Permite que los demás midan la distancia a este móvil con Wi‑Fi RTT (802.11mc)
        .let { if (Build.VERSION.SDK_INT >= 28) it.setRangingEnabled(true) else it }
        .build()

    /** Actualiza el anuncio y envía un lote de paquetes a los móviles ya descubiertos. */
    fun push(own: RawPacket?, extra: List<RawPacket>) {
        if (!running) return
        own?.encode()?.let { ssi ->
            if (!ssi.contentEquals(lastSsi)) { lastSsi = ssi; runCatching { publish?.updatePublish(publishConfig(ssi)) } }
        }
        val batch = (listOfNotNull(own) + extra).take(MAX_PER_MESSAGE)
        if (batch.isEmpty()) return
        val bytes = batch.fold(ByteArray(0)) { acc, p -> acc + p.encode() }
        val cutoff = now() - 120_000
        peers.entries.removeAll { it.value < cutoff }
        peers.keys.take(12).forEach { peer ->
            runCatching { (subscribe ?: publish)?.sendMessage(peer, msgId++ and 0xFFFF, bytes) }
        }
    }

    private fun split(b: ByteArray, peer: PeerHandle) {
        var i = 0
        while (i + Protocol.SIZE <= b.size) {
            RawPacket.decode(b.copyOfRange(i, i + Protocol.SIZE))?.let { onPacket(it, peer) }
            i += Protocol.SIZE
        }
    }

    // ------------------------------------------------------------- Wi‑Fi RTT entre móviles

    private val memberPeer = HashMap<Int, PeerHandle>()
    private var rttBusy = false

    /** Asocia un móvil Wi‑Fi Aware con un miembro (lo sabemos al descifrar sus paquetes). */
    fun bind(peer: PeerHandle, member: Int) { memberPeer[member] = peer }

    fun rttSupported(): Boolean = Build.VERSION.SDK_INT >= 28 &&
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT) &&
        context.getSystemService(WifiRttManager::class.java)?.isAvailable == true

    /**
     * Mide la distancia por tiempo de vuelo Wi‑Fi (≈1–2 m de error). Necesita que el otro
     * móvil también lo soporte; si no, el resultado llega como fallo y no se usa.
     */
    fun rangeTo(member: Int, onResult: (Double, Double) -> Unit) {
        val peer = memberPeer[member] ?: return
        if (Build.VERSION.SDK_INT < 28 || rttBusy || !running || !rttSupported()) return
        val rtt = context.getSystemService(WifiRttManager::class.java) ?: return
        rttBusy = true
        runCatching {
            rtt.startRanging(RangingRequest.Builder().addWifiAwarePeer(peer).build(), context.mainExecutor, object : RangingResultCallback() {
                override fun onRangingFailure(code: Int) { rttBusy = false }
                override fun onRangingResults(results: MutableList<RangingResult>) {
                    rttBusy = false
                    results.firstOrNull { it.status == RangingResult.STATUS_SUCCESS }?.let { r ->
                        onResult(r.distanceMm / 1000.0, maxOf(r.distanceStdDevMm / 1000.0, 0.8))
                    }
                }
            })
        }.onFailure { rttBusy = false }
    }

    fun stop() {
        runCatching { publish?.close(); subscribe?.close(); session?.close() }
        publish = null; subscribe = null; session = null
        peers.clear()
        running = false
        attaching = false
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        private const val TAG = "FaroAware"
        private const val SERVICE = "faro-loc"
        private const val MAX_PER_MESSAGE = 255 / Protocol.SIZE
    }
}
