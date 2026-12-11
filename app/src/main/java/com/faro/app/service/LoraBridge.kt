package com.faro.app.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import com.faro.app.core.Crypto
import com.faro.app.core.Meshtastic
import com.faro.app.core.RawPacket
import java.util.UUID

/**
 * Puente con un nodo LoRa Meshtastic (868 MHz en Europa) por Bluetooth.
 * El nodo hace de "antena de largo alcance" del móvil: 1–5 km en campo abierto.
 * Las operaciones GATT se encolan porque Android solo admite una a la vez.
 */
@SuppressLint("MissingPermission")
class LoraBridge(private val context: Context, private val onPacket: (RawPacket) -> Unit, private val onState: (Boolean) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var gatt: BluetoothGatt? = null
    private var address: String? = null
    private val ops = ArrayDeque<() -> Boolean>()
    private var busy = false
    @Volatile var connected = false
        private set

    private val service = UUID.fromString(Meshtastic.SERVICE)
    private val toRadio = UUID.fromString(Meshtastic.TO_RADIO)
    private val fromRadio = UUID.fromString(Meshtastic.FROM_RADIO)
    private val fromNum = UUID.fromString(Meshtastic.FROM_NUM)
    private val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    fun connect(addr: String) {
        if (addr == address && gatt != null) return
        disconnect()
        if (!Permissions.hasBluetooth(context)) return
        val device: BluetoothDevice = runCatching { adapter?.getRemoteDevice(addr) }.getOrNull() ?: return
        address = addr
        // autoConnect = true: el sistema reconecta solo cuando el nodo vuelve a estar a tiro, sin gastar.
        gatt = device.connectGatt(context, true, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        runCatching { gatt?.disconnect(); gatt?.close() }
        gatt = null; address = null; connected = false; ops.clear(); busy = false
        onState(false)
    }

    fun send(p: RawPacket): Boolean {
        if (!connected) return false
        val bytes = Meshtastic.toRadioPacket(p.encode(), Crypto.randomBytes(4).fold(0) { a, b -> (a shl 8) or (b.toInt() and 0xFF) })
        enqueue { write(toRadio, bytes) }
        return true
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                handler.post { g.requestMtu(512) }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false; ops.clear(); busy = false
                handler.post { onState(false) }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { handler.post { g.discoverServices() } }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g.getService(service) == null) { Log.w(TAG, "No es un nodo Meshtastic"); return }
            handler.post {
                enqueue { subscribe(g) }
                enqueue { write(toRadio, Meshtastic.wantConfig(Crypto.randomBytes(4).fold(0) { a, b -> (a shl 8) or (b.toInt() and 0xFF) })) }
                enqueue { read(fromRadio) }
                connected = true
                onState(true)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == fromNum) handler.post { enqueue { read(fromRadio) } }
        }

        @Deprecated("API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") onCharacteristicChanged(g, c, c.value ?: ByteArray(0))
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            handler.post {
                if (c.uuid == fromRadio && value.isNotEmpty()) {
                    Meshtastic.parseFromRadio(value)?.let { r -> RawPacket.decode(r.payload)?.let(onPacket) }
                    enqueue { read(fromRadio) } // vaciar la cola del nodo
                }
                done()
            }
        }

        @Deprecated("API < 33")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION") onCharacteristicRead(g, c, c.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { handler.post { done() } }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { handler.post { done() } }
    }

    private fun enqueue(op: () -> Boolean) { ops.addLast(op); pump() }
    private fun done() { busy = false; pump() }
    private fun pump() {
        while (!busy && ops.isNotEmpty()) {
            val op = ops.removeFirst()
            busy = runCatching { op() }.getOrDefault(false)
        }
    }

    private fun char(u: UUID) = gatt?.getService(service)?.getCharacteristic(u)

    private fun read(u: UUID): Boolean = char(u)?.let { gatt?.readCharacteristic(it) } ?: false

    private fun write(u: UUID, value: ByteArray): Boolean {
        val c = char(u) ?: return false
        val g = gatt ?: return false
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run { c.value = value; c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; g.writeCharacteristic(c) }
        }
    }

    private fun subscribe(g: BluetoothGatt): Boolean {
        val c = char(fromNum) ?: return false
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(cccd) ?: return false
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
        }
    }

    companion object {
        private const val TAG = "FaroLora"

        /** Busca nodos Meshtastic cercanos durante [ms] (para elegir uno en Ajustes). */
        fun scan(context: Context, ms: Long = 10_000, onFound: (name: String, address: String) -> Unit, onEnd: () -> Unit) {
            val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
            if (scanner == null || !Permissions.hasBluetooth(context)) { onEnd(); return }
            val seen = HashSet<String>()
            val cb = object : ScanCallback() {
                override fun onScanResult(type: Int, r: ScanResult) {
                    val addr = r.device.address
                    if (seen.add(addr)) onFound(r.scanRecord?.deviceName ?: r.device.name ?: "Meshtastic", addr)
                }
            }
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(Meshtastic.SERVICE)).build()
            runCatching { scanner.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb) }
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { scanner.stopScan(cb) }; onEnd() }, ms)
        }
    }
}
