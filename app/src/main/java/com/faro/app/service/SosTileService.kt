package com.faro.app.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.faro.app.data.FaroRepository

/**
 * Botón SOS en los ajustes rápidos (desliza desde arriba), usable con el móvil bloqueado.
 * Primer toque: se arma 5 s ("Toca otra vez"). Segundo toque: envía el SOS.
 * Si el SOS ya está activo, un toque lo cancela ("estoy bien").
 */
class SosTileService : TileService() {
    private var armedUntil = 0L

    override fun onStartListening() { render() }

    override fun onClick() {
        val repo = FaroRepository.get(this)
        val now = System.currentTimeMillis()
        when {
            repo.fest.mySos.value -> { repo.fest.cancelSos(); FaroService.start(this, FaroService.ACTION_SOS_CANCEL) }
            now < armedUntil -> {
                armedUntil = 0
                FaroService.start(this, FaroService.ACTION_SOS_FIRE)
            }
            else -> {
                armedUntil = now + 5_000
                qsTile?.let { it.label = "Toca otra vez = SOS"; it.state = Tile.STATE_ACTIVE; it.updateTile() }
                android.os.Handler(mainLooper).postDelayed({ render() }, 5_200)
                return
            }
        }
        android.os.Handler(mainLooper).postDelayed({ render() }, 800)
    }

    private fun render() {
        val t = qsTile ?: return
        val active = FaroRepository.get(this).fest.mySos.value
        t.label = if (active) "SOS activo" else "SOS Faro"
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = if (active) "Toca: estoy bien" else "2 toques"
        t.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.updateTile()
    }
}
