package app.annex.wear

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.material.*
import androidx.health.services.client.data.ExerciseType
import app.annex.core.*
import app.annex.wear.ble.BridgeService
import app.annex.wear.data.PairingMaterial
import app.annex.wear.health.WorkoutService
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.launch
import java.time.Instant

class MainActivity : ComponentActivity() {
    private val app get() = application as AnnexApplication
    private var permissionVersion by mutableIntStateOf(0)
    private fun workout(type: String, gps: Boolean, sweat: Boolean) {
        startForegroundService(Intent(this,WorkoutService::class.java).putExtra("type",type)
            .putExtra("routes",gps).putExtra("sweat",sweat))
    }
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionVersion++
        BridgeService.instance?.refreshAlerts()
        app.notice.value = if (it.values.all { granted -> granted }) "Permission granted. Tap the action again." else "Check permissions in Settings."
    }
    private fun permissions(kind: String) {
        val list = permissionList(kind)
        if (list.isNotEmpty()) permissionRequest.launch(list.toTypedArray())
    }
    private fun permissionList(kind: String) = when (kind) {
            "bluetooth" -> if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT,Manifest.permission.BLUETOOTH_ADVERTISE,Manifest.permission.BLUETOOTH_SCAN) else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            "heart" -> listOf(app.health.heartPermission)
            "background" -> if (Build.VERSION.SDK_INT >= 36) listOf("android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND") else if(Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.BODY_SENSORS_BACKGROUND) else emptyList()
            "notifications" -> if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
            "advanced" -> if (Build.VERSION.SDK_INT >= 36) listOf("android.permission.health.READ_OXYGEN_SATURATION","android.permission.health.READ_SKIN_TEMPERATURE","android.permission.health.READ_HEART_RATE","com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA") else listOf(Manifest.permission.BODY_SENSORS)
            else -> listOf(Manifest.permission.ACTIVITY_RECOGNITION)
        }
    private fun runTask(block: suspend () -> Unit) { lifecycleScope.launch { runCatching { block() }.onFailure { app.notice.value = it.message ?: "Operation unavailable" } } }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            MaterialTheme(colors = Colors(primary = Lime, secondary = Sky, background = Color.Black, onBackground = White)) {
                val screen = remember { intent.getStringExtra("screen")?.takeIf { it in setOf("music","health") } ?: "home" }
                var gps by remember { mutableStateOf(false) }
                var sweat by remember { mutableStateOf(false) }
                var activities by remember { mutableStateOf<List<ExerciseType>>(emptyList()) }
                // The QR belongs to a single tap, never to a recyclable list item.
                var pairing by remember { mutableStateOf<PairingMaterial?>(null) }
                val activePairing = pairing
                if (activePairing != null) {
                    PairingScreen(app, activePairing, onBack = { pairing = null }, onConfirm = {
                        startService(Intent(this@MainActivity, BridgeService::class.java)
                            .setAction("confirm").putExtra("pairingId", activePairing.id))
                    })
                    return@MaterialTheme
                }
                val homeScroll = rememberScrollState()
                val routes = remember { mutableStateListOf(screen) }
                val page = routes.last()
                val navigate: (String) -> Unit = { destination -> if (routes.last() != destination) routes.add(destination) }
                val back: () -> Unit = {
                    if (routes.size > 1) routes.removeAt(routes.lastIndex) else routes[0] = "home"
                }
                val connected by app.connection.collectAsStateWithLifecycle()
                val messages by app.inbox.collectAsStateWithLifecycle()
                var messageId by remember { mutableStateOf<Long?>(null) }
                if (page == "home") {
                    Dashboard(connected, messages.size, homeScroll, navigate)
                    return@MaterialTheme
                }
                BackHandler(onBack = back)
                val prefs = remember { getSharedPreferences("annex-settings", MODE_PRIVATE) }
                var revision by remember { mutableIntStateOf(0) }
                DisposableEffect(prefs) {
                    val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
                    prefs.registerOnSharedPreferenceChangeListener(listener)
                    onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
                }
                key(page) {
                    val scroll = rememberLazyListState()
                    val currentNotice by app.notice.collectAsStateWithLifecycle()
                    val initialNotice = remember { currentNotice }
                    val title = when (page) {
                        "notifications" -> "Inbox"
                        "note" -> "Message"
                        "link" -> "Connection"
                        "advanced" -> "Sensors"
                        "capture" -> "Tracking"
                        "unpair" -> "Unpair?"
                        else -> page.replaceFirstChar { it.uppercase() }
                    }
                    val media = if (page == "music") app.media.collectAsStateWithLifecycle().value else null
                    val settings = remember(revision) { prefs.all }
                    val passive = settings["passiveEnabled"] == true
                    val pageWidth = LocalConfiguration.current.screenWidthDp.dp
                    val enabled = remember(revision) { prefs.getStringSet("enabledMetrics",MeasurementValidator.units.keys).orEmpty() }
                    val hasNotice = currentNotice.isNotBlank() && currentNotice != initialNotice &&
                        currentNotice != "Authenticated health transport ready"
                    if (hasNotice) LaunchedEffect(currentNotice) {
                        if (!scroll.isScrollInProgress) scroll.scrollToItem(0)
                    }
                    LazyColumn(
                        state = scroll,
                        modifier = Modifier.fillMaxSize().background(Color.Black).rotary(scroll),
                        contentPadding = PaddingValues(start = pageWidth*.092f, end = pageWidth*.092f, top = pageWidth*.06f, bottom = pageWidth*.23f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        item { Heading(title,back) }
                        if (hasNotice) item { Caption(currentNotice, Mint) }
                        when (page) {
                            "notifications" -> {
                                if (messages.isEmpty()) item {
                                    val status by app.ancsStatus.collectAsStateWithLifecycle()
                                    Panel {
                                        Glyph(Symbol.Bell, Sky, 28.dp)
                                        Text("No messages", fontWeight=FontWeight.SemiBold)
                                        Caption(if (connected == ConnectionState.ready) status else "Connect your iPhone to see alerts.")
                                    }
                                }
                                items(messages.asReversed(),key={ it.uid }) { note ->
                                    MessageCard(note) { messageId = note.uid; navigate("note") }
                                }
                                item { Action("Alert settings",Symbol.Settings,Sky,link=true) { navigate("alerts") } }
                            }
                            "note" -> {
                                val note = messages.firstOrNull { it.uid == messageId }
                                if (note == null) item { Caption("This notification is no longer available.") }
                                else {
                                    item { Section(note.app) }
                                    if (note.title.isNotBlank()) item { Text(note.title, color=White, fontWeight=FontWeight.Bold, textAlign=TextAlign.Center) }
                                    if (note.message.isNotBlank()) item { Text(note.message, fontSize=14.sp, lineHeight=19.sp, color=White) }
                                    note.positive?.let { label -> item { Action(label,Symbol.Check,Mint) { app.notificationProvider?.action(note.uid,true) } } }
                                    note.negative?.let { label -> item { Action(label,Symbol.Close,Coral) { app.notificationProvider?.action(note.uid,false) } } }
                                    item { Action("Dismiss here",Symbol.Close,Sky) { app.notificationProvider?.dismiss(note.uid); back() } }
                                    item { Action("Mute app",Symbol.Bell,Amber,detail=note.app) {
                                        prefs.edit().putStringSet("blockedApps",prefs.getStringSet("blockedApps",emptySet()).orEmpty() + note.appId).apply()
                                        app.inbox.value.filter { it.appId == note.appId }.forEach { app.notificationProvider?.dismiss(it.uid) }
                                        back()
                                    } }
                                }
                            }
                            "music" -> if (media != null) {
                                item { Player(media) { id -> app.mediaProvider?.command(id) } }
                                if (media.stale) item {
                                    val status by app.amsStatus.collectAsStateWithLifecycle()
                                    Caption(if (connected == ConnectionState.ready) status else "Connect your iPhone for music controls.")
                                }
                            }
                            "health" -> {
                                item {
                                    val count by remember(app) { app.db.dao().pendingCount() }.collectAsStateWithLifecycle(0)
                                    val daily by produceState<Measurement?>(null,app) {
                                        value = withContext(Dispatchers.IO) {
                                            app.db.dao().latestMetric("steps_daily")?.let { WireJson.decodeFromString<Measurement>(it.json) }
                                        }
                                    }
                                    val today = daily?.takeIf { Instant.parse(it.endUtc).atZone(java.time.ZoneId.systemDefault()).toLocalDate() == java.time.LocalDate.now() }
                                    Panel {
                                        Glyph(Symbol.Pulse,Coral,24.dp)
                                        Text(today?.value?.let { "${it.toLong()} steps" } ?: if (passive) "Tracking on" else "Tracking off",
                                            color=White,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                                        Caption(if (count > 0) "$count pending sync" else if (today != null) "Today · ${timeLabel(today.endUtc)}" else "No pending readings")
                                    }
                                }
                                item { Action(if (passive) "Stop tracking" else "Start tracking", if (passive) Symbol.Stop else Symbol.Play,
                                    if (passive) Amber else Lime, primary=!passive) {
                                    if (!passive && !app.health.granted(Manifest.permission.ACTIVITY_RECOGNITION)) permissions("activity")
                                    else runTask {
                                        if (passive) { app.health.stop(); app.notice.value = "Tracking off. History saved." }
                                        else app.health.start()
                                    }
                                } }
                                item { Action("Heart rate",Symbol.Heart,Coral,detail="Measure now") {
                                    if (!app.health.granted(app.health.heartPermission)) permissions("heart")
                                    else runTask { app.health.measureHeartRate() }
                                } }
                                item { Action("Tracking options",Symbol.Settings,Sky,link=true) { navigate("capture") } }
                                item { Section("Recent readings") }
                                item {
                                    val recent by remember(app) {
                                        app.db.dao().recent().map { rows ->
                                            rows.map { row -> WireJson.decodeFromString<Measurement>(row.json) }
                                        }.flowOn(Dispatchers.Default)
                                    }.collectAsStateWithLifecycle(emptyList())
                                    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                        if (recent.isEmpty()) Caption("Your first reading will appear here.")
                                        recent.forEach { r ->
                                            Panel {
                                                Text(r.metric.replace('_',' ').replaceFirstChar { it.uppercase() },color=White,fontSize=14.sp)
                                                Caption("${r.value ?: "Record"} ${r.unit} · ${timeLabel(r.endUtc)}")
                                            }
                                        }
                                    }
                                }
                                item {
                                    val summary by app.phoneSummary.collectAsStateWithLifecycle()
                                    summary?.let { phone -> Panel {
                                        Text("Apple Health",color=Sky)
                                        phone.values.forEach { Caption("${it.metric} · ${it.value} ${it.unit}\n${it.providerLabel} · ${timeLabel(it.observedAtUtc)}") }
                                        if (phone.values.isEmpty()) Caption("No readings available")
                                    } }
                                }
                                item { Action("Check sensors",Symbol.Sync,Mint) { runTask { app.health.census(); app.notice.value = "Sensor support updated." } } }
                            }
                            "link" -> {
                                item { Panel {
                                    Glyph(Symbol.Phone, if (connected==ConnectionState.ready) Mint else Amber,25.dp)
                                    Text(connected.title, color=White, fontWeight=FontWeight.SemiBold, fontSize=16.sp)
                                    when (connected) {
                                        ConnectionState.ready -> {
                                            val model by app.phoneModel.collectAsStateWithLifecycle()
                                            Caption(model)
                                        }
                                        ConnectionState.idle -> Caption("Start the bridge to connect.")
                                        ConnectionState.discovering -> Caption("Tap Connect on your iPhone.")
                                        ConnectionState.bluetooth_off -> Caption("Turn on Bluetooth.")
                                        else -> if (!hasNotice) Caption(currentNotice)
                                    }
                                } }
                                if (connected != ConnectionState.ready) {
                                    item { Action("Start bridge",Symbol.Link,primary=true) {
                                        if (permissionList("bluetooth").any { !app.health.granted(it) }) permissions("bluetooth")
                                        else startBridge()
                                    } }
                                    item { Action("Pair iPhone",Symbol.Scan,Sky,detail="New pairing") {
                                        if (BridgeService.instance == null) app.notice.value = "Tap Start bridge first."
                                        else pairing = app.peers.begin()
                                    } }
                                }
                                if (connected != ConnectionState.idle) item {
                                    Action("Stop bridge",Symbol.Stop,Amber) { stopBridge() }
                                }
                                item { Action("Permissions",Symbol.Shield,Sky,link=true) { navigate("permissions") } }
                                item { Action("Unpair",Symbol.Close,Coral,link=true) { navigate("unpair") } }
                            }
                            "unpair" -> {
                                item { Caption("Remove trust for this iPhone? Your watch history stays on this device.") }
                                item { Action("Keep paired",Symbol.Back,Mint) { back() } }
                                item { Action("Unpair",Symbol.Close,Coral,primary=true) {
                                    stopBridge()
                                    runTask {
                                        withContext(Dispatchers.IO) { app.peers.revoke() }
                                        app.notice.value = "Unpaired. History saved."
                                        back()
                                    }
                                } }
                            }
                            "workout" -> {
                                item { val state by app.workouts.state.collectAsStateWithLifecycle(); Caption(state,Lime) }
                                item { Action("Start walk",Symbol.Run,Lime,primary=true) { workout("walking",gps,false) } }
                                item { Action("Start run",Symbol.Run,Mint) { workout("running",gps,sweat) } }
                                item { Action("Activities",Symbol.Grid,Sky,link=true) { runTask { activities = app.workouts.supportedActivities(); navigate("activities") } } }
                                item { Action("GPS route", Symbol.Pin, Sky, selected=gps) {
                                    gps = !gps
                                    if (gps) permissionRequest.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION))
                                } }
                                if (BuildConfig.FLAVOR=="samsung") item { Action("Sweat estimate",Symbol.Pulse,Coral,detail="Running only",selected=sweat) {
                                    sweat = !sweat
                                    app.notice.value = "Requires a current profile and Samsung sensor support."
                                } }
                                item { Section("During a workout") }
                                item { Action("Pause",Symbol.Pause,Amber) { runTask { app.workouts.pause() } } }
                                item { Action("Resume",Symbol.Play,Mint) { runTask { app.workouts.resume() } } }
                                item { Action("End workout",Symbol.Stop,Coral) { runTask { app.workouts.end() } } }
                                item { Action("Recover",Symbol.Sync,Sky,detail="Interrupted workout") { startForegroundService(Intent(this@MainActivity,WorkoutService::class.java).setAction("reconnect").putExtra("routes",gps)) } }
                            }
                            "activities" -> {
                                if (activities.isEmpty()) item { Caption("No additional activities reported.") }
                                for (type in activities) item {
                                    Action(type.name.lowercase().replace('_',' ').replaceFirstChar { it.uppercase() },Symbol.Run) {
                                        startForegroundService(Intent(this@MainActivity,WorkoutService::class.java).putExtra("typeId",type.id).putExtra("routes",gps))
                                        back()
                                    }
                                }
                            }
                            "advanced" -> if (app.advanced is app.annex.wear.health.UnavailableAdvancedSensors) {
                                item { Panel {
                                    Glyph(Symbol.Pulse,Coral,26.dp)
                                    Text("Standard sensors",color=White,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
                                    Caption("This build supports Health Services. Samsung advanced sensors need the separate SDK.")
                                } }
                                item { Action("Open Health",Symbol.Heart,Coral,link=true) { navigate("health") } }
                            } else {
                                item { Action("Advanced sensor permissions") { permissions("advanced") } }
                                item { Action("Check Samsung capabilities") { runTask {
                                    app.sensorSessions.acquire("advanced_census")
                                    try { val statuses = app.advanced.census(); app.capabilities.record(statuses); app.notice.value = statuses.joinToString("\n") { "${it.featureId}: ${it.state}" } }
                                    finally { app.sensorSessions.release("advanced_census") }
                                } } }
                                item { val profile by app.biaProfile.collectAsStateWithLifecycle(); Text(profile?.let { "BIA inputs: ${it.heightCm} cm · ${it.weightKg} kg · age ${it.age} · Samsung sex code ${it.sexCode}\nExpires 15 minutes after entry; discarded on disconnect." } ?: "BIA needs your explicitly entered profile from iPhone Settings.",style = MaterialTheme.typography.caption2) }
                                item { Text("For BIA, follow Samsung's measurement guide: wear the watch firmly, keep arms apart, and touch the upper and lower electrode keys with the middle and ring fingers until completion.",style = MaterialTheme.typography.caption2) }
                                item { Text("Raw recordings: explicit 30-second foreground sessions, 25 MiB separate budget, no clinical interpretation or Apple ECG export. ECG needs electrode contact per Samsung's guide.",style = MaterialTheme.typography.caption2) }
                                for ((tracker,label) in listOf("SPO2_ON_DEMAND" to "Measure SpO₂","SKIN_TEMPERATURE_ON_DEMAND" to "Measure temperature","HEART_RATE_CONTINUOUS" to "HR / IBI · 30 seconds","BIA_ON_DEMAND" to "Use these inputs · measure BIA","PPG_CONTINUOUS" to "Record raw PPG channels · 30 s","ACCELEROMETER_CONTINUOUS" to "Record raw acceleration · 30 s","ECG_ON_DEMAND" to "Record raw ECG · 30 s")) item { Action(label) { runTask {
                                    app.workouts.requireNoExercise()
                                    if(tracker in setOf("PPG_CONTINUOUS","ACCELEROMETER_CONTINUOUS","ECG_ON_DEMAND")) app.budget.ensureRawCapacity(8192)
                                    if(tracker == "BIA_ON_DEMAND") { val profile = app.biaProfile.value ?: error("Send current BIA inputs from iPhone Settings"); profile.validate(); app.advanced.profile(profile) }
                                    app.sensorSessions.acquire("advanced")
                                    var saved = 0
                                    try { app.advanced.measure(tracker) { record -> app.save(record,"samsung:${record.recordId}"); saved++ } } finally { app.sensorSessions.release("advanced") }
                                    app.notice.value = if(saved > 0) "$saved genuine records saved locally. Sync and Apple Health status are separate." else "No valid readings captured. Check sensor contact, permissions and SDK status."
                                } } }
                            }
                            "settings" -> {
                                item { Action("Permissions",Symbol.Shield,Mint,link=true) { navigate("permissions") } }
                                item { Action("Tracking",Symbol.Pulse,Coral,link=true) { navigate("capture") } }
                                item { Action("Alerts",Symbol.Bell,Sky,link=true) { navigate("alerts") } }
                                item { Action("Storage",Symbol.Storage,Violet,link=true) { navigate("storage") } }
                                item { Action("Connection",Symbol.Link,Lime,link=true) { navigate("link") } }
                                item { Action("About",Symbol.Info,Muted,link=true) { navigate("about") } }
                            }
                            "alerts" -> {
                                val quiet = settings["quietEnabled"] == true
                                item { Action("Watch alerts",Symbol.Bell,Sky,link=true) { permissions("notifications") } }
                                item { Action("Quiet hours",Symbol.Clock,Violet,detail="22:00 – 07:00", selected=quiet) {
                                    prefs.edit().putBoolean("quietEnabled",!quiet).apply()
                                } }
                                item { Action("Unmute all",Symbol.Sound,Mint,detail="${prefs.getStringSet("blockedApps",emptySet()).orEmpty().size} muted apps") {
                                    prefs.edit().remove("blockedApps").apply()
                                    app.notice.value = "All apps unmuted."
                                } }
                            }
                            "permissions" -> {
                                val options = listOf("bluetooth" to "Bluetooth","activity" to "Activity","notifications" to "Notifications","heart" to "Heart rate","background" to "Background health")
                                for ((kind,label) in options) item {
                                    val granted = remember(permissionVersion,kind) { permissionList(kind).all { app.checkSelfPermission(it)==android.content.pm.PackageManager.PERMISSION_GRANTED } }
                                    Action(label,if (granted) Symbol.Check else Symbol.Plus,if (granted) Mint else Sky,
                                        detail=if (granted) "Allowed" else "Request access") {
                                        if (granted) runCatching {
                                            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:$packageName")))
                                        }.onFailure { app.notice.value = "Open Apps in watch settings to manage access." }
                                        else permissions(kind)
                                    }
                                }
                            }
                            "capture" -> {
                                item { Caption("Choose what to track during passive capture.") }
                                for ((metric,label) in listOf("steps" to "Steps","distance" to "Distance","floors" to "Floors","heart_rate" to "Heart rate","calories_daily_total" to "Daily calories")) item {
                                    val family = if (metric in setOf("steps","distance","floors")) setOf(metric,"${metric}_daily") else setOf(metric)
                                    val on = family.any { it in enabled }
                                    Action(label,selected=on) {
                                        prefs.edit().putStringSet("enabledMetrics",if (on) enabled - family else enabled + family).apply()
                                        if (passive) runTask { app.health.start() }
                                    }
                                }
                                item { Action("Permissions",Symbol.Shield,Sky,link=true) { navigate("permissions") } }
                            }
                            "storage" -> {
                                item { Caption("Tap to change a limit. Pending readings are kept until synced.") }
                                for ((name,label,values) in listOf(Triple("retentionDays","Keep history",listOf(7,30,90)),
                                    Triple("budgetMiB","Watch storage",listOf(50,100,200)),
                                    Triple("rawBudgetMiB","Raw data",listOf(10,25,50)))) item {
                                    val value = settings[name] as? Int ?: values[1]
                                    val unit = if (name=="retentionDays") "days" else "MiB"
                                    Action(label,Symbol.Storage,Violet,detail="$value $unit") {
                                        prefs.edit().putInt(name,values[(values.indexOf(value)+1)%values.size]).apply()
                                    }
                                }
                                item { Action("Resend history",Symbol.Sync,Sky) { runTask {
                                    app.db.dao().replayRetained()
                                    app.onOutboxChanged?.invoke()
                                    app.notice.value = "History queued for sync."
                                } } }
                            }
                            "about" -> {
                                item { Panel {
                                    Image(androidx.compose.ui.res.painterResource(R.drawable.annex_mark),null,Modifier.size(34.dp))
                                    Text("Annex ${BuildConfig.VERSION_NAME}",color=White,fontWeight=FontWeight.Bold)
                                    Caption("${Build.MANUFACTURER} ${Build.MODEL}\nAndroid ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
                                } }
                                item { Caption(Build.DISPLAY) }
                                item { Caption(if (NativeNoise.available) "Security core ready" else "Security core unavailable") }
                            }
                        }
                    }
                }
            }
        }
    }
    private fun startBridge() {
        runCatching { startForegroundService(Intent(this, BridgeService::class.java)) }
            .onFailure { app.notice.value = "Enable Bluetooth permission first" }
    }

    override fun onResume() {
        super.onResume()
        permissionVersion++
        BridgeService.instance?.refreshAlerts()
        val prefs = getSharedPreferences("annex-settings", MODE_PRIVATE)
        if (BridgeService.instance == null &&
            prefs.getBoolean("bridgeEnabled", prefs.getBoolean("passiveEnabled", false)) &&
            getSharedPreferences("annex-private", MODE_PRIVATE).contains("pairingId")) startBridge()
    }

    private fun stopBridge() {
        getSharedPreferences("annex-settings", MODE_PRIVATE).edit().putBoolean("bridgeEnabled", false).apply()
        stopService(Intent(this, BridgeService::class.java))
    }
    override fun onStop() { app.stopMeasurements(); super.onStop() }
}

