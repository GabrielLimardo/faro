package com.faro.app.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Medición de distancia con sonido entre dos móviles, método BeepBeep
 * (Peng et al., ACM SenSys 2007): cada móvil emite un pitido y graba los dos; cuenta las
 * muestras entre "mi pitido" y "el del otro". Con dos cuentas se elimina toda sincronización
 * y la latencia del sistema:  d = c/2 · (ΔA − ΔB)/fs + (kA + kB)/2,  con k = distancia
 * altavoz-micrófono de cada móvil. Precisión publicada: 1–2 cm a más de 10 m.
 *
 * Usamos barridos (chirps) casi ultrasónicos de 17,5–20,5 kHz: la música de los escenarios
 * tiene poca energía ahí y la correlación da ~30 dB de ganancia de procesado. Uno sube y
 * el otro baja de frecuencia para que no se confundan aunque se solapen.
 */
object Acoustic {
    const val FS = 48_000
    const val F_LOW = 17_500.0
    const val F_HIGH = 20_500.0
    const val DUR_S = 0.06
    /** Distancia altavoz-micrófono típica de un móvil (se suma a la medida). */
    const val SPEAKER_MIC_M = 0.12

    fun speedOfSound(tempC: Double = 20.0) = 331.3 + 0.606 * tempC

    /** Barrido lineal con ventana de Tukey (sin clics que ensucien la correlación). */
    fun chirp(up: Boolean, fs: Int = FS, f0: Double = F_LOW, f1: Double = F_HIGH, dur: Double = DUR_S): FloatArray {
        val n = (fs * dur).toInt()
        val k = (f1 - f0) / dur
        return FloatArray(n) { i ->
            val t = i.toDouble() / fs
            val ph = if (up) 2 * PI * (f0 * t + 0.5 * k * t * t) else 2 * PI * (f1 * t - 0.5 * k * t * t)
            val edge = 0.1 * n
            val win = when {
                i < edge -> 0.5 * (1 - cos(PI * i / edge))
                i > n - edge -> 0.5 * (1 - cos(PI * (n - i) / edge))
                else -> 1.0
            }
            (sin(ph) * win).toFloat()
        }
    }

    // ---------------------------------------------------------------- FFT y correlación

    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * PI / len * if (inverse) 1 else -1
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k + len / 2] = re[i + k] - ar; im[i + k + len / 2] = im[i + k] - ai
                    re[i + k] += ar; im[i + k] += ai
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }

    /**
     * Envolvente del filtro adaptado (correlación con la plantilla, vía FFT). La parte
     * imaginaria se obtiene con la plantilla en cuadratura para tener envolvente suave.
     */
    fun matchedEnvelope(signal: FloatArray, template: FloatArray): DoubleArray {
        var n = 1
        while (n < signal.size + template.size) n = n shl 1
        val sr = DoubleArray(n); val si = DoubleArray(n)
        for (i in signal.indices) sr[i] = signal[i].toDouble()
        fft(sr, si, false)
        val tr = DoubleArray(n); val ti = DoubleArray(n)
        for (i in template.indices) tr[i] = template[i].toDouble()
        fft(tr, ti, false)
        // Correlación = IFFT(S · conj(T)); señal analítica: anular frecuencias negativas ×2
        val cr = DoubleArray(n); val ci = DoubleArray(n)
        for (i in 0 until n) {
            val r = sr[i] * tr[i] + si[i] * ti[i]
            val im = si[i] * tr[i] - sr[i] * ti[i]
            val g = when { i == 0 || i == n / 2 -> 1.0; i < n / 2 -> 2.0; else -> 0.0 }
            cr[i] = r * g; ci[i] = im * g
        }
        fft(cr, ci, true)
        return DoubleArray(signal.size) { i -> sqrt(cr[i] * cr[i] + ci[i] * ci[i]) }
    }

    data class Detection(val sample: Double, val snrDb: Double)

    /**
     * Busca la llegada de la plantilla. Elige el PRIMER pico fuerte (camino directo), no el
     * más alto: un rebote puede llegar más fuerte pero siempre llega después.
     */
    fun detect(signal: FloatArray, template: FloatArray, from: Int = 0, to: Int = signal.size): Detection? {
        val env = matchedEnvelope(signal, template)
        val a = from.coerceIn(0, env.size); val b = to.coerceIn(a, env.size)
        if (b - a < 10) return null
        var maxV = 0.0; var maxI = a
        for (i in a until b) if (env[i] > maxV) { maxV = env[i]; maxI = i }
        val sorted = env.copyOfRange(a, b).sorted()
        val noise = sorted[sorted.size / 2] + 1e-4 * maxV + 1e-12
        val snr = 20 * kotlin.math.log10(maxV / noise)
        // En ruido puro el máximo del filtro adaptado ronda 12 dB sobre la mediana: exigimos 16
        if (snr < 16) return null
        // Primer pico ≥ 50 % del máximo en los 15 ms anteriores
        val back = (0.015 * FS).toInt()
        var first = maxI
        for (i in max(a + 1, maxI - back) until maxI) {
            if (env[i] >= 0.5 * maxV && env[i] >= env[i - 1] && env[i] >= env[i + 1]) { first = i; break }
        }
        // Interpolación parabólica: precisión por debajo de una muestra (7 mm a 48 kHz)
        val y0 = env[max(first - 1, 0)]; val y1 = env[first]; val y2 = env[minOf(first + 1, env.size - 1)]
        val den = y0 - 2 * y1 + y2
        val off = if (abs(den) > 1e-12) (0.5 * (y0 - y2) / den).coerceIn(-0.5, 0.5) else 0.0
        return Detection(first + off, snr)
    }

    /**
     * Cuenta de muestras de UN móvil: desde su propio pitido hasta el del otro
     * (iniciador) o desde el del otro hasta el suyo (respondedor). Devuelve null si no
     * encuentra los dos.
     */
    fun delta(recording: FloatArray, iAmInitiator: Boolean): Pair<Double, Double>? {
        val mine = chirp(up = iAmInitiator)
        val other = chirp(up = !iAmInitiator)
        val dm = detect(recording, mine) ?: return null
        // Mi propio pitido llega ~30 dB más fuerte que el del otro: su correlación cruzada con la
        // plantilla del otro (−22 dB) taparía la llegada real. Lo silenciamos antes de buscar.
        val n = mine.size
        val masked = recording.copyOf()
        val s0 = (dm.sample - 0.5 * n).toInt().coerceAtLeast(0)
        val s1 = (dm.sample + 2.0 * n).toInt().coerceAtMost(masked.size)
        for (i in s0 until s1) masked[i] = 0f
        val doo = detect(masked, other) ?: return null
        val d = if (iAmInitiator) doo.sample - dm.sample else dm.sample - doo.sample
        return d to minOf(dm.snrDb, doo.snrDb)
    }

    /** Distancia a partir de las dos cuentas (ΔA del iniciador, ΔB del respondedor). */
    fun distance(deltaA: Double, deltaB: Double, fs: Int = FS, tempC: Double = 20.0, kA: Double = SPEAKER_MIC_M, kB: Double = SPEAKER_MIC_M): Double =
        speedOfSound(tempC) / 2 * (deltaA - deltaB) / fs + (kA + kB) / 2
}
