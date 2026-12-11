package com.faro.app.core

import kotlin.math.atan
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Baliza de luz codificada. El amigo levanta el móvil y su pantalla (o su linterna) parpadea
 * con una secuencia pseudoaleatoria (secuencia m de 15 chips). Mi cámara mira la multitud:
 * para cada zona de la imagen correlo su brillo en el tiempo con esa secuencia. Los focos
 * del escenario, las pantallas LED o un estrobo parpadean con otro patrón (periódico o al
 * ritmo de la música) y su correlación es baja; la baliza destaca aunque sea un punto.
 *
 * El resultado es la DIRECCIÓN exacta en la imagen (±1°), algo que ninguna radio da en un
 * móvil sin UWB. La única condición: que haya línea de vista (por eso se levanta el móvil).
 *
 * Seguridad: los chips duran 350 ms → como mucho ~1,4 destellos por segundo, por debajo del
 * umbral de 3 por segundo de las pautas de fotosensibilidad (WCAG 2.3.1).
 */
object LightCode {
    const val CHIP_MS = 350L
    /** Secuencia m de longitud 15 (polinomio x⁴ + x + 1). */
    val CODE: IntArray = run {
        var s = 0b1000
        IntArray(15) {
            val out = s and 1
            val fb = (s xor (s shr 1)) and 1
            s = (s shr 1) or (fb shl 3)
            out
        }
    }
    val PERIOD_MS = CHIP_MS * CODE.size

    /** ¿Encendida en el instante [tMs]? */
    fun isOn(tMs: Long): Boolean = CODE[((Math.floorMod(tMs, PERIOD_MS)) / CHIP_MS).toInt()] == 1

    /** Ángulo horizontal (°) del punto [xNorm] (0 = borde izquierdo, 1 = derecho) para un campo de visión [hfovDeg]. */
    fun offsetDeg(xNorm: Double, hfovDeg: Double): Double =
        Math.toDegrees(atan((xNorm - 0.5) * 2 * tan(Math.toRadians(hfovDeg / 2))))
}

/**
 * Detector. Recibe imágenes ya reducidas a una rejilla de [cols]×[rows] bloques (el valor de
 * cada bloque es el brillo MÁXIMO de sus píxeles: una luz puntual no se diluye).
 */
class LightDetector(val cols: Int, val rows: Int, private val windowMs: Long = 2 * LightCode.PERIOD_MS + 1_000) {
    data class Detection(val x: Double, val y: Double, val score: Double, val second: Double)

    private val times = ArrayDeque<Long>()
    private val frames = ArrayDeque<FloatArray>()
    private val pans = ArrayDeque<Pair<Double, Double>>()

    fun reset() { times.clear(); frames.clear(); pans.clear() }

    /** Última mejor correlación (para mostrar "señal débil" en pantalla) y la de la zona rival. */
    @Volatile var lastScore = 0.0; private set
    @Volatile var lastSecond = 0.0; private set
    @Volatile var lastCell = -1; private set

    /**
     * Añade una imagen. [panX]/[panY]: cuántos bloques ha girado la cámara desde el inicio
     * (sale del giroscopio). Así cada zona sigue al mismo punto del mundo aunque la mano tiemble.
     */
    fun addFrame(tMs: Long, blocks: FloatArray, panX: Double = 0.0, panY: Double = 0.0) {
        require(blocks.size == cols * rows)
        // Quito la autoexposición: cada imagen normalizada por su brillo medio
        val mean = blocks.average().toFloat().coerceAtLeast(1e-3f)
        times.addLast(tMs); frames.addLast(FloatArray(blocks.size) { blocks[it] / mean }); pans.addLast(panX to panY)
        while (times.isNotEmpty() && tMs - times.first() > windowMs) { times.removeFirst(); frames.removeFirst(); pans.removeFirst() }
    }

    val ready get() = times.size >= 20 && times.last() - times.first() >= LightCode.PERIOD_MS

