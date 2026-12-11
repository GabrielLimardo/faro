package com.faro.app.data

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.faro.app.R
import com.faro.app.service.Permissions
import com.faro.app.ui.MainActivity
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Avisos de "Mi horario": X minutos antes de cada concierto marcado.
 * Usa alarmas inexactas que el sistema respeta incluso en reposo (sin pedir el permiso de
 * alarmas exactas): llegan con un margen de 1–2 min, de sobra para ir al escenario.
 */
object Reminders {
    private const val CHANNEL = "conciertos"
    private const val MAX = 40

    fun schedule(context: Context, fest: FestStore) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val l = fest.lineup.value
        // Cancela las anteriores
        for (i in 0 until MAX) {
            PendingIntent.getBroadcast(context, 1000 + i, Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
                ?.let { am.cancel(it); it.cancel() }
        }
        if (l == null) return
        val now = LocalDateTime.now()
        val mins = fest.reminderMinutes.toLong()
        l.acts.filter { it.id in fest.favs.value && it.start.minusMinutes(mins).isAfter(now) }
            .sortedBy { it.start }.take(MAX).forEachIndexed { i, a ->
                val at = a.start.minusMinutes(mins).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val intent = Intent(context, ReminderReceiver::class.java)
                    .putExtra("title", "En $mins min: ${a.artist}")
                    .putExtra("text", "${a.stage} · ${a.start.toLocalTime()}–${a.end.toLocalTime()}")
                    .putExtra("id", a.id)
                val pi = PendingIntent.getBroadcast(context, 1000 + i, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
    }

    fun notify(context: Context, id: Int, title: String, text: String, channel: String = CHANNEL) {
        if (Build.VERSION.SDK_INT >= 33 && !Permissions.granted(context, android.Manifest.permission.POST_NOTIFICATIONS)) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Mis conciertos", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("salud", "Agua y crema solar", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, id, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(
            id,
            NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_stat_faro)
                .setContentTitle(title).setContentText(text).setAutoCancel(true).setContentIntent(open).build(),
        )
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Reminders.notify(context, 5000 + (intent.getIntExtra("id", 0) and 0xFFF), intent.getStringExtra("title") ?: "Concierto", intent.getStringExtra("text") ?: "")
    }
}

/** Tras reiniciar el móvil, vuelve a programar los avisos de conciertos. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == "android.intent.action.MY_PACKAGE_REPLACED") {
            Reminders.schedule(context, FaroRepository.get(context).fest)
        }
    }
}
