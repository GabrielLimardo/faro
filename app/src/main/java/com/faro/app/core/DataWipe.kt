package com.faro.app.core

import java.io.File

/**
 * «Borrar todos mis datos»: qué se borra, qué NO se puede borrar desde el móvil y cómo vaciar carpetas.
 * Lógica pura (sin Android). Los textos se enseñan en la confirmación y deben coincidir con la
 * política de privacidad (Legal.PRIVACY, apartado «Cuánto tiempo se guardan»).
 */
object DataWipe {
    /** Lo que borra el botón, en el orden en que se enseña. */
    val WIPED: List<String> = listOf(
        "Tu grupo, su clave y las posiciones de tus amigos",
        "Todos los mensajes",
        "Tu recorrido a pie y los kilómetros",
        "Las fotos de recuerdos y las grabaciones del modo registro",
        "Tu ficha médica y tus contactos de emergencia",
        "Gastos, puntos guardados, encuestas, lista y cartel del festival",
        "El plano del festival, los mapas descargados y tu clave de Gemini",
        "Tu apodo y todos los ajustes",
    )

    /** Lo que Faro NO puede borrar desde tu móvil. */
    val KEPT: List<String> = listOf(
        "Lo que tus amigos ya recibieron mientras estabas en el grupo: está en sus móviles",
        "Lo que hayas compartido o exportado fuera de Faro (archivos, capturas, mensajes SMS enviados)",
        "Lo que haya guardado un servidor de relevo o Google (si usaste tu clave de Gemini): pídeselo a ellos",
    )

    /**
     * Borra todo lo que hay dentro de [dir] (archivos y subcarpetas), pero no la carpeta en sí.
     * Devuelve cuántos elementos se borraron. Si [dir] no existe, devuelve 0.
     */
    fun clearDir(dir: File?): Int {
        if (dir == null || !dir.isDirectory) return 0
        var n = 0
        dir.listFiles()?.forEach { f ->
            if (f.isDirectory) n += clearDir(f)
            if (f.delete()) n++
        }
        return n
    }
}
