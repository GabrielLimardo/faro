package com.faro.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/**
 * Lee el cartel de una foto con una IA y un prompt fijo, sin meter ningún modelo en la app:
 *  1. Gemini Nano en el propio móvil (si el sistema lo tiene: Pixel 9/10, Galaxy S25…). Gratis y sin internet.
 *  2. Gemini en la nube con tu clave gratuita de Google AI Studio (solo necesita datos un momento, en casa).
 *  3. Lector de texto de Google Play Services (se descarga la primera vez que lo usas) + nuestro analizador.
 */
object PosterReader {
    const val PROMPT = """Eres un extractor de horarios de festivales de música. Lee la imagen del cartel y devuelve SOLO este texto, sin comentarios:
Primera línea: el nombre del festival.
Para cada día: una línea con la fecha en formato dd/mm/aaaa.
Debajo, una línea por concierto con el formato exacto: HH:MM-HH:MM Artista @ Escenario
Usa horario de 24 h. Si no hay hora de fin, escribe solo HH:MM. Si no se ve el escenario, omite "@ Escenario".
Si el cartel no tiene horas, escribe una línea por artista con el formato: 00:00 Artista @ Escenario."""

    enum class Engine(val label: String) { NANO("IA en el móvil (Gemini Nano)"), CLOUD("IA en la nube (Gemini)"), OCR("Lector de texto") }

    data class Result(val text: String, val engine: Engine)

    fun loadBitmap(context: Context, uri: Uri, max: Int = 1600): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (o.outWidth / s > max || o.outHeight / s > max) s *= 2
        context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
    }.getOrNull()

    /** Prueba los tres métodos en orden y devuelve el primero que dé texto. */
    suspend fun read(context: Context, uri: Uri, apiKey: String, model: String, progress: (String) -> Unit): Result? {
        val bmp = loadBitmap(context, uri) ?: return null
        runCatching { onDevice(bmp, progress) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return Result(it, Engine.NANO) }
        if (apiKey.isNotBlank()) {
            progress("Leyendo con Gemini en la nube…")
            runCatching { cloud(bmp, apiKey, model) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return Result(it, Engine.CLOUD) }
        }
        progress("Leyendo el texto de la foto…")
        return ocr(context, uri)?.let { Result(it, Engine.OCR) }
    }

    private suspend fun onDevice(bmp: Bitmap, progress: (String) -> Unit): String? {
        val model = Generation.getClient()
        try {
            when (model.checkStatus()) {
                FeatureStatus.UNAVAILABLE -> return null
                FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                    // El modelo es del sistema (AICore), compartido por todas las apps: no ocupa en Faro
                    progress("Preparando la IA del móvil (la descarga el sistema una vez)…")
                    var ok = false
                    model.download().collect { st -> if (st is DownloadStatus.DownloadCompleted) ok = true; if (st is DownloadStatus.DownloadFailed) return@collect }
                    if (!ok) return null
                }
            }
            progress("Leyendo con la IA del móvil…")
            val req = generateContentRequest(ImagePart(bmp), TextPart(PROMPT)) {
                temperature = 0.1f
                maxOutputTokens = 1024
            }
            return model.generateContent(req).candidates.firstOrNull()?.text
        } finally {
            runCatching { model.close() }
        }
    }

    /** Gemini API (nivel gratuito con clave de aistudio.google.com). Un solo POST con la foto. */
    suspend fun cloud(bmp: Bitmap, apiKey: String, model: String): String? = withContext(Dispatchers.IO) {
        val jpeg = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", PROMPT))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)))))))
            put("generationConfig", JSONObject().put("temperature", 0.1))
        }.toString()
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000; conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", apiKey.trim())
            conn.outputStream.use { it.write(body.toByteArray()) }
            if (conn.responseCode !in 200..299) return@withContext null
            val resp = JSONObject(conn.inputStream.bufferedReader().readText())
            val parts = resp.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            (0 until parts.length()).joinToString("\n") { parts.getJSONObject(it).optString("text") }
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun ocr(context: Context, uri: Uri): String? = suspendCancellableCoroutine { cont ->
        runCatching {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromFilePath(context, uri))
                .addOnSuccessListener { r -> cont.resume(r.textBlocks.flatMap { it.lines }.joinToString("\n") { it.text }) }
                .addOnFailureListener { cont.resume(null) }
        }.onFailure { cont.resume(null) }
    }
}
