package com.faro.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.faro.app.BuildConfig
import com.faro.app.R
import com.faro.app.core.Channel
import com.faro.app.core.DutyCycleLimiter
import com.faro.app.core.Geo
import com.faro.app.core.Mode
import com.faro.app.core.PacketKind
import com.faro.app.core.PowerPolicy
import com.faro.app.core.RadioPlan
import com.faro.app.core.RawPacket
import com.faro.app.data.FaroRepository
import com.faro.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Servicio en primer plano que hace todo el trabajo de radio. Un único bucle de 1 s
 * decide, según [PowerPolicy], cuándo anunciar, escanear, pedir GPS, sincronizar por
 * internet o mandar un SMS. Todo lo demás está apagado.
 */
class FaroService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var repo: FaroRepository
    private lateinit var ble: BleEngine
    private lateinit var location: LocationEngine
    private lateinit var relay: RelayClient
    private lateinit var sms: SmsSender
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var uwb: UwbEngine
    private lateinit var aware: AwareEngine
    private lateinit var lora: LoraBridge
    private lateinit var near: NearCoordinator
    private val loraLimiter = DutyCycleLimiter()
    private var lastLoraOwnMs = 0L
    private val loraSentAt = HashMap<Long, Long>()

    private var battery = 100
    private var charging = false
    private var temperature = 25f

    private var plan: RadioPlan? = null
    private var ownPacket: RawPacket? = null
    private var ownBuiltMs = 0L
    private var ownKind: PacketKind? = null
    private var ownFixEpoch = -1L
    private var lastRotateMs = 0L
    private var rotation = 0
    private var scanOnUntil = 0L
    private var scanOffUntil = 0L
    private var lastRelayMs = 0L
    private var lastSmsMs = 0L
    private var lastSentDying = false
    private var foundToSend = 0
    private var relayBusy = false
    private var sosSmsPending = false
    private var lastTrackMs = 0L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0) battery = level * 100 / scale
            val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
            temperature = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250) / 10f
            repo.updateStatus { it.copy(battery = battery, charging = charging, temperatureC = temperature) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        repo = FaroRepository.get(this)
        createChannels(this)
        ble = BleEngine(
            this,
            onPacket = { p, rssi -> repo.ingest(p, Channel.BLE, rssi) },
            onState = { a, s -> repo.updateStatus { it.copy(advertising = a, scanning = s) } },
            onError = { kind, code -> repo.noteBleError(kind, code) },
        )
        location = LocationEngine(this) { repo.updateFix(it) }
        relay = RelayClient(this)
        sms = SmsSender(this)
        uwb = UwbEngine(this, repo, scope)
        aware = AwareEngine(this) { p, peer ->
            val id = repo.ingestFrom(p, Channel.AWARE)
            if (id > 0) aware.bind(peer, id)
        }
        near = NearCoordinator(this, repo, aware)
        lora = LoraBridge(this, onPacket = { repo.ingest(it, Channel.LORA) }, onState = { c -> repo.updateStatus { it.copy(loraConnected = c) } })
        ContextCompat.registerReceiver(this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_SEARCH -> repo.setMode(Mode.SEARCH)
            ACTION_REST -> repo.setMode(Mode.REST)
            ACTION_FOUND -> { foundToSend = 3; repo.setMode(Mode.REST) }
            // El SOS ya lo ha enviado la interfaz; aquí solo forzamos el SMS inmediato.
            ACTION_SOS -> sosSmsPending = true
            ACTION_SOS_ARM -> { sosArmedUntil = System.currentTimeMillis() + 10_000; updateNotification(); scope.launch { delay(10_500); updateNotification() } }
            ACTION_SOS_DISARM -> { sosArmedUntil = 0; updateNotification() }
            ACTION_SOS_FIRE -> {
                sosArmedUntil = 0
                val f = repo.myFix.value
                if (!repo.fest.mySos.value) repo.fest.triggerSos(f?.lat, f?.lon)
                repo.setMode(Mode.SEARCH)
                sosSmsPending = true
            }
            ACTION_SOS_CANCEL -> if (repo.fest.mySos.value) repo.fest.cancelSos()
            ACTION_LIGHT -> intent.getIntExtra("member", 0).takeIf { it > 0 }?.let { near.requestLight(it); repo.setMode(Mode.SEARCH) }
            ACTION_SOUND -> intent.getIntExtra("member", 0).takeIf { it > 0 }?.let { near.startSound(it) }
        }
        if (!startInForeground()) { stopSelf(); return START_NOT_STICKY }
        if (!running) {
            running = true
            repo.updateStatus { it.copy(serviceRunning = true) }
            scope.launch { loop() }
            scope.launch {
                repo.alerts.filterNotNull().collect { f ->
                    notifyAlert("${f.name} te está buscando", "Faro ha activado el modo Buscar automáticamente.")
                }
            }
            scope.launch {
                repo.mode.collect { m ->
                    plan = null // fuerza recalcular
                    ownPacket = null
                    if (m == Mode.SEARCH) {
                        lastRelayMs = 0 // sincroniza ya
                        acquireWakeLock()
                    } else releaseWakeLock()
                    updateNotification()
                }
            }
            scope.launch { repo.friends.collect { updateNotification() } }
            scope.launch {
                repo.idChangedNotice.filter { it }.collect {
                    plan = null; ownPacket = null // rehace mi paquete con el número nuevo
                    notifyAlert("Tu número ha cambiado", com.faro.app.core.CollisionDetector.NOTICE)
                }
            }
            scope.launch {
                repo.fest.sosAlerts.collect { id ->
                    val who = repo.friends.value.firstOrNull { it.memberId == id }?.name ?: "Alguien de tu grupo"
                    notifySos(who, id)
                    if (repo.mode.value != Mode.SEARCH) repo.setMode(Mode.SEARCH)
                }
            }
            scope.launch { repo.fest.medical.collect { updateMedicalNotification(it) } }
            scope.launch {
                repo.fest.mySos.collect { active ->
                    if (active) startSosLoop() else stopSosLoop()
                    updateNotification()
                }
            }
            scope.launch {
                repo.incomingMessage.filterNotNull().collect { m ->
                    val who = repo.friends.value.firstOrNull { it.memberId == m.fromMember }?.name ?: "Tu grupo"
                    notifyAlert("💬 $who", m.text, MSG_ID)
                }
            }
            scope.launch { repo.myFix.filterNotNull().distinctUntilChanged().collect { near.onFix(it) } }
            scope.launch {
                repo.lightRequest.filterNotNull().collect { (who, _) ->
                    val name = repo.friends.value.firstOrNull { it.memberId == who }?.name ?: "Tu amigo"
                    notifyLight(name)
                }
            }
            scope.launch { repo.nearEvents.collect { (from, type, data) -> near.onEvent(from, type, data) } }
        }
        return START_STICKY
    }

    private fun startInForeground(): Boolean {
        var types = 0
        if (Build.VERSION.SDK_INT >= 29) {
            if (Permissions.hasLocation(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (Permissions.hasBluetooth(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (types == 0) return false
        }
        return runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), types)
        }.isSuccess
    }

    private val gapWatch = com.faro.app.core.GapWatch()

    private suspend fun loop() {
        gapWatch.reset()
        while (scope.isActive) {
            gapWatch.onTick(System.currentTimeMillis())?.let { repo.noteTickGap(it) }
            runCatching { tick(System.currentTimeMillis()) }
            delay(if (repo.mode.value == Mode.SEARCH) 500 else 1000)
        }
    }

    private suspend fun tick(now: Long) {
        repo.expireSearchIfNeeded(now)
        val group = repo.group.value
        if (group == null) { ble.shutdown(); location.stop(); aware.stop(); lora.disconnect(); uwb.stop(); return }

        val mode = repo.mode.value
        val newPlan = PowerPolicy.plan(mode, battery, charging, temperature, location.stationary)
        if (newPlan != plan) {
            plan = newPlan
            if (Permissions.hasLocation(this)) location.apply(newPlan)
            scanOnUntil = 0; scanOffUntil = 0
        }
        val p = plan!!
        val btOk = Permissions.hasBluetooth(this) && ble.isEnabled
        repo.updateStatus { it.copy(bluetoothOn = ble.isEnabled) }

        // 1) Último aviso antes de quedarse sin batería: por todos los canales.
        val dying = battery <= PowerPolicy.LAST_POSITION_BATTERY && !charging
        if (dying && !lastSentDying) {
            lastSentDying = true
            repo.buildOwnPacket(PacketKind.LAST, battery)?.let { last ->
                ownPacket = last; ownKind = PacketKind.LAST; ownBuiltMs = now
                if (btOk) ble.advertise(last, true)
                syncRelay(listOf(last))
                if (BuildConfig.SMS_DIRECT && repo.prefs.smsEnabled) sms.send(repo.prefs.smsNumbers, last).also { if (it) lastSmsMs = now }
            }
        } else if (!dying) lastSentDying = false

        // 2) Mi paquete: se rehace cuando cambia la posición, el tipo o cada minuto (EID rotativo).
        val kind = when {
            foundToSend > 0 -> PacketKind.FOUND
            dying -> PacketKind.LAST
            else -> repo.ownKindForMode()
        }
        val fixEpoch = repo.myFix.value?.epochSeconds ?: 0
        if (ownPacket == null || kind != ownKind || fixEpoch != ownFixEpoch || now - ownBuiltMs > 60_000) {
            ownPacket = repo.buildOwnPacket(kind, battery)
            ownKind = kind; ownFixEpoch = fixEpoch; ownBuiltMs = now
            if (kind == PacketKind.FOUND) foundToSend--
        }

        val pending = repo.pendingOutgoing(now)
        near.tick(now, mode)

        // 3) UWB: solo con la pantalla Buscar abierta y el amigo ya cerca por Bluetooth/GPS.
        updateUwb(now)
        val uwbPacket = uwb.advertInfo?.let { repo.buildUwbPacket(it) }

        // 4) Anuncio BLE rotando entre: mi posición, UWB, mensajes pendientes, mi apodo y la malla.
        val urgent = uwbPacket != null || pending.isNotEmpty()
        // Búsqueda fina: rotación cada 300 ms para que pasen pasos, presión y satélites
        val rotateEvery = if (near.fine) 300L else if (p.advertiseLowLatency || urgent) 1_500L else 6_000L
        if (btOk && now - lastRotateMs >= rotateEvery) {
            lastRotateMs = now
            rotation++
            val next = when {
                near.fine && rotation % 3 != 0 -> near.poll() ?: uwbPacket
                uwbPacket != null && rotation % 2 == 0 -> uwbPacket
                mode == Mode.SEARCH && rotation % 4 == 2 -> near.poll()
                pending.isNotEmpty() && rotation % 3 == 1 -> pending[(rotation / 3) % pending.size]
                rotation % 2 == 0 -> repo.mesh.poll()
                rotation % 10 == 5 -> repo.buildOwnPacket(PacketKind.NAME, battery)
                else -> null
            } ?: ownPacket
            next?.let { ble.advertise(it, p.advertiseLowLatency || urgent) }
        } else if (!btOk) ble.stopAdvertising()

        // 5) Wi‑Fi Aware: más alcance que BLE, solo al buscar o con mensajes por entregar.
        if (repo.prefs.awareEnabled && (mode == Mode.SEARCH || pending.isNotEmpty())) {
            aware.start(ownPacket)
            if (rotation % 2 == 0) aware.push(ownPacket, pending + near.snapshot())
        } else aware.stop()
        repo.updateStatus { it.copy(awareOn = aware.running, awarePeers = aware.peerCount, uwbActive = uwb.active) }

        // 6) LoRa (si hay un nodo Meshtastic emparejado), respetando el 1 % legal.
        updateLora(now, mode, pending)

        // 7) Escaneo con ciclo de trabajo.
        if (btOk) {
            if (p.bleScanDutyOffMs == 0L) ble.startScan(p.bleScanLowLatency)
            else if (now < scanOnUntil) ble.startScan(p.bleScanLowLatency)
            else if (now < scanOffUntil) ble.stopScan()
            else { scanOnUntil = now + p.bleScanDutyOnMs; scanOffUntil = scanOnUntil + p.bleScanDutyOffMs; ble.startScan(p.bleScanLowLatency) }
        } else ble.stopScan()

        // 8) Internet en ráfagas (antes si hay mensajes pendientes).
        val relayEvery = if (pending.isNotEmpty()) minOf(p.relaySyncIntervalMs, 20_000L) else p.relaySyncIntervalMs
        if (now - lastRelayMs >= relayEvery) {
            lastRelayMs = now
            syncRelay(listOfNotNull(ownPacket) + pending)
        }

        // 9) SOS: por SMS en el acto si está activado (sin esperar al silencio ni al límite).
        if (sosSmsPending) {
            sosSmsPending = false
            if (BuildConfig.SMS_DIRECT && repo.prefs.smsEnabled) listOfNotNull(ownPacket, pending.lastOrNull()).forEach { sms.send(repo.prefs.smsNumbers, it) }
        }

        // 10) Recorrido (km andados) y recordatorio de agua/crema.
        repo.myFix.value?.let { f -> if (now - lastTrackMs > 20_000 && f.accuracy < 40) { lastTrackMs = now; repo.fest.recordTrack(f.lat, f.lon, f.epochSeconds) } }
        hydrationReminder(now)

        // 11) SMS de respaldo (posición + el último mensaje pendiente).
        val smsPlan = if (pending.isNotEmpty()) p.copy(smsAllowed = true) else p
        if (BuildConfig.SMS_DIRECT && repo.prefs.smsEnabled && PowerPolicy.shouldSendSms(smsPlan, now, maxOf(repo.lastHeardMs, serviceStartMs), lastSmsMs)) {
            val toSend = listOfNotNull(ownPacket, pending.lastOrNull())
            var ok = false
            toSend.forEach { if (sms.send(repo.prefs.smsNumbers, it)) ok = true }
            if (ok) { lastSmsMs = now; repo.updateStatus { s -> s.copy(smsLastSentMs = now) } }
        }
    }

    private fun hydrationReminder(now: Long) {
        val fest = repo.fest
        if (!fest.hydrationReminders || now - fest.lastHydrateMs < 100 * 60_000L) return
        val hour = java.time.LocalTime.now().hour
        if (hour !in 12..23) return
        fest.lastHydrateMs = now
        val text = if (hour in 12..18) "Bebe agua y renueva la crema solar ☀️" else "Bebe un poco de agua 💧 (y alterna con el alcohol)"
        com.faro.app.data.Reminders.notify(this, 7100, "Recordatorio", text, "salud")
    }

    private fun notifySos(who: String, id: Int) {
        val open = PendingIntent.getActivity(
            this, 40, Intent(this, MainActivity::class.java).setAction(ACTION_OPEN_SOS).putExtra("member", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, CH_SOS)
            .setSmallIcon(R.drawable.ic_stat_faro)
            .setContentTitle("🆘 $who necesita ayuda")
            .setContentText("Toca para ir hacia su posición.")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVibrate(longArrayOf(0, 800, 300, 800, 300, 800, 300, 800))
            .setColor(0xFFFF4D5E.toInt())
            .setAutoCancel(true)
            .setContentIntent(open)
            .apply {
                // En Android 14+ solo apps de llamadas/alarmas pueden abrir la pantalla completa;
                // si no se puede, queda como notificación urgente (suena y vibra igual)
                val nm = getSystemService(NotificationManager::class.java)
                if (Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()) setFullScreenIntent(open, true)
            }
            .build()
        if (Build.VERSION.SDK_INT < 33 || Permissions.granted(this, android.Manifest.permission.POST_NOTIFICATIONS)) {
            getSystemService(NotificationManager::class.java).notify(SOS_ID + id, n)
        }
    }

    /** Ficha médica visible con el móvil bloqueado (solo si el usuario lo activa). */
    private fun updateMedicalNotification(m: com.faro.app.data.MedicalCard) {
        val nm = getSystemService(NotificationManager::class.java)
        if (!m.onLockScreen || m.isEmpty) { nm.cancel(MED_ID); return }
        if (Build.VERSION.SDK_INT >= 33 && !Permissions.granted(this, android.Manifest.permission.POST_NOTIFICATIONS)) return
        val lines = listOfNotNull(
            m.name.takeIf { it.isNotBlank() }, m.blood.takeIf { it.isNotBlank() }?.let { "Grupo sanguíneo: $it" },
            m.allergies.takeIf { it.isNotBlank() }?.let { "Alergias: $it" }, m.meds.takeIf { it.isNotBlank() }?.let { "Medicación: $it" },
            m.iceName.takeIf { it.isNotBlank() || m.icePhone.isNotBlank() }?.let { "Emergencias: ${m.iceName} ${m.icePhone}" },
            m.notes.takeIf { it.isNotBlank() },
        )
        val n = NotificationCompat.Builder(this, CH_MED)
            .setSmallIcon(R.drawable.ic_stat_faro)
            .setContentTitle("⛑️ Información médica")
            .setContentText(lines.joinToString(" · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setSilent(true)
            .build()
        nm.notify(MED_ID, n)
    }

    private fun updateUwb(now: Long) {
        val target = repo.uwbTarget.value
        val f = target?.let { id -> repo.friends.value.firstOrNull { it.memberId == id } }
        val fix = repo.myFix.value
        val bleNear = f != null && now - f.bleSeenAtMs < 20_000 && (f.bleDistanceM ?: 99.0) < 40
        val gpsNear = f != null && fix != null && f.hasFix && Geo.distance(fix.lat, fix.lon, f.lat!!, f.lon!!) < 60
        if (target != null && f != null && (bleNear || gpsNear) && repo.prefs.uwbEnabled) uwb.start(target) else if (uwb.active) uwb.stop()
    }

    private fun updateLora(now: Long, mode: Mode, pending: List<RawPacket>) {
        val addr = repo.prefs.loraAddress
        if (addr.isBlank()) { if (lora.connected) lora.disconnect(); return }
        lora.connect(addr)
        if (!lora.connected) return
        // Mensajes primero: cada uno se repite como mucho cada 2 min.
        loraSentAt.entries.removeAll { now - it.value > 15 * 60_000 }
        pending.firstOrNull { now - (loraSentAt[it.dedupKey] ?: 0) > 120_000 }?.let { msg ->
            if (loraLimiter.tryAcquire(now) && lora.send(msg)) {
                loraSentAt[msg.dedupKey] = now
                repo.updateStatus { it.copy(loraSent = it.loraSent + 1) }
            }
            return
        }
        val every = if (mode == Mode.SEARCH) 60_000L else 10 * 60_000L
        val own = ownPacket ?: return
        if (now - lastLoraOwnMs >= every && loraLimiter.tryAcquire(now) && lora.send(own)) {
            lastLoraOwnMs = now
            repo.updateStatus { it.copy(loraSent = it.loraSent + 1) }
        }
    }

    private val serviceStartMs = System.currentTimeMillis()

    private fun syncRelay(mine: List<RawPacket>) {
        val host = repo.prefs.relayHost
        val keys = repo.keys ?: return
        if (host.isBlank() || relayBusy || !relay.hasNetwork()) return
        relayBusy = true
        scope.launch {
            val res = withContext(Dispatchers.IO) { relay.exchange(host, repo.prefs.relayPort, keys.roomToken, mine) }
            relayBusy = false
            res.onSuccess { list ->
                list.forEach { repo.ingest(it, Channel.RELAY) }
                repo.updateStatus { it.copy(relayLastOkMs = System.currentTimeMillis(), relayLastError = null) }
            }.onFailure { e -> repo.updateStatus { it.copy(relayLastError = e.javaClass.simpleName) } }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "faro:search").apply {
            setReferenceCounted(false)
            acquire(PowerPolicy.SEARCH_TIMEOUT_MS + 30_000)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    // ---------- Notificaciones ----------

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val searching = repo.mode.value == Mode.SEARCH
        val fix = repo.myFix.value
        val text = repo.friends.value.joinToString(" · ") { f ->
            val d = if (fix != null && f.hasFix) Geo.formatDistance(Geo.distance(fix.lat, fix.lon, f.lat!!, f.lon!!)) else "?"
            "${f.name} $d"
        }.ifBlank { "Esperando a tu grupo…" }
        val toggle = PendingIntent.getService(
            this, 1, Intent(this, FaroService::class.java).setAction(if (searching) ACTION_REST else ACTION_SEARCH),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(this, 2, Intent(this, FaroService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        fun svc(code: Int, action: String) = PendingIntent.getService(this, code, Intent(this, FaroService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)
        val sosActive = repo.fest.mySos.value
        val armed = System.currentTimeMillis() < sosArmedUntil

        // Acciones que funcionan con la pantalla bloqueada (no piden desbloquear)
        fun actions(b: NotificationCompat.Builder): NotificationCompat.Builder = when {
            sosActive -> b.addAction(action("✅ Estoy bien", svc(5, ACTION_SOS_CANCEL)))
            armed -> b.addAction(action("🆘 CONFIRMAR SOS", svc(6, ACTION_SOS_FIRE))).addAction(action("Cancelar", svc(7, ACTION_SOS_DISARM)))
            else -> b.addAction(action("🆘 SOS", svc(8, ACTION_SOS_ARM)))
                .addAction(action(if (searching) "Parar búsqueda" else "Buscar", toggle))
                .addAction(action("Apagar", stop))
        }
        val title = when {
            sosActive -> "🆘 SOS ACTIVO · enviando tu ubicación"
            armed -> "¿Enviar SOS a tu grupo y contactos?"
            searching -> "Buscando a tu grupo"
            else -> "Faro activo · ahorro de batería"
        }
        // Versión para la pantalla bloqueada: sin nombres ni distancias, pero con el botón SOS
        val publicVersion = actions(
            NotificationCompat.Builder(this, CH_STATUS).setSmallIcon(R.drawable.ic_stat_faro).setContentTitle(title)
                .setContentText(if (armed) "Toca CONFIRMAR en 10 s" else "Faro")
                .setColor(0xFF00E5FF.toInt()),
        ).build()
        return actions(
            NotificationCompat.Builder(this, CH_STATUS)
                .setSmallIcon(R.drawable.ic_stat_faro)
                .setContentTitle(title)
                .setContentText(if (armed) "Toca CONFIRMAR en los próximos 10 s" else text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .setColor(if (sosActive || armed) 0xFFFF4D5E.toInt() else 0xFF00E5FF.toInt())
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE),
        ).build()
    }

    /** Acción de notificación que se puede pulsar sin desbloquear el móvil. */
    private fun action(label: String, pi: PendingIntent) =
        NotificationCompat.Action.Builder(0, label, pi).setAuthenticationRequired(false).build()

    private var sosArmedUntil = 0L

    // ------------------------------------------------------------------ SOS en directo

    private var sosLoop: kotlinx.coroutines.Job? = null

    /** Mientras el SOS esté activo: SMS a los contactos de emergencia con la ubicación al día. */
    private fun startSosLoop() {
        if (sosLoop?.isActive == true) return
        sosLoop = scope.launch {
            val started = System.currentTimeMillis()
            var last: com.faro.app.data.MyFix? = null
            var lastSent = 0L
            var first = true
            while (isActive && System.currentTimeMillis() - started < 90 * 60_000L) {
                val f = repo.myFix.value
                val now = System.currentTimeMillis()
                val moved = f != null && last != null && Geo.distance(f.lat, f.lon, last.lat, last.lon) > 25
                if (first || moved || now - lastSent > 2 * 60_000L) {
                    if (sendEmergencySms(f, first)) { lastSent = now; last = f; first = false }
                    else if (first) first = false
                }
                delay(15_000)
            }
        }
    }

    private fun stopSosLoop() {
        val wasActive = sosLoop?.isActive == true
        sosLoop?.cancel(); sosLoop = null
        if (wasActive) {
            val name = repo.prefs.nickname.ifBlank { "Tu contacto" }
            sendOrCompose(repo.fest.emergencyContacts.map { it.second }, "✅ $name está bien. Ya no necesita ayuda. (Faro)", first = true)
        }
    }

    private fun sendEmergencySms(f: com.faro.app.data.MyFix?, first: Boolean): Boolean {
        val phones = repo.fest.emergencyContacts.map { it.second }
        if (phones.isEmpty()) return false
        val name = repo.prefs.nickname.ifBlank { "Tu contacto" }
        val time = java.time.LocalTime.now().let { "%02d:%02d".format(it.hour, it.minute) }
        val where = f?.let { "https://maps.google.com/?q=%.6f,%.6f (±%d m, %s)".format(java.util.Locale.ROOT, it.lat, it.lon, it.accuracy.toInt(), time) }
            ?: "ubicación no disponible aún"
        val txt = if (first) "🆘 $name necesita ayuda. Ubicación: $where. Te mandaré su posición actualizada. (Faro)"
        else "🆘 $name (actualización): $where"
        return sendOrCompose(phones, txt, first)
    }

    /**
     * Versión completa: manda el SMS directamente. Versión de Google Play (Play no deja enviar
     * SMS a apps que no son la app de mensajes): deja lista una notificación que abre tu app de
     * SMS con los contactos y el texto puestos; solo hay que pulsar enviar. Tus amigos del grupo
     * reciben el SOS igualmente por Bluetooth, la malla, LoRa o internet.
     */
    private fun sendOrCompose(phones: List<String>, txt: String, first: Boolean): Boolean {
        if (BuildConfig.SMS_DIRECT) return sms.sendText(phones, txt)
        if (phones.isEmpty()) return false
        if (Build.VERSION.SDK_INT >= 33 && !Permissions.granted(this, android.Manifest.permission.POST_NOTIFICATIONS)) return false
        val compose = Intent(Intent.ACTION_SENDTO, "smsto:${phones.joinToString(";")}".toUri()).putExtra("sms_body", txt)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(this, 77, compose, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, CH_SOS)
            .setSmallIcon(R.drawable.ic_stat_faro)
            .setContentTitle(if (txt.startsWith("✅")) "Avisa a tus contactos de que estás bien" else "🆘 Toca para mandar el SMS a tus contactos")
            .setContentText(txt)
            .setStyle(NotificationCompat.BigTextStyle().bigText(txt))
            .setPriority(NotificationCompat.PRIORITY_MAX).setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(!first)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        getSystemService(NotificationManager::class.java).notify(SMS_COMPOSE_ID, n)
        return true
    }

    private fun updateNotification() {
        if (!running) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification()) }
    }

    /** Un amigo me busca con la cámara: al tocar se abre la baliza a pantalla completa. */
    private fun notifyLight(who: String) {
        if (Build.VERSION.SDK_INT >= 33 && !Permissions.granted(this, android.Manifest.permission.POST_NOTIFICATIONS)) return
        val open = PendingIntent.getActivity(
            this, 41, Intent(this, MainActivity::class.java).setAction(ACTION_OPEN_BEACON),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_faro)
            .setContentTitle("💡 $who te busca con la cámara")
            .setContentText("Toca para encender la baliza y levanta el móvil por encima de la cabeza")
            .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true).setVibrate(longArrayOf(0, 200, 100, 200))
            .setContentIntent(open)
            .build()
        getSystemService(NotificationManager::class.java).notify(LIGHT_ID, n)
    }

    private fun notifyAlert(title: String, text: String, id: Int = ALERT_ID) {
        if (Build.VERSION.SDK_INT >= 33 && !Permissions.granted(this, android.Manifest.permission.POST_NOTIFICATIONS)) return
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_faro)
            .setContentTitle(title).setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setVibrate(longArrayOf(0, 300, 150, 300, 150, 600))
            .setContentIntent(open)
            .build()
        getSystemService(NotificationManager::class.java).notify(id, n)
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        ble.shutdown()
        location.stop()
        uwb.stop()
        aware.stop()
        lora.disconnect()
        near.stop()
        releaseWakeLock()
        runCatching { unregisterReceiver(batteryReceiver) }
        repo.updateStatus { it.copy(serviceRunning = false, advertising = false, scanning = false) }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "faro.STOP"
        const val ACTION_SEARCH = "faro.SEARCH"
        const val ACTION_REST = "faro.REST"
        const val ACTION_FOUND = "faro.FOUND"
        private const val CH_STATUS = "estado"
        private const val CH_ALERT = "avisos"
        private const val NOTIF_ID = 7
        private const val ALERT_ID = 8
        private const val MSG_ID = 9
        private const val MED_ID = 11
        private const val LIGHT_ID = 12
        private const val SMS_COMPOSE_ID = 13
        private const val SOS_ID = 2000
        private const val CH_SOS = "sos"
        private const val CH_MED = "ficha"
        const val ACTION_SOS = "faro.SOS"
        const val ACTION_OPEN_SOS = "faro.OPEN_SOS"
        const val ACTION_SOUND = "faro.SOUND"
        const val ACTION_LIGHT = "faro.LIGHT"
        const val ACTION_OPEN_BEACON = "faro.OPEN_BEACON"
        const val ACTION_SOS_ARM = "faro.SOS_ARM"
        const val ACTION_SOS_DISARM = "faro.SOS_DISARM"
        const val ACTION_SOS_FIRE = "faro.SOS_FIRE"
        const val ACTION_SOS_CANCEL = "faro.SOS_CANCEL"
        @Volatile var running = false
            private set

        fun createChannels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Estado de Faro", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_SOS, "SOS de tu grupo", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true); vibrationPattern = longArrayOf(0, 800, 300, 800, 300, 800)
                setBypassDnd(true); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
            nm.createNotificationChannel(NotificationChannel(CH_MED, "Ficha médica en pantalla de bloqueo", NotificationManager.IMPORTANCE_LOW).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
            nm.createNotificationChannel(
                NotificationChannel(CH_ALERT, "Te están buscando", NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 300, 150, 300, 150, 600)
                },
            )
        }

        fun start(c: Context, action: String? = null, member: Int = 0) {
            val i = Intent(c, FaroService::class.java).setAction(action).putExtra("member", member)
            runCatching { ContextCompat.startForegroundService(c, i) }
        }

        fun stop(c: Context) = c.stopService(Intent(c, FaroService::class.java))
    }
}
