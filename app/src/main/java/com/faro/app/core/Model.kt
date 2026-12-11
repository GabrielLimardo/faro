package com.faro.app.core

enum class Channel(val label: String) {
    BLE("Bluetooth directo"),
    MESH("Malla"),
    AWARE("Wi‑Fi Aware"),
    LORA("LoRa"),
    RELAY("Internet"),
    SMS("SMS"),
}

data class Friend(
    val memberId: Int,
    val name: String = "Amigo ${memberId}",
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Int = 0,
    val fixEpochSeconds: Long = 0,
    val heardAtMs: Long = 0,
    val battery: Int = -1,
    val channel: Channel? = null,
    val searchingMe: Boolean = false,
    val lastBeforeDying: Boolean = false,
    val bleWarmth: Float = 0f,
    val bleDistanceM: Double? = null,
    val bleSeenAtMs: Long = 0,
    val uwbCapable: Boolean = false,
    val uwbDistanceM: Double? = null,
    val uwbAzimuthDeg: Double? = null,
    val uwbSeenAtMs: Long = 0,
) {
    val hasFix get() = lat != null && lon != null
}

data class Spot(
    val id: String,
    val label: String,
    val emoji: String,
    val lat: Double,
    val lon: Double,
    val createdEpochSeconds: Long,
    /** Para el punto de encuentro: hora límite (0 = sin temporizador). */
    val deadlineEpochSeconds: Long = 0,
)

/** Estado de los amigos: aplica paquetes descifrados respetando el orden temporal. */
class FriendBook {
    private val friends = LinkedHashMap<Int, Friend>()

    @Synchronized
    fun snapshot(): List<Friend> = friends.values.toList()

    @Synchronized
    fun get(id: Int) = friends[id]

    @Synchronized
    fun clear() = friends.clear()

    /** Devuelve el amigo actualizado, o null si el paquete era más viejo que lo que ya sabíamos. */
    @Synchronized
    fun apply(p: OpenedPacket, channel: Channel, nowMs: Long, rssi: Int? = null, rssiTracker: RssiTracker? = null): Friend? {
        val old = friends[p.memberId] ?: Friend(p.memberId)
        var f = old
        if (p.kind == PacketKind.NAME) {
            val n = p.name?.takeIf { it.isNotBlank() } ?: return null
            f = f.copy(name = n)
        } else if (p.kind == PacketKind.UWB) {
            f = f.copy(uwbCapable = UwbInfo.decode(p.payload).capable)
        } else if (!p.kind.carriesPosition) {
            // TEXT / ACK: no cambian la posición, solo cuentan como "oído".
        } else {
            val pos = p.position ?: return null
            val isNewer = pos.epochSeconds >= old.fixEpochSeconds
            if (isNewer && !(pos.latE7 == 0 && pos.lonE7 == 0)) {
                f = f.copy(
                    lat = pos.lat, lon = pos.lon, accuracyM = pos.accuracyMeters,
                    fixEpochSeconds = pos.epochSeconds, battery = pos.batteryPercent,
                    channel = channel,
                )
            }
            if (isNewer) {
                f = when (p.kind) {
                    PacketKind.SEARCHING -> f.copy(searchingMe = true, lastBeforeDying = false)
                    PacketKind.FOUND -> f.copy(searchingMe = false)
                    PacketKind.LAST -> f.copy(lastBeforeDying = true)
                    else -> f.copy(lastBeforeDying = false)
                }
            }
        }
        f = f.copy(heardAtMs = nowMs)
        // El RSSI solo sirve si nos llega directo (TTL intacto), no reenviado por la malla.
        if (rssi != null && rssiTracker != null && channel == Channel.BLE) {
            rssiTracker.add(rssi, nowMs)
            f = f.copy(bleWarmth = rssiTracker.warmth(), bleDistanceM = rssiTracker.distanceMeters(), bleSeenAtMs = nowMs)
        }
        friends[p.memberId] = f
        return f
    }

    @Synchronized
    fun rename(id: Int, name: String) {
        friends[id] = (friends[id] ?: Friend(id)).copy(name = name)
    }

    @Synchronized
    fun setUwb(id: Int, distance: Double?, azimuth: Double?, nowMs: Long) {
        friends[id]?.let { friends[id] = it.copy(uwbDistanceM = distance, uwbAzimuthDeg = azimuth, uwbSeenAtMs = nowMs) }
    }

    @Synchronized
    fun clearSearching(id: Int) {
        friends[id]?.let { friends[id] = it.copy(searchingMe = false) }
    }
}
