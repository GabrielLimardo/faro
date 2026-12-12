package com.faro.app.core

/**
 * Detecta que otro móvil del grupo usa mi mismo número de miembro (el ID es de 1 byte al azar,
 * así que con un grupo grande la colisión es posible: el cumpleaños ya pesa con ~20 personas).
 *
 * Recuerda las claves de deduplicación de los paquetes que sello yo. Si llega uno que abre con mi
 * número y NO es mío, solo se considera colisión cuando es claramente de otro móvil vivo ahora:
 *  - es un apodo (NAME) distinto del mío, o
 *  - lleva posición con una época posterior al arranque de este proceso (así se descartan los ecos
 *    de la malla de ejecuciones anteriores de mi propio móvil).
 * Pura y sin Android para poder probarla.
 */
class CollisionDetector(
    private val startEpochSeconds: Long,
    private val capacity: Int = 4096,
    private val minRerollGapMs: Long = 60_000L,
) {
    private val own = object : LinkedHashMap<Long, Boolean>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?) = size > capacity
    }
    private var lastRerollMs = Long.MIN_VALUE / 2

    /** Anota un paquete que acabo de sellar. */
    @Synchronized
    fun recordOwn(p: RawPacket) { own[p.dedupKey] = true }

    @Synchronized
    fun isOwn(p: RawPacket): Boolean = own.containsKey(p.dedupKey)

    /**
     * ¿Este paquete, que abre con mi número, prueba que otro móvil usa el mismo? [myNickname] es mi apodo actual.
     */
    @Synchronized
    fun isCollision(p: RawPacket, opened: OpenedPacket, myNickname: String): Boolean {
        if (own.containsKey(p.dedupKey)) return false
        if (opened.kind == PacketKind.NAME) return NamePayload.decode(opened.payload) != myNickname.trim()
        val pos = opened.position ?: return false
        return pos.epochSeconds > startEpochSeconds
    }

    /** Permite como mucho un cambio de número por minuto para evitar bucles. */
    @Synchronized
    fun mayReroll(nowMs: Long): Boolean {
        if (nowMs - lastRerollMs < minRerollGapMs) return false
        lastRerollMs = nowMs
        return true
    }

    @Synchronized
    fun reset() { own.clear() }

    companion object {
        const val NOTICE = "Tu móvil tenía el mismo número que otro del grupo; se ha cambiado automáticamente."
    }
}
