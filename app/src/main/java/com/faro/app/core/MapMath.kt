package com.faro.app.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Calibración de un plano del festival (una foto o imagen del mapa oficial) con dos
 * puntos: tocas un punto del plano estando físicamente allí (con GPS) y repites en otro
 * sitio. Con eso se calcula escala, giro y desplazamiento (transformación de semejanza),
 * suficiente para un recinto de pocos km donde la Tierra es "plana".
 */
data class GeoPoint(val lat: Double, val lon: Double)
data class ImgPoint(val x: Double, val y: Double)
data class ControlPoint(val img: ImgPoint, val geo: GeoPoint)

class PlanCalibration(private val a: ControlPoint, private val b: ControlPoint) {
    private val origin = a.geo
    private val cosLat = cos(Math.toRadians(origin.lat))
    private val scale: Double      // píxeles por metro
    private val rotation: Double   // radianes (de metros a píxeles)

    init {
        val (ex, ny) = toMeters(b.geo)
        val dx = b.img.x - a.img.x
        val dy = b.img.y - a.img.y
        val meters = hypot(ex, ny)
        require(meters > 5) { "Los dos puntos deben estar al menos a 5 m" }
        require(hypot(dx, dy) > 10) { "Los dos puntos del plano están demasiado juntos" }
        scale = hypot(dx, dy) / meters
        // En imagen, y crece hacia abajo; en el mundo, norte hacia arriba.
        rotation = atan2(dy, dx) - atan2(-ny, ex)
    }

    private fun toMeters(g: GeoPoint): Pair<Double, Double> {
        val east = Math.toRadians(g.lon - origin.lon) * EARTH * cosLat
        val north = Math.toRadians(g.lat - origin.lat) * EARTH
        return east to north
    }

    fun toImage(g: GeoPoint): ImgPoint {
        val (e, n) = toMeters(g)
        val x0 = e * scale
        val y0 = -n * scale
        val c = cos(rotation); val s = sin(rotation)
        return ImgPoint(a.img.x + x0 * c - y0 * s, a.img.y + x0 * s + y0 * c)
    }

    fun toGeo(p: ImgPoint): GeoPoint {
        val dx = p.x - a.img.x; val dy = p.y - a.img.y
        val c = cos(-rotation); val s = sin(-rotation)
        val x0 = dx * c - dy * s
        val y0 = dx * s + dy * c
        val e = x0 / scale; val n = -y0 / scale
        return GeoPoint(
            origin.lat + Math.toDegrees(n / EARTH),
            origin.lon + Math.toDegrees(e / (EARTH * cosLat)),
        )
    }

    /** Hacia dónde queda el norte en el plano, en grados (0 = arriba). */
    val northUpDegrees: Double get() = -Math.toDegrees(rotation)

    companion object { private const val EARTH = 6_371_008.8 }
}
