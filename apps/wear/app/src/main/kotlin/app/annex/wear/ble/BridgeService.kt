package app.annex.wear.ble

import android.app.*
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.content.Context
import androidx.core.content.ContextCompat
import android.content.pm.ServiceInfo
import android.os.*
import androidx.core.app.NotificationCompat
import app.annex.core.*
import app.annex.wear.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import app.annex.wear.data.Checkpoint
import kotlinx.serialization.json.*
import java.util.UUID

class BridgeService : Service() {
    private val app get() = application as AnnexApplication
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serial = Mutex()
    private var server: BluetoothGattServer? = null
    @Volatile private var remote: BluetoothDevice? = null
    @Volatile private var subscribed = false
    @Volatile private var attBytes = 20
    private val packetSizes = java.util.concurrent.ConcurrentHashMap<BluetoothDevice, Int>()
    @Volatile private var generation = 0L
    private class Incoming(val generation: Long, val bytes: ByteArray)
    private val assembler = Reassembler()
    private var auth: PeerAuthenticator? = null
    private var handshaken = false
    private var receivedReady = false
    private var sentReady = false
    private var pendingTrust = false
    private var sessionPairingId: String? = null
    private var profileExpiry: Job? = null
    private var summaryExpiry: Job? = null
    private var tx = 0
    @Volatile private var notifyReceipt: CompletableDeferred<Int>? = null
    private var pendingBatch: PendingBatch? = null
    private var ackTimeout: Job? = null
    private var retryJob: Job? = null
    @Volatile private var accessory: AppleAccessoryClient? = null
    private var accessoryUpdates: Job? = null
    fun refreshAlerts() {
        scope.launch { accessory?.refreshAlerts() }
    }
    private var accessoryRequested = false
    private val receiveFrames = Channel<Incoming>(64)
    private var sessionDeadline: Job? = null
    private val radioChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context?,intent: Intent?) {
            if(intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val radio = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE,BluetoothAdapter.ERROR)
            scope.launch { serial.withLock {
                if(radio == BluetoothAdapter.STATE_OFF || radio == BluetoothAdapter.STATE_TURNING_OFF) {
                    reset(); try { server?.close() } catch (_:SecurityException) { app.notice.value = "Bluetooth permission revoked" }; server = null; app.connection.value = ConnectionState.bluetooth_off
                    app.notice.value = "Bluetooth is off. Local health capture continues."
                } else if(radio == BluetoothAdapter.STATE_ON && server == null) {
                    runCatching { start() }.onFailure { app.connection.value = ConnectionState.needs_user_action; app.notice.value = "Bluetooth restart needs attention: ${it.message}" }
                }
            } }
        }
    }
    private val manager by lazy { getSystemService(BluetoothManager::class.java) }
    private val output = BluetoothGattCharacteristic(OUT, BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ).apply {
        addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
    }
    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(this,radioChanges,IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),ContextCompat.RECEIVER_EXPORTED)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("annex-bridge", "Annex connection", NotificationManager.IMPORTANCE_LOW))
        val pending = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this,"annex-bridge").setSmallIcon(R.drawable.annex_small).setContentTitle("Annex bridge").setContentText("Nearby Bluetooth connection enabled").setContentIntent(pending).setOngoing(true).build()
        try { if (Build.VERSION.SDK_INT >= 34) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(1, notification) }
        catch (_:SecurityException) { app.notice.value = "Bluetooth permission needed"; stopSelf(); return }
        scope.launch {
            for (frame in receiveFrames) serial.withLock {
                if (frame.generation != generation || !subscribed) return@withLock
                runCatching { receive(frame.bytes) }.onFailure {
                    val phase = when {
                        sessionPairingId == null -> "pairing required or expired"
                        !handshaken -> "handshake"
                        !receivedReady -> "phone confirmation"
                        pendingTrust -> "watch confirmation"
                        else -> "record transfer"
                    }
                    trace("Rejected during $phase (${it.javaClass.simpleName})")
                    fail(if (!sentReady) "Pairing interrupted. Scan the watch QR again." else "Sync interrupted. Reconnect on your iPhone.")
                }
            }
        }
        // Coalesce bursts of passive samples. Acknowledgements drain remaining batches.
        // A new session always checks the durable outbox, even after process death.
        val changes = Channel<Unit>(Channel.CONFLATED)
        app.onOutboxChanged = { changes.trySend(Unit) }
        scope.launch {
            for (change in changes) {
                delay(750)
                changes.tryReceive()
                serial.withLock {
                    runCatching { flush() }.onFailure { fail("interrupted_record_reconnect_required") }
                }
            }
        }
        instance = this
        val preferences = getSharedPreferences("annex-settings", MODE_PRIVATE)
        preferences.edit().putBoolean("bridgeEnabled", true).apply()
        if (preferences.getBoolean("passiveEnabled", false)) scope.launch {
            runCatching { app.health.start() }.onFailure { app.notice.value = "Check capture permissions" }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "confirm") scope.launch { serial.withLock {
            val id = intent.getStringExtra("pairingId") ?: return@withLock
            // A delayed or repeated tap must never approve a different session.
            if (!receivedReady || !pendingTrust || sessionPairingId != id) return@withLock
            runCatching {
                app.peers.confirm(id)
                pendingTrust = false
                ready()
                app.confirmationRequested.value = null
            }.onFailure {
                trace("Watch confirmation failed (${it.javaClass.simpleName})")
                fail("Could not confirm. Go back and scan a fresh QR.")
            }
        } }
        else if (server == null) scope.launch { serial.withLock { runCatching { start() }.onFailure { app.connection.value = ConnectionState.needs_user_action; app.notice.value = it.message ?: "Bluetooth bridge unavailable"; stopSelf() } } }
        return START_STICKY
    }
    private fun start() {
        try {
        check(NativeNoise.available) { "Native security core unavailable" }
        if (!manager.adapter.isEnabled) { app.connection.value = ConnectionState.bluetooth_off; return }
        server = manager.openGattServer(this, callbacks)
        check(server != null) { "GATT server unavailable" }
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(INFO, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        service.addCharacteristic(BluetoothGattCharacteristic(IN, BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE))
        service.addCharacteristic(output)
        check(server!!.addService(service))
        app.connection.value = ConnectionState.discovering
        app.notice.value = "Waiting for iPhone. Open Pair on the watch to create trust."
        } catch(e: SecurityException) { app.connection.value = ConnectionState.needs_user_action; app.notice.value = "Bluetooth permission needed"; throw e }
    }
    private val advertising = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) { app.notice.value = "BLE advertising error $errorCode"; app.connection.value = ConnectionState.unsupported }
    }
    private val callbacks = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status != BluetoothGatt.GATT_SUCCESS) { app.notice.value = "GATT service error $status"; return }
            manager.adapter.bluetoothLeAdvertiser?.startAdvertising(AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER).setConnectable(true).setTimeout(0).build(), AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE)).build(), advertising)
        }
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            // Android reports all LE clients, including links held by the OS.
            // Claim a peer only when it subscribes to the Annex characteristic.
            if (newState != BluetoothProfile.STATE_DISCONNECTED) return
            packetSizes.remove(device)
            scope.launch { serial.withLock {
                if (device == remote) {
                    trace("Bluetooth link closed, status=$status")
                    reset()
                }
            } }
        }
        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            val size = (mtu - 3).coerceIn(8, 512)
            packetSizes[device] = size
            if (device == remote) attBytes = size
        }
        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            val bytes = """{"protocolVersion":1,"maxRecordBytes":16384,"security":"Noise_NNpsk0_25519_AESGCM_SHA256"}""".toByteArray()
            if (characteristic.uuid != INFO || offset !in 0..bytes.size) {
                respond(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                return
            }
            scope.launch { serial.withLock {
                // The iPhone reads INFO once at the start of every app session.
                // The OS may retain both the physical link and subscription.
                if (offset == 0 && device == remote && subscribed && auth != null) {
                    trace("Starting a fresh session on an existing subscription")
                    beginSession(device)
                }
                respond(device,requestId,BluetoothGatt.GATT_SUCCESS,offset,bytes.copyOfRange(offset,bytes.size))
            } }
        }
        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            val enable = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            val disable = value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
            scope.launch { serial.withLock {
                val valid = descriptor.uuid == CCCD && descriptor.characteristic.uuid == OUT &&
                    !preparedWrite && offset == 0 && (enable || disable) && (remote == null || remote == device)
                if (valid) {
                    if (disable) {
                        if (remote == device) reset()
                    } else if (!subscribed || auth != null) {
                        beginSession(device)
                    }
                }
                if (responseNeeded) respond(device, requestId, if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, null)
            } }
        }
        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            val session = generation
            val valid = device == remote && subscribed && characteristic.uuid == IN && !preparedWrite && offset == 0 && value.size in 8..512
            val queued = valid && receiveFrames.trySend(Incoming(session, value.copyOf())).isSuccess
            if (responseNeeded) respond(device,requestId,if(queued) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED,0,null)
            if (valid && !queued) scope.launch { serial.withLock { fail("incoming_backpressure_exceeded") } }
        }
        override fun onNotificationSent(device: BluetoothDevice, status: Int) { if (device == remote) notifyReceipt?.complete(status) }
    }
    private fun beginSession(device: BluetoothDevice) {
        reset()
        remote = device
        attBytes = packetSizes[device] ?: 20
        subscribed = true
        app.connection.value = ConnectionState.connecting
        val session = generation
        sessionDeadline = scope.launch {
            delay(120_000)
            serial.withLock {
                if (session == generation && (!receivedReady || !sentReady)) fail("session_deadline_expired")
            }
        }
        trace("Waiting for authenticated session")
    }
    private fun respond(device: BluetoothDevice,requestId: Int,status: Int,offset: Int,bytes: ByteArray?) {
        try { server?.sendResponse(device,requestId,status,offset,bytes) }
        catch (_:SecurityException) { app.notice.value = "Bluetooth permission revoked"; app.connection.value = ConnectionState.needs_user_action }
    }
    private suspend fun receive(frame: ByteArray) {
        val (number, body) = assembler.push(frame, SystemClock.elapsedRealtime()) ?: return
        if (!handshaken) {
            val material = app.peers.candidate() ?: error("Pairing required")
            pendingTrust = material.requiresConfirmation; sessionPairingId = material.id
            app.connection.value = ConnectionState.authenticating
            try { auth = PeerAuthenticator(false, material.secret, material.id) } finally { material.secret.fill(0) }
            auth!!.readHandshake(body)
            sendRecord(0, auth!!.writeHandshake()); handshaken = true
            if (!pendingTrust) ready()
            return
        }
        val message = WireJson.parseToJsonElement(auth!!.open(number, body).toString(Charsets.UTF_8)).jsonObject
        when (message["type"]?.jsonPrimitive?.content) {
            "SESSION_READY" -> {
                check(!receivedReady)
                val payload = message.getValue("payload").jsonObject
                app.phoneModel.value = phoneLabel((payload["name"] as? JsonPrimitive)?.contentOrNull)
                val request = payload["accessoryServices"]
                accessoryRequested = request == null || request.jsonPrimitive.booleanOrNull == true
                receivedReady = true
                if (pendingTrust) {
                    val id = checkNotNull(sessionPairingId)
                    check(app.peers.isPending(id))
                    trace("Awaiting watch confirmation")
                    app.confirmationRequested.value = id
                    app.notice.value = "Confirm the iPhone on the watch to finish pairing"
                }
                else { sessionReady() }
            }
            "DURABLE_ACK" -> {
                check(sentReady && receivedReady)
                val items = WireJson.decodeFromJsonElement<List<AckItem>>(message.getValue("payload").jsonObject.getValue("items"))
                if (pendingBatch?.matches(items) != true) return
                app.outbox.acknowledge(items)
                trace("Health receipt stored=${items.all { it.status == "stored" || it.status == "already_stored" }}")
                ackTimeout?.cancel()
                pendingBatch = null
                flush()
            }
            "RESUME_QUERY" -> { reportCapabilities(); flush() }
            "SETTINGS_PATCH" -> {
                check(sentReady && receivedReady && !pendingTrust)
                val patch = WireJson.decodeFromJsonElement<SettingsPatch>(message.getValue("payload")); patch.validate()
                val settings = app.getSharedPreferences("annex-settings",0)
                val edit = settings.edit()
                patch.retentionDays?.let { edit.putInt("retentionDays",it) }
                patch.budgetMiB?.let { edit.putInt("budgetMiB",it) }
                patch.quietEnabled?.let { edit.putBoolean("quietEnabled",it) }
                patch.enabledMetrics?.let { edit.putStringSet("enabledMetrics",it.toSet()) }
                check(edit.commit()) { "Settings persistence failed" }
                var status = "applied"
                if (patch.enabledMetrics != null && settings.getBoolean("passiveEnabled",false)) {
                    runCatching { app.health.start() }.onFailure {
                        app.health.stop(); status = "applied_capture_paused"
                        app.notice.value = "Capture settings saved; enable permissions and restart capture on the watch"
                    }
                }
                send("SETTINGS_PATCH",buildJsonObject { put("requestId",patch.requestId); put("status",status) })
            }
            "EXPORT_STATUS" -> {
                val items = WireJson.decodeFromJsonElement<List<ExportStatusItem>>(message.getValue("payload").jsonObject.getValue("items"))
                check(items.size <= 100)
                for(item in items) {
                    item.validate(app.peers.deviceId)
                    val row = app.db.dao().measurement(item.sourceDeviceId,item.recordId) ?: continue
                    if(row.revision == item.revision) app.db.dao().checkpoint(Checkpoint("export:${item.recordId}",WireJson.encodeToString(ExportStatusItem.serializer(),item)))
                }
            }
            "CLOCK_ESTIMATE" -> {
                val payload = message.getValue("payload").jsonObject
                val utc = payload.getValue("phoneUtc").jsonPrimitive.content
                java.time.Instant.parse(utc)
                trace("Authenticated clock message received")
                // Informational only: do not change system time or silently rewrite captured timestamps.
                app.db.dao().checkpoint(Checkpoint("phone-clock-observation",buildJsonObject {
                    put("phoneUtc",utc); put("watchObservedUtc",java.time.Instant.now().toString()); put("roundTripBound","unknown")
                }.toString()))
            }
            "PROFILE_SUMMARY" -> {
                val payload = message.getValue("payload").jsonObject
                when(payload["kind"]?.jsonPrimitive?.content) {
                "revoke_bia_profile" -> { app.biaProfile.value = null; profileExpiry?.cancel() }
                "revoke_health_summary" -> { app.phoneSummary.value = null; summaryExpiry?.cancel() }
                "apple_health_summary" -> {
                    val summary = WireJson.decodeFromJsonElement<PhoneHealthSummary>(payload); summary.validate()
                    app.phoneSummary.value = summary
                    summaryExpiry?.cancel(); summaryExpiry = scope.launch { delay(1800000); app.phoneSummary.value = null }
                }
                "bia_profile" -> {
                    val profile = WireJson.decodeFromJsonElement<BiaProfile>(payload); profile.validate()
                    app.biaProfile.value = profile
                    profileExpiry?.cancel(); profileExpiry = scope.launch { delay(900000); app.biaProfile.value = null }
                    app.notice.value = "BIA inputs received. Review them and explicitly start measurement on the watch within 15 minutes."
                }
                else -> error("Unknown profile summary")
                }
            }
            "ERROR" -> app.notice.value = "Peer reported a sync error"
        }
    }
    private suspend fun reportCapabilities() {
        val rows = app.capabilities.snapshots.first()
        for (chunk in rows.chunked(10)) send("CAPABILITIES",buildJsonObject {
            put("deviceId",app.peers.deviceId); put("model",Build.MODEL); put("osBuild",Build.DISPLAY)
            put("features",JsonArray(chunk.map { WireJson.parseToJsonElement(it.json) }))
        })
    }
    private suspend fun ready() {
        if (sentReady) return
        send("SESSION_READY", buildJsonObject { put("deviceId", app.peers.deviceId); put("name", watchLabel(Build.MODEL)) })
        sentReady = true
        trace(if (receivedReady) "Pairing complete" else "Resuming existing pairing")
        if (receivedReady) sessionReady()
    }

    private suspend fun sessionReady() {
        check(receivedReady && sentReady && !pendingTrust)
        app.connection.value = ConnectionState.ready
        app.notice.value = "Authenticated health transport ready"
        sessionDeadline?.cancel()
        // Reverse service discovery shares the same physical link. Start it only
        // for an authenticated phone and once per session, including reconnects.
        trace("Authenticated link ready, accessory requested=$accessoryRequested")
        if (accessoryRequested) {
            runCatching {
                val client = AppleAccessoryClient(app, checkNotNull(remote))
                accessory = client
                val session = generation
                accessoryUpdates = scope.launch {
                    client.status.collect { status ->
                        serial.withLock {
                            if (generation != session || accessory !== client || !sentReady || !receivedReady) return@withLock
                            try {
                                send("CAPABILITIES", buildJsonObject {
                                    put("deviceId", app.peers.deviceId)
                                    put("model", Build.MODEL)
                                    put("osBuild", Build.DISPLAY)
                                    put("features", JsonArray(emptyList()))
                                    put("accessory", status.asJson())
                                })
                                trace("Reported notifications=${status.notifications.wire}, music=${status.music.wire}, alerts=${status.alertsEnabled}")
                            } catch (e: CancellationException) {
                                if (isActive) fail("Accessory status transfer interrupted")
                                throw e
                            } catch (_: Exception) {
                                // A partially sent encrypted record needs a new transport session.
                                fail("Accessory status transfer interrupted")
                            }
                        }
                    }
                }
                client.connect()
            }.onFailure {
                trace("Accessory client unavailable")
                app.ancsStatus.value = "Notification service unavailable"
                app.amsStatus.value = "Music service unavailable"
            }
        } else {
            app.ancsStatus.value = "Paused for sync only. Change this on iPhone in Connect."
            app.amsStatus.value = app.ancsStatus.value
        }
        flush()
    }
    private suspend fun send(type: String, payload: JsonObject) {
        val message = buildJsonObject { put("type",type); put("payload",payload) }.toString().toByteArray(Charsets.UTF_8)
        sendRecord(tx++ and 65535, auth!!.seal(message))
    }
    @Suppress("DEPRECATION")
    private suspend fun sendRecord(number: Int, bytes: ByteArray) {
        try {
        val device = remote ?: error("Disconnected")
        for (fragment in Framing.split(number,bytes,attBytes)) {
            val receipt = CompletableDeferred<Int>(); notifyReceipt = receipt
            val started = if (Build.VERSION.SDK_INT >= 33) server!!.notifyCharacteristicChanged(device, output, false, fragment) == BluetoothStatusCodes.SUCCESS else {
                output.value = fragment
                server!!.notifyCharacteristicChanged(device, output, false)
            }
            check(started) { "GATT backpressure" }
            check(withTimeout(10000) { receipt.await() } == BluetoothGatt.GATT_SUCCESS)
            notifyReceipt = null
        }
        } catch(e: SecurityException) { app.notice.value = "Bluetooth permission revoked"; throw e }
    }
    private suspend fun flush() {
        if (!sentReady || !receivedReady || pendingBatch != null || pendingTrust) return
        val batch = app.outbox.selectBatch()
        if (batch.isEmpty()) {
            app.db.dao().nextRetry()?.let { at ->
                retryJob?.cancel(); retryJob = scope.launch { delay((at-System.currentTimeMillis()).coerceAtLeast(1000)); serial.withLock { runCatching { flush() }.onFailure { fail("retry_failed") } } }
            }
            return
        }
        trace("Sending pending health batch")
        val sent = PendingBatch(batch)
        pendingBatch = sent
        send("HEALTH_BATCH", buildJsonObject { put("records",batch) })
        ackTimeout = scope.launch {
            delay(30000)
            serial.withLock { if (pendingBatch === sent) fail("durable_ack_timeout_reconnect_required") }
        }
    }
    // No exception messages, peer identifiers or payloads in diagnostics.
    private fun trace(event: String) {
        if (BuildConfig.BUILD_TYPE == "debug") android.util.Log.d("AnnexBridge", event)
    }
    private fun fail(reason: String) { app.notice.value = reason; try { remote?.let { server?.cancelConnection(it) } } catch (_:SecurityException) { app.notice.value = "Bluetooth permission revoked" }; reset(); app.connection.value = ConnectionState.needs_user_action }
    private fun reset() {
        subscribed = false
        generation++
        app.phoneModel.value = "iPhone"
        auth?.close(); auth = null; handshaken = false; receivedReady = false; sentReady = false; pendingTrust = false; sessionPairingId = null; tx = 0; pendingBatch = null; app.biaProfile.value = null; app.phoneSummary.value = null
        profileExpiry?.cancel(); summaryExpiry?.cancel()
        accessoryRequested = false
        accessoryUpdates?.cancel()
        accessoryUpdates = null
        assembler.reset(); attBytes = 20; remote = null; ackTimeout?.cancel(); retryJob?.cancel(); accessory?.close(); accessory = null
        notifyReceipt?.cancel(); notifyReceipt = null; app.confirmationRequested.value = null; app.connection.value = ConnectionState.discovering
        sessionDeadline?.cancel(); while(receiveFrames.tryReceive().isSuccess) { /* Retire connection-scoped frames. */ }
    }
    override fun onDestroy() {
        val attention = app.connection.value == ConnectionState.needs_user_action
        reset(); app.onOutboxChanged = null
        unregisterReceiver(radioChanges)
        try { manager.adapter.bluetoothLeAdvertiser?.stopAdvertising(advertising) } catch (_:SecurityException) { app.notice.value = "Bluetooth permission revoked" }
        try { server?.close() } catch (_:SecurityException) { app.notice.value = "Bluetooth permission revoked" }; server = null
        scope.cancel(); instance = null; app.connection.value = if(attention) ConnectionState.needs_user_action else ConnectionState.idle; super.onDestroy()
    }
    companion object {
        var instance: BridgeService? = null; private set
        val SERVICE: UUID = UUID.fromString("b8611250-152b-4ddd-a37f-a7dcd5006f01")
        val INFO: UUID = UUID.fromString("b8611251-152b-4ddd-a37f-a7dcd5006f01")
        val IN: UUID = UUID.fromString("b8611252-152b-4ddd-a37f-a7dcd5006f01")
        val OUT: UUID = UUID.fromString("b8611253-152b-4ddd-a37f-a7dcd5006f01")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
