package com.faro.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.faro.app.core.Channel
import com.faro.app.core.SmsCodec
import com.faro.app.data.FaroRepository

/** Recibe los SMS "FARO:…" de respaldo y los trata como cualquier otro paquete. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val repo = FaroRepository.get(context)
        if (!repo.prefs.smsEnabled) return
        val body = Telephony.Sms.Intents.getMessagesFromIntent(intent).joinToString("") { it.messageBody ?: "" }
        SmsCodec.decode(body)?.let { repo.ingest(it, Channel.SMS) }
    }
}
