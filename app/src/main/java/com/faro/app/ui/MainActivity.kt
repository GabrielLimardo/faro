package com.faro.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.faro.app.core.Invite
import com.faro.app.data.FaroRepository
import com.faro.app.service.FaroService
import com.faro.app.service.Permissions
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

sealed interface Screen {
    data object Home : Screen
    data object Group : Screen
    data object Settings : Screen
    data class FindFriend(val memberId: Int) : Screen
    data class FindSpot(val spotId: String) : Screen
    data object Beacon : Screen
    data class LightFind(val memberId: Int) : Screen
    data object Messages : Screen
    data object Map : Screen
    data object Guide : Screen
    data object Lineup : Screen
    data object More : Screen
    data object Safety : Screen
    data object Expenses : Screen
    data object Summary : Screen
    data object Record : Screen
    data object Privacy : Screen
    data object Advisor : Screen
}

class MainActivity : ComponentActivity() {
    private lateinit var repo: FaroRepository
    private var screen by mutableStateOf<Screen>(Screen.Home)
    private var permsVersion by mutableIntStateOf(0)
    private var pendingInvite by mutableStateOf<Pair<String, ByteArray>?>(null)
    private var pendingLineup by mutableStateOf<com.faro.app.core.Lineup?>(null)

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permsVersion++
        ensureService()
    }

    private val smsPermLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        repo.prefs.smsEnabled = res.values.all { it }
        if (!repo.prefs.smsEnabled) toast("Sin permiso de SMS no se puede usar el respaldo por SMS")
        permsVersion++
    }

    private val singlePermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { permsVersion++ }
    private var pendingSoundMember = 0
    private val micLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok && pendingSoundMember > 0) FaroService.start(this, FaroService.ACTION_SOUND, pendingSoundMember)
        else if (!ok) toast("Sin micrófono no se puede medir con sonido")
    }

    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@registerForActivityResult
        val invite = Invite.decode(text)
        if (invite == null) { toast("Ese QR no es una invitación de Faro"); return@registerForActivityResult }
        repo.joinGroup(invite.first, invite.second)
        toast("Te has unido a «${invite.first}»")
        ensureService()
        screen = Screen.Home
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        repo = FaroRepository.get(this)
        if (savedInstanceState == null && intent?.action == FaroService.ACTION_SEARCH) repo.setMode(com.faro.app.core.Mode.SEARCH)
        handleShared(intent)
        setContent {
            FaroTheme {
                @Suppress("UNUSED_VARIABLE") val v = permsVersion
                val group by repo.group.collectAsStateWithLifecycle()
                val hasCore = Permissions.hasBluetooth(this) && Permissions.hasLocation(this)
                val actions = actions()
                when {
                    !repo.prefs.onboarded || !hasCore ->
                        if (screen == Screen.Privacy) PrivacyScreen { screen = Screen.Home } else OnboardingScreen(repo, hasCore, actions)
                    group == null -> GroupScreen(repo, actions, firstTime = true)
                    else -> {
                        BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }
                        pendingLineup?.let { l ->
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { pendingLineup = null },
                                title = { androidx.compose.material3.Text("¿Importar el cartel?") },
                                text = { androidx.compose.material3.Text("«${l.festival}»: ${l.acts.size} conciertos en ${l.days.size} días.") },
                                confirmButton = { androidx.compose.material3.TextButton({ repo.fest.setLineup(l); pendingLineup = null; screen = Screen.Lineup }) { androidx.compose.material3.Text("Importar") } },
                                dismissButton = { androidx.compose.material3.TextButton({ pendingLineup = null }) { androidx.compose.material3.Text("Cancelar") } },
                            )
                        }
                        pendingInvite?.let { inv ->
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { pendingInvite = null },
                                title = { androidx.compose.material3.Text("¿Unirte a «${inv.first}»?") },
                                text = { androidx.compose.material3.Text(if (group != null) "Dejarás tu grupo actual («${group!!.name}»)." else "Verás a este grupo y ellos a ti.") },
                                confirmButton = { androidx.compose.material3.TextButton({ join(inv) }) { androidx.compose.material3.Text("Unirme") } },
                                dismissButton = { androidx.compose.material3.TextButton({ pendingInvite = null }) { androidx.compose.material3.Text("Cancelar") } },
                            )
                        }
                        val lightReq by repo.lightRequest.collectAsStateWithLifecycle()
                        lightReq?.takeIf { System.currentTimeMillis() - it.second < 120_000 && screen != Screen.Beacon }?.let { (who, _) ->
                            val name = repo.friends.value.firstOrNull { it.memberId == who }?.name ?: "Tu amigo"
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { repo.lightRequest.value = null },
                                title = { androidx.compose.material3.Text("💡 $name te busca con la cámara") },
                                text = { androidx.compose.material3.Text("Enciende la baliza y levanta el móvil por encima de la cabeza, con la pantalla hacia la gente. Su cámara verá tu destello aunque haya focos y pantallas.") },
                                confirmButton = { androidx.compose.material3.TextButton({ repo.lightRequest.value = null; maxBrightness(); screen = Screen.Beacon }) { androidx.compose.material3.Text("Encender baliza") } },
                                dismissButton = { androidx.compose.material3.TextButton({ repo.lightRequest.value = null }) { androidx.compose.material3.Text("Ahora no") } },
                            )
                        }
                        val idChanged by repo.idChangedNotice.collectAsStateWithLifecycle()
                        if (idChanged) {
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { repo.idChangedNotice.value = false },
                                title = { androidx.compose.material3.Text("Tu número ha cambiado") },
                                text = { androidx.compose.material3.Text(com.faro.app.core.CollisionDetector.NOTICE + " Tu número ahora es el ${repo.memberId}.") },
                                confirmButton = { androidx.compose.material3.TextButton({ repo.idChangedNotice.value = false }) { androidx.compose.material3.Text("Entendido") } },
                            )
                        }
                        val unread by repo.incomingMessage.collectAsStateWithLifecycle()
                        val tabbed = screen in MAIN_TABS
                        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize()) {
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f)) {
                        androidx.compose.runtime.CompositionLocalProvider(LocalBottomBar provides tabbed) {
                        when (val s = screen) {
                            Screen.Home -> HomeScreen(repo, actions)
                            Screen.Group -> GroupScreen(repo, actions, firstTime = false)
                            Screen.Settings -> SettingsScreen(repo, actions)
                            is Screen.FindFriend -> FindScreen(repo, actions, friendId = s.memberId, spotId = null)
                            is Screen.FindSpot -> FindScreen(repo, actions, friendId = null, spotId = s.spotId)
                            Screen.Beacon -> BeaconScreen(onClose = { screen = Screen.Home; normalBrightness() }, onStart = ::maxBrightness)
                            is Screen.LightFind -> LightFinderScreen(repo, actions, s.memberId) { screen = Screen.FindFriend(s.memberId) }
                            Screen.Messages -> MessagesScreen(repo, actions)
                            Screen.Map -> MapScreen(repo, actions)
                            Screen.Guide -> SetupGuideScreen(repo, actions, permsVersion)
                            Screen.Lineup -> LineupScreen(repo, actions)
                            Screen.More -> MoreScreen(repo, actions)
                            Screen.Record -> RecordScreen(repo, actions)
                            Screen.Privacy -> PrivacyScreen { screen = Screen.Settings }
                            Screen.Advisor -> AdvisorScreen(repo, actions)
                            Screen.Safety -> SafetyScreen(repo, actions)
                            Screen.Expenses -> ExpensesScreen(repo, actions)
                            Screen.Summary -> SummaryScreen(repo, actions)
                        }
                        }
                        }
                        if (tabbed) BottomBar(screen, unread != null) { screen = it }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShared(intent)
    }

    /** Texto compartido a Faro (p. ej. el mensaje de invitación desde WhatsApp). */
    @androidx.annotation.VisibleForTesting
    internal fun handleShared(i: Intent?) {
        if (i?.action == FaroService.ACTION_OPEN_BEACON) { repo.lightRequest.value = null; maxBrightness(); screen = Screen.Beacon; return }
        if (i?.action == FaroService.ACTION_OPEN_SOS) {
            screen = Screen.FindFriend(i.getIntExtra("member", 0)); return
        }
        // Archivo de cartel (JSON) compartido o abierto con Faro
        val stream: android.net.Uri? = if (i?.action == Intent.ACTION_VIEW) i.data
        else if (i?.action == Intent.ACTION_SEND) androidx.core.content.IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, android.net.Uri::class.java) else null
        if (stream != null) {
            val txt = runCatching { contentResolver.openInputStream(stream)!!.bufferedReader().readText() }.getOrNull()
            val l = txt?.let { com.faro.app.core.LineupParser.parse(it) }
            if (l == null) toast("Ese archivo no es un cartel de Faro") else pendingLineup = l
            return
        }
        if (i?.action != Intent.ACTION_SEND) return
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val inv = Invite.find(text)
        if (inv == null) toast("Ese texto no contiene una invitación de Faro") else pendingInvite = inv
    }

    private fun join(inv: Pair<String, ByteArray>) {
        repo.joinGroup(inv.first, inv.second)
        pendingInvite = null
        toast("Te has unido a «${inv.first}»")
        ensureService()
        screen = Screen.Home
    }

    private fun pasteInvite() {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val inv = Invite.find(text)
        if (inv == null) toast("Copia primero el mensaje de invitación completo") else pendingInvite = inv
    }

    private fun share(text: String, title: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, title))
    }

    override fun onResume() {
        super.onResume()
        permsVersion++
        ensureService()
    }

    private fun ensureService() {
        if (repo.group.value != null && repo.prefs.onboarded && Permissions.hasLocation(this) && Permissions.hasBluetooth(this)) {
            if (!FaroService.running) FaroService.start(this)
        }
    }

    private fun actions() = UiActions(
        navigate = { screen = it },
        requestCorePermissions = { permLauncher.launch(Permissions.all(this).toTypedArray()) },
        requestAllPermissions = {
            val missing = Permissions.all(this).filterNot { Permissions.granted(this, it) }
            if (missing.isEmpty()) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
            else permLauncher.launch(missing.toTypedArray())
        },
        shareInvite = {
            repo.group.value?.let { g -> share(Invite.shareMessage(g.name, g.key), "Enviar invitación") }
        },
        pasteInvite = ::pasteInvite,
        shareText = ::share,
        requestPermission = { p -> if (!Permissions.granted(this, p)) singlePermLauncher.launch(p) },
        findWithLight = { member ->
            FaroService.start(this, FaroService.ACTION_LIGHT, member)
            screen = Screen.LightFind(member)
        },
        measureSound = { member ->
            pendingSoundMember = member
            if (Permissions.granted(this, android.Manifest.permission.RECORD_AUDIO)) FaroService.start(this, FaroService.ACTION_SOUND, member)
            else micLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
        },
        shareLineup = {
            repo.fest.exportLineupFile()?.let { f ->
                val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
                val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_TEXT, "🎶 Cartel de ${repo.fest.lineup.value?.festival} para Faro: ábrelo con Faro para tener el horario sin conexión.")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, "Compartir cartel"))
            }
        },
        shareLocation = { lat, lon, who ->
            val txt = (if (who == null) "📍 Estoy aquí" else "📍 $who está aquí") +
                ": https://maps.google.com/?q=%.6f,%.6f".format(java.util.Locale.ROOT, lat, lon)
            share(txt, "Compartir ubicación")
        },
        requestSmsPermissions = { smsPermLauncher.launch(Permissions.sms().toTypedArray()) },
        scanQr = {
            scanLauncher.launch(
                ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Escanea el QR de Faro de tu amigo")
                    .setBeepEnabled(false).setOrientationLocked(false),
            )
        },
        finishOnboarding = { repo.prefs.onboarded = true; permsVersion++; ensureService(); screen = Screen.Guide },
        startService = { action -> FaroService.start(this, action) },
        stopService = { FaroService.stop(this) },
        requestBatteryExemption = ::requestBatteryExemption,
        batteryExempt = { getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) },
        openBluetoothSettings = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
        toast = ::toast,
    )

    @SuppressLint("BatteryLife") // Justificado: la app debe seguir oyendo a tu grupo con la pantalla apagada.
    private fun requestBatteryExemption() {
        // En la versión de Play se abre la lista de ajustes (el diálogo directo está restringido)
        if (!com.faro.app.BuildConfig.BATTERY_DIRECT) { runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }; return }
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri()))
        }.onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    private fun maxBrightness() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 1f }
    }

    private fun normalBrightness() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}

class UiActions(
    val navigate: (Screen) -> Unit,
    val requestCorePermissions: () -> Unit,
    val requestAllPermissions: () -> Unit,
    val shareInvite: () -> Unit,
    val pasteInvite: () -> Unit,
    val shareText: (String, String) -> Unit,
    val requestPermission: (String) -> Unit,
    val measureSound: (Int) -> Unit,
    val findWithLight: (Int) -> Unit,
    val shareLineup: () -> Unit,
    val shareLocation: (Double, Double, String?) -> Unit,
    val requestSmsPermissions: () -> Unit,
    val scanQr: () -> Unit,
    val finishOnboarding: () -> Unit,
    val startService: (String?) -> Unit,
    val stopService: () -> Unit,
    val requestBatteryExemption: () -> Unit,
    val batteryExempt: () -> Boolean,
    val openBluetoothSettings: () -> Unit,
    val toast: (String) -> Unit,
)
