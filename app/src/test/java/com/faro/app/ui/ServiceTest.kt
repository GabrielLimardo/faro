package com.faro.app.ui

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.faro.app.core.Mode
import com.faro.app.data.FaroRepository
import com.faro.app.data.MyFix
import com.faro.app.service.FaroService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/** El servicio arranca en primer plano, anuncia por Bluetooth y vuelve solo a reposo. */
@RunWith(AndroidJUnit4::class)
class ServiceTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun setup(): FaroRepository {
        FaroRepository.resetForTests()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT,
        )
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setEnabled(true)
        val repo = FaroRepository.get(app)
        repo.prefs.onboarded = true
        repo.prefs.nickname = "Gabriel"
        repo.createGroup("Test")
        repo.updateFix(MyFix(40.0, -3.0, 5f, System.currentTimeMillis() / 1000, 0f, null))
        return repo
    }

    @Test fun startsForegroundAndAdvertises() {
        val repo = setup()
        val controller = Robolectric.buildService(FaroService::class.java).create().startCommand(0, 1)
        ShadowLooper.idleMainLooper(8L, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(repo.status.value.serviceRunning)
        assertTrue("debe tener notificación en primer plano", shadowOf(controller.get()).isLastForegroundNotificationAttached)
        assertTrue("debe estar anunciando por BLE", repo.status.value.advertising)
        controller.destroy()
        assertEquals(false, repo.status.value.serviceRunning)
    }

    @Test fun searchCommandEntersSearchMode() {
        val repo = setup()
        val intent = android.content.Intent(app, FaroService::class.java).setAction(FaroService.ACTION_SEARCH)
        val controller = Robolectric.buildService(FaroService::class.java, intent).create().startCommand(0, 1)
        ShadowLooper.idleMainLooper(2L, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(Mode.SEARCH, repo.mode.value)
        controller.destroy()
    }

    @Test fun lockScreenSosNeedsConfirmation() {
        val repo = setup()
        val svc = Robolectric.buildService(FaroService::class.java).create().startCommand(0, 1)
        fun send(action: String) = svc.get().onStartCommand(android.content.Intent(app, FaroService::class.java).setAction(action), 0, 2)
        send(FaroService.ACTION_SOS_ARM)
        assertEquals(false, repo.fest.mySos.value)   // un solo toque no envía nada
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val n = shadowOf(nm).allNotifications.last()
        assertTrue(n.extras.getString(android.app.Notification.EXTRA_TITLE)!!.contains("SOS"))
        assertTrue("la versión de pantalla bloqueada lleva el botón", n.publicVersion?.actions?.any { it.title.contains("CONFIRMAR") } == true)
        send(FaroService.ACTION_SOS_FIRE)
        assertTrue(repo.fest.mySos.value)
        assertEquals(Mode.SEARCH, repo.mode.value)
        send(FaroService.ACTION_SOS_CANCEL)
        assertEquals(false, repo.fest.mySos.value)
        svc.destroy()
    }

    @Test fun nearMessagesFromFriendFeedTheFusion() {
        val repo = setup()
        val keys = com.faro.app.core.GroupKeys(repo.group.value!!.key)
        val friend = com.faro.app.core.PacketSealer(keys)
        val fid = 150
        var seq = 1
        fun near(payload: ByteArray) = repo.ingest(friend.seal(fid, com.faro.app.core.PacketKind.UWB, seq++, payload, ttl = 0), com.faro.app.core.Channel.BLE, -65)
        val now = System.currentTimeMillis()
        repo.ingest(friend.seal(fid, com.faro.app.core.PacketKind.POSITION, seq++, com.faro.app.core.PositionPayload.of(40.0001, -3.0, now / 1000, 80, 5f).encode()), com.faro.app.core.Channel.BLE, -65)
        // Lucía me cuenta que me ha medido a 9,2 m con Wi‑Fi RTT y cómo de fuerte me oye
        near(com.faro.app.core.Near.range(com.faro.app.core.Near.Range(repo.memberId, com.faro.app.core.Near.Tech.RTT, 9.2, 1.0)))
        near(com.faro.app.core.Near.heard(listOf(repo.memberId to -70)))
        val est = repo.fusion.estimates.value[fid]?.estimate
        org.junit.Assert.assertNotNull(est)
        assertTrue("fuentes: ${est!!.sources}", "Wi‑Fi RTT" in est.sources)
        assertEquals(9.5, est.distance, 2.5)
        // Los paquetes de campo cercano cuentan como Bluetooth directo (para el RSSI)
        assertTrue(repo.rssiSmoothed.containsKey(fid))
    }
}