private fun timeLabel(utc: String) = Instant.parse(utc).atZone(java.time.ZoneId.systemDefault())
    .format(java.time.format.DateTimeFormatter.ofPattern("MMM d · HH:mm"))

@Composable private fun PairingScreen(
    app: AnnexApplication,
    pairing: PairingMaterial,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    val state by app.connection.collectAsStateWithLifecycle()
    val confirmation by app.confirmationRequested.collectAsStateWithLifecycle()
    var expired by remember(pairing.id) { mutableStateOf(false) }
    var completed by remember(pairing.id) { mutableStateOf(false) }
    val paired = completed || state == ConnectionState.ready
    LaunchedEffect(state) {
        if (state == ConnectionState.ready) completed = true
    }
    BackHandler(onBack = onBack)
    DisposableEffect(pairing.id) {
        onDispose { app.peers.clearPending(pairing.id) }
    }
    LaunchedEffect(pairing.id) {
        kotlinx.coroutines.delay(app.peers.remainingMs(pairing.id))
        app.peers.clearPending(pairing.id)
        expired = true
    }
    Column(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        when {
            paired -> { Glyph(Symbol.Check,Lime,34.dp); Text("iPhone paired", color = White) }
            expired -> Text("QR expired. Go back and pair again.", modifier = Modifier.fillMaxWidth(.72f), textAlign = TextAlign.Center)
            confirmation == pairing.id -> {
                Text("Scanned with your iPhone?", modifier = Modifier.fillMaxWidth(.72f), textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
                Chip(onClick = onConfirm, modifier = Modifier.fillMaxWidth(.83f),
                    label = { Text("Confirm this iPhone", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) })
            }
            else -> {
                Text("Scan in Annex", style = MaterialTheme.typography.caption2)
                PairingCode(pairing)
            }
        }
        CompactChip(onClick = onBack, label = { Text(if (paired) "Done" else "Back") })
    }
}

@Composable private fun PairingCode(pairing: PairingMaterial) {
    val bitmap by produceState<Bitmap?>(null, pairing) {
        value = withContext(Dispatchers.Default) {
            val payload = "annex://pair?v=1&id=${pairing.id}&secret=${Base64.encodeToString(pairing.secret,Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)}"
            val matrix = QRCodeWriter().encode(payload,BarcodeFormat.QR_CODE,220,220)
            val pixels = IntArray(220 * 220) { i ->
                if (matrix[i % 220, i / 220]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
            Bitmap.createBitmap(pixels,220,220,Bitmap.Config.ARGB_8888)
        }
    }
    val size = Modifier.fillMaxWidth(.65f).aspectRatio(1f)
    val code = bitmap
    if (code == null) Spacer(size)
    else Image(code.asImageBitmap(),contentDescription = "Private pairing QR",modifier = size)
}
