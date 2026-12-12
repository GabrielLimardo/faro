package com.faro.app.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import com.faro.app.core.Protocol
import com.faro.app.core.RawPacket

/**
 * Bluetooth Low Energy sin conexión: cada móvil "anuncia" su paquete cifrado de 25 bytes
 * como service data y escucha los de los demás. No hay emparejamiento ni conexión GATT,
 * que es lo que más batería gasta. El filtro por UUID permite que el chip Bluetooth
 * descarte por hardware todo lo que no sea Faro sin despertar al procesador.
 */
@SuppressLint("MissingPermission") // los permisos se comprueban en Permissions.hasBluetooth antes de usar esta clase
class BleEngine(
    context: Context,
    private val onPacket: (RawPacket, Int) -> Unit,
    private val onState: (advertising: Boolean, scanning: Boolean) -> Unit,
    /** Fallos del chip: tipo ("adv" o "scan") y código de error de Android (-1 = excepción). */
    private val onError: (kind: String, code: Int) -> Unit = { _, _ -> },
) {
    /** Contadores de fallos desde que arrancó el servicio. */
    @Volatile var advErrors = 0
        private set
    @Volatile var scanErrors = 0
        private set
    @Volatile var lastErrorCode = 0
        private set

    private fun fail(kind: String, code: Int) {
        if (kind == "adv") advErrors++ else scanErrors++
        lastErrorCode = code
        onError(kind, code)
    }

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter get() = manager?.adapter
    private val uuid = ParcelUuid.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(Protocol.SERVICE_UUID_16))

    private var advertising = false
    private var scanning = false
    private var scanLowLatency: Boolean? = null

    val isEnabled: Boolean get() = adapter?.isEnabled == true

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            advertising = true; onState(advertising, scanning)
        }
        override fun onStartFailure(errorCode: Int) {
            Log.w(TAG, "Fallo al anunciar: $errorCode")
            fail("adv", errorCode)
            advertising = false; onState(advertising, scanning)
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::handle)
        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "Fallo al escanear: $errorCode")
            fail("scan", errorCode)
            scanning = false; onState(advertising, scanning)
        }
    }

    private fun handle(r: ScanResult) {
        val data = r.scanRecord?.getServiceData(uuid) ?: return
        val p = RawPacket.decode(data) ?: return
        onPacket(p, r.rssi)
    }

    /** Sustituye el anuncio actual por [packet]. */
    fun advertise(packet: RawPacket, lowLatency: Boolean) {
        val adv = adapter?.bluetoothLeAdvertiser ?: return
        if (!isEnabled) return
        if (advertising) runCatching { adv.stopAdvertising(advertiseCallback) }
        advertising = false
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(if (lowLatency) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY else AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(if (lowLatency) AdvertiseSettings.ADVERTISE_TX_POWER_HIGH else AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(false) // sin "flags": deja 27 bytes libres para nuestros 25
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceData(uuid, packet.encode())
            .build()
        runCatching { adv.startAdvertising(settings, data, advertiseCallback) }
            .onFailure { Log.w(TAG, "startAdvertising", it); fail("adv", -1) }
    }

    fun stopAdvertising() {
        if (advertising) runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        advertising = false
        onState(advertising, scanning)
    }

    fun startScan(lowLatency: Boolean) {
        val scanner = adapter?.bluetoothLeScanner ?: return
        if (!isEnabled) return
        if (scanning && scanLowLatency == lowLatency) return
        if (scanning) runCatching { scanner.stopScan(scanCallback) }
        val filter = ScanFilter.Builder().setServiceData(uuid, null).build()
        val settings = ScanSettings.Builder()
            .setScanMode(if (lowLatency) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_LOW_POWER)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setReportDelay(0)
            .build()
        runCatching { scanner.startScan(listOf(filter), settings, scanCallback) }
            .onSuccess { scanning = true; scanLowLatency = lowLatency; onState(advertising, scanning) }
            .onFailure { Log.w(TAG, "startScan", it); fail("scan", -1) }
    }

    fun stopScan() {
        if (scanning) runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        scanning = false
        scanLowLatency = null
        onState(advertising, scanning)
    }

    fun shutdown() { stopScan(); stopAdvertising() }

    companion object { private const val TAG = "FaroBle" }
}