    /**
     * Busca la baliza. Devuelve la mejor zona si su correlación normalizada supera [threshold]
     * y destaca claramente sobre la mejor zona alejada.
     */
    fun detect(threshold: Double = 0.33): Detection? {
        if (!ready) return null
        val n = times.size
        val t = times.toLongArray()
        val f = frames.toList()
        val pan = pans.toList()
        val cells = cols * rows
        // Imágenes estabilizadas: la zona (X, Y) del mundo está en (X − pan, Y − pan) de cada imagen
        val pooled = Array(n) { k ->
            val src = f[k]
            // El giro no es un número entero de bloques: el punto cae entre 2×2 bloques, tomo el máximo
            val px = pan[k].first; val py = pan[k].second
            FloatArray(cells) { c ->
                val fx = kotlin.math.floor(c % cols - px).toInt(); val fy = kotlin.math.floor(c / cols - py).toInt()
                var m = 0f
                for (dy in 0..1) for (dx in 0..1) {
                    val x = (fx + dx).coerceIn(0, cols - 1); val y = (fy + dy).coerceIn(0, rows - 1)
                    m = max(m, src[y * cols + x])
                }
                m
            }
        }
        // Serie de cada zona sin su media
        val series = Array(cells) { c -> DoubleArray(n) { k -> pooled[k][c].toDouble() } }
        val norms = DoubleArray(cells)
        for (c in 0 until cells) {
            val s = series[c]; val mean = s.average()
            var e = 0.0
            for (k in 0 until n) { s[k] -= mean; e += s[k] * s[k] }
            norms[c] = sqrt(e)
        }
        // Plantillas para cada desfase (pasos de 1/4 de chip)
        val steps = LightCode.CODE.size * 4
        var bestScore = 0.0; var bestCell = -1
        val cellScore = DoubleArray(cells)
        for (p in 0 until steps) {
            val off = p * LightCode.CHIP_MS / 4
            val tpl = DoubleArray(n) { k -> if (LightCode.isOn(t[k] + off)) 1.0 else 0.0 }
            val mean = tpl.average()
            var e = 0.0
            for (k in 0 until n) { tpl[k] -= mean; e += tpl[k] * tpl[k] }
            val tn = sqrt(e)
            if (tn < 1e-9) continue
            for (c in 0 until cells) {
                if (norms[c] < 1e-6) continue
                val s = series[c]
                var dot = 0.0
                for (k in 0 until n) dot += s[k] * tpl[k]
                val rho = dot / (norms[c] * tn)
                if (rho > cellScore[c]) cellScore[c] = rho
                if (rho > bestScore) { bestScore = rho; bestCell = c }
            }
        }
        lastScore = bestScore; lastCell = bestCell
        if (bestCell < 0 || bestScore < threshold) return null
        val bx = bestCell % cols; val by = bestCell / cols
        // Segunda mejor zona lejos de la primera (para descartar algo que parpadea "parecido" en todas partes)
        var second = 0.0
        for (c in 0 until cells) {
            val x = c % cols; val y = c / cols
            if (kotlin.math.abs(x - bx) > 3 || kotlin.math.abs(y - by) > 3) second = max(second, cellScore[c])
        }
        lastSecond = second
        if (bestScore < second * 1.3) return null
        // Centro ponderado con las zonas vecinas que también correlan
        var sx = 0.0; var sy = 0.0; var sw = 0.0
        for (dy in -2..2) for (dx in -2..2) {
            val x = bx + dx; val y = by + dy
            if (x !in 0 until cols || y !in 0 until rows) continue
            val w = (cellScore[y * cols + x] - bestScore * 0.7).coerceAtLeast(0.0)
            sx += w * x; sy += w * y; sw += w
        }
        val cx = if (sw > 0) sx / sw else bx.toDouble(); val cy = if (sw > 0) sy / sw else by.toDouble()
        return Detection((cx + 0.5) / cols, (cy + 0.5) / rows, bestScore, second)
    }
}
