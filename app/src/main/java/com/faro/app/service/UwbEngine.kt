package com.faro.app.service

import android.Manifest
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.uwb.RangingParameters
import androidx.core.uwb.RangingResult
import androidx.core.uwb.UwbAddress
import androidx.core.uwb.UwbClientSessionScope
import androidx.core.uwb.UwbComplexChannel
import androidx.core.uwb.UwbControllerSessionScope
import androidx.core.uwb.UwbDevice
import androidx.core.uwb.UwbManager
import com.faro.app.core.Crypto
import com.faro.app.core.UwbInfo
import com.faro.app.data.FaroRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Banda ultraancha (UWB): en los últimos ~10 m da distancia con error de centímetros y,
 * en móviles con varias antenas (Pixel Pro, Galaxy Ultra…), el ángulo hacia el otro móvil
 * sin depender de la brújula. Solo se enciende cuando la pantalla Buscar lo pide y el
 * amigo ya está cerca por Bluetooth: es lo que más batería gasta, durante muy poco tiempo.
 *
 * El intercambio de parámetros va cifrado en nuestros paquetes BLE (tipo UWB) y la clave
 * de sesión UWB se deriva de la clave del grupo.
 */
class UwbEngine(private val context: Context, private val repo: FaroRepository, private val scope: CoroutineScope) {
    private var job: Job? = null
    private var peer: Int? = null

    /** Paquete UWB que el servicio debe intercalar en los anuncios BLE mientras está activo. */
    @Volatile var advertInfo: UwbInfo? = null
        private set

    val active get() = job?.isActive == true

    fun supported(): Boolean =
        Build.VERSION.SDK_INT >= 31 &&
            context.packageManager.hasSystemFeature(Permissions.FEATURE_UWB) &&
            Permissions.granted(context, Manifest.permission.UWB_RANGING)

    fun start(peerId: Int) {
        if (!supported()) return
        if (active && peer == peerId) return
        stop()
        peer = peerId
        job = scope.launch {
            while (true) {
                runCatching { session(peerId) }.onFailure { Log.w(TAG, "sesión UWB", it) }
                repo.setUwbResult(peerId, null, null)
                delay(3_000) // reintento si se corta (p. ej. el otro bloquea el móvil)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        advertInfo = null
        peer?.let { repo.setUwbResult(it, null, null) }
        peer = null
    }

    private suspend fun session(peerId: Int) {
        val manager = UwbManager.createInstance(context)
        if (!manager.isAvailable()) { advertInfo = UwbInfo(false, false, 0, 0, 0, peerId, 0); return }
        val me = repo.memberId
        val keys = repo.keys ?: return
        val controller = UwbInfo.iAmController(me, peerId)
        val clientScope: UwbClientSessionScope =
            if (controller) manager.controllerSessionScope() else manager.controleeSessionScope()
        val local = clientScope.localAddress.address
        if (local.size != 2) { Log.w(TAG, "Dirección UWB de ${local.size} bytes no soportada"); return }
        val localShort = ((local[0].toInt() and 0xFF) shl 8) or (local[1].toInt() and 0xFF)

        val params: RangingParameters
        if (clientScope is UwbControllerSessionScope) {
            val ch = clientScope.uwbComplexChannel
            val sessionId = Crypto.randomBytes(4).fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) } and 0x7FFFFFFF
            advertInfo = UwbInfo(true, true, localShort, ch.channel, ch.preambleIndex, peerId, sessionId)
            val other = waitForPeer(peerId, me) { !it.controller } ?: return
            params = RangingParameters(
                RangingParameters.CONFIG_UNICAST_DS_TWR, sessionId, 0, UwbInfo.sessionKey(keys, sessionId), null,
                ch, listOf(UwbDevice(UwbAddress(shortBytes(other.address)))), RangingParameters.RANGING_UPDATE_RATE_FREQUENT,
            )
        } else {
            advertInfo = UwbInfo(true, false, localShort, 0, 0, peerId, 0)
            val other = waitForPeer(peerId, me) { it.controller } ?: return
            params = RangingParameters(
                RangingParameters.CONFIG_UNICAST_DS_TWR, other.sessionId, 0, UwbInfo.sessionKey(keys, other.sessionId), null,
                UwbComplexChannel(other.channel, other.preamble), listOf(UwbDevice(UwbAddress(shortBytes(other.address)))),
                RangingParameters.RANGING_UPDATE_RATE_FREQUENT,
            )
        }
        clientScope.prepareSession(params).collect { r ->
            when (r) {
                is RangingResult.RangingResultPosition -> repo.setUwbResult(
                    peerId, r.position.distance?.value?.toDouble(), r.position.azimuth?.value?.toDouble(),
                )
                is RangingResult.RangingResultPeerDisconnected -> throw IllegalStateException("peer disconnected")
                else -> Unit
            }
        }
    }

    /** Espera a que el amigo anuncie sus parámetros dirigidos a mí (máx. 45 s). */
    private suspend fun waitForPeer(peerId: Int, me: Int, ok: (UwbInfo) -> Boolean): UwbInfo? =
        withTimeoutOrNull(45_000) {
            while (true) {
                repo.uwbPeer(peerId)?.let { if (it.capable && it.peerMember == me && ok(it)) return@withTimeoutOrNull it }
                delay(400)
            }
            @Suppress("UNREACHABLE_CODE") null
        }

    private fun shortBytes(a: Int) = byteArrayOf((a shr 8).toByte(), a.toByte())

    companion object { private const val TAG = "FaroUwb" }
}
