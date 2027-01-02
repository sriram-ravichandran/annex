package app.annex.wear.ble

import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.*
import android.os.Build
import androidx.core.app.NotificationCompat
import app.annex.core.*
import app.annex.wear.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Hardware experiment: consume iOS system services from the incoming central's BluetoothDevice. */
class AppleAccessoryClient(private val app: AnnexApplication, private val device: BluetoothDevice) : NotificationProvider, MediaProvider {
    private class MissingNotification : Exception()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var gatt: BluetoothGatt? = null
    private val refresh = ServiceRefresh()
    private val queue = GattOperationQueue(scope) { suspendAccessory("GATT operation failed") }
    private val events = ConcurrentHashMap<Long, Pair<NotificationEvent, Long>>()
    private val tokens = AtomicLong()
    private val shownIds = ConcurrentHashMap.newKeySet<Int>()
    private val dismissed = ConcurrentHashMap.newKeySet<Long>()
    private val requests = Channel<Pair<NotificationEvent, Long>>(64)
    @Volatile private var parser: AncsAttributeParser? = null
    @Volatile private var response: CompletableDeferred<NotificationAttributes>? = null
    @Volatile private var appResponse: CompletableDeferred<String>? = null
    private var appBytes = java.io.ByteArrayOutputStream()
    private val labels = ConcurrentHashMap<String,String>()
    private val extendedRead = Mutex()
    @Volatile private var active = false
    private val nm = app.getSystemService(NotificationManager::class.java)
    internal val status = MutableStateFlow(AccessoryStatus(alertsEnabled = false))
    internal fun refreshAlerts() {
        val channel = nm.getNotificationChannel("annex-iphone")
        val allowed = nm.areNotificationsEnabled() && channel != null && channel.importance != NotificationManager.IMPORTANCE_NONE
        status.update { it.copy(alertsEnabled = allowed) }
    }
    private fun unavailable() {
        status.update { it.copy(notifications = ServiceState.Unavailable, music = ServiceState.Unavailable) }
    }
    init {
        nm.createNotificationChannel(NotificationChannel("annex-iphone", "iPhone notifications", NotificationManager.IMPORTANCE_DEFAULT))
        refreshAlerts()
        scope.launch {
            refresh.collect {
                val g = gatt ?: return@collect
                if (!active) return@collect
                try {
                    val result = queue.execute {
                        try { g.discoverServices() } catch (_: SecurityException) {
                            app.notice.value = "Bluetooth permission needed"
                            false
                        }
                    }
                    check(result.status == BluetoothGatt.GATT_SUCCESS)
                    if (active && gatt === g) subscribeToServices(g)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    unavailable()
                    app.ancsStatus.value = "Service discovery failed. Retry from the iPhone."
                    app.amsStatus.value = "Unavailable in this session"
                }
            }
        }
        scope.launch {
            for ((event, token) in requests) {
                try {
                    if (events[event.uid]?.second != token) continue
                    val (request, attributes) = ancsRequest(event)
                    val reply = CompletableDeferred<NotificationAttributes>(); parser = AncsAttributeParser(event.uid, attributes); response = reply
                    try {
                        write(ANCS, CONTROL, request)
                    } catch (_: MissingNotification) {
                        // iOS may remove a notification while its details are queued.
                        // ANCS returns no Data Source reply for a rejected command.
                        parser = null
                        response = null
                        if (events[event.uid]?.second == token) retire(event.uid)
                        continue
                    }
                    val result = withTimeout(10000) { reply.await() }; response = null; parser = null
                    val identifier = result.attributes[0].orEmpty()
                    val label = labels[identifier] ?: runCatching { appLabel(identifier) }.getOrDefault(identifier).also { labels[identifier] = it }
                    if (events[event.uid]?.second == token) present(event,result,label,identifier)
                } catch (e: Exception) {
                    if (!isActive) break
                    parser = null
                    response = null
                    appResponse = null
                    app.ancsStatus.value = "Notification details unavailable"
                    status.update { it.copy(notifications = ServiceState.Interrupted) }
                    requests.close()
                    trace("ANCS attribute request failed")
                    // Do not associate late attribute responses with a different request.
                    break
                }
            }
        }
    }
    fun connect() {
        try {
            app.notificationProvider = this
            app.mediaProvider = this
            gatt = device.connectGatt(app,false,callback,BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) { unavailable(); close() }
        }
        catch (_: SecurityException) { unavailable(); app.ancsStatus.value = "Bluetooth permission needed"; close() }
    }
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                active = true
                refresh.request()
            } else if (scope.isActive) { unavailable(); app.ancsStatus.value = "Reverse GATT connection error $status"; app.amsStatus.value = "Unavailable in this session"; close() }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            queue.completed(status)
        }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) { queue.completed(status) }
        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) { queue.completed(status) }
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) { queue.completed(status,value) }
        @Suppress("DEPRECATION") @Deprecated("Legacy callback") override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) { if (Build.VERSION.SDK_INT < 33) queue.completed(status,characteristic.value ?: byteArrayOf()) }
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) { changed(characteristic.uuid,value) }
        @Suppress("DEPRECATION") @Deprecated("Legacy callback") override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) { if (Build.VERSION.SDK_INT < 33) changed(characteristic.uuid,characteristic.value ?: byteArrayOf()) }
        override fun onServiceChanged(gatt: BluetoothGatt) {
            if (active && gatt === this@AppleAccessoryClient.gatt) refresh.request()
        }
    }
    private suspend fun subscribeToServices(g: BluetoothGatt) {
        // Android 12+ delivers service changes via onServiceChanged.
        if (Build.VERSION.SDK_INT < 31) subscribe(GENERIC, CHANGED)
        try {
            if (g.getService(ANCS) != null) {
                subscribe(ANCS, DATA)
                subscribe(ANCS, SOURCE)
                trace("Notification subscriptions active")
                status.update { it.copy(notifications = if (it.notifications == ServiceState.Interrupted) it.notifications else it.notifications.subscribed()) }
                if (status.value.notifications == ServiceState.Subscribed) app.ancsStatus.value = "Subscribed · waiting for a notification"
            } else {
                status.update { it.copy(notifications = ServiceState.Unavailable) }
                app.ancsStatus.value = "ANCS not discovered. Check notification sharing on iPhone."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status.update { it.copy(notifications = ServiceState.Unavailable) }
            app.ancsStatus.value = "Notification subscription failed"
        }
        try {
            if (g.getService(AMS) != null) {
                subscribe(AMS, COMMAND)
                subscribe(AMS, UPDATE)
                write(AMS, UPDATE, byteArrayOf(0,0,1,2))
                write(AMS, UPDATE, byteArrayOf(2,0,2))
                trace("Media subscriptions active")
                status.update { it.copy(music = it.music.subscribed()) }
                if (status.value.music == ServiceState.Subscribed) app.amsStatus.value = "Subscribed · waiting for player state"
            } else {
                status.update { it.copy(music = ServiceState.Unavailable) }
                app.amsStatus.value = "AMS not discovered on this link"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status.update { it.copy(music = ServiceState.Unavailable) }
            app.amsStatus.value = "Media subscription failed"
        }
        trace("Accessory discovery finished (ANCS present=${g.getService(ANCS) != null}, AMS present=${g.getService(AMS) != null})")
    }
    @Suppress("DEPRECATION")
    private suspend fun subscribe(service: UUID, characteristic: UUID) {
        try {
        val g = gatt ?: error("disconnected"); val c = g.getService(service)?.getCharacteristic(characteristic) ?: error("characteristic_missing")
        check(g.setCharacteristicNotification(c,true)); val d = c.getDescriptor(BridgeService.CCCD) ?: error("cccd_missing")
        val subscription = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val result = queue.execute { if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d,subscription) == BluetoothStatusCodes.SUCCESS else { d.setValue(subscription); g.writeDescriptor(d) } }
        check(result.status == BluetoothGatt.GATT_SUCCESS) { "subscription_${result.status}" }
        } catch(e: SecurityException) { suspendAccessory("Bluetooth permission needed"); throw e }
    }
    @Suppress("DEPRECATION")
    private suspend fun write(service: UUID, characteristic: UUID, bytes: ByteArray, priority: Boolean = false) {
        try {
        check(active); val g = gatt ?: error("disconnected"); val c = g.getService(service)?.getCharacteristic(characteristic) ?: error("service_missing")
        val r = queue.execute(priority) { if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c,bytes,BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS else { c.value = bytes; c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; g.writeCharacteristic(c) } }
        if (service == ANCS && characteristic == CONTROL && bytes.firstOrNull() == 0.toByte() && r.status == 0xA2) throw MissingNotification()
        check(r.status == BluetoothGatt.GATT_SUCCESS) { "write_${r.status}" }
        } catch(e: SecurityException) { suspendAccessory("Bluetooth permission needed"); throw e }
    }
    private suspend fun appLabel(identifier: String): String {
        if (identifier.isEmpty() || identifier.toByteArray().size > 256) return identifier
        val deferred = CompletableDeferred<String>(); appResponse = deferred; appBytes.reset()
        try {
            write(ANCS,CONTROL,byteArrayOf(1) + identifier.toByteArray(Charsets.UTF_8) + byteArrayOf(0,0))
            return withTimeout(10000) { deferred.await() }
        } finally {
            appResponse = null
        }
    }
    private fun changed(id: UUID, bytes: ByteArray) {
        if(!active) return
        runCatching {
            when (id) {
                CHANGED -> refresh.request()
                SOURCE -> {
                    val event = NotificationEvent.parse(bytes)
                    if (event.event == 2) { retire(event.uid); dismissed.remove(event.uid) } else {
                        if(event.uid in dismissed || status.value.notifications == ServiceState.Interrupted) return@runCatching
                        val token = tokens.incrementAndGet(); events[event.uid] = event to token
                        if(events.size > 128) events.entries.minByOrNull { it.value.second }?.key?.let(::retire)
                        if (requests.trySend(event to token).isFailure) { app.ancsStatus.value = "Notification backlog full"
                            events.remove(event.uid) }
                    }
                }
                DATA -> if (appResponse != null) {
                    check(appBytes.size() + bytes.size <= 1024); appBytes.write(bytes); val b = appBytes.toByteArray()
                    check(b[0] == 1.toByte()); val end = b.indexOfFirst { it == 0.toByte() }
                    if (end > 0 && b.size >= end+4) {
                        check(b[end+1] == 0.toByte()); val length = (b[end+2].toInt() and 255) or ((b[end+3].toInt() and 255) shl 8)
                        if (b.size >= end+4+length) appResponse?.complete(b.copyOfRange(end+4,end+4+length).toString(Charsets.UTF_8))
                    }
                } else parser?.push(bytes)?.let { response?.complete(it) }
                COMMAND -> app.media.value = app.media.value.copy(commands = bytes.map { it.toInt() and 255 }.toSet(),stale = false)
                UPDATE -> {
                    val update = MediaUpdate.parse(bytes); applyMedia(update)
                    if (update.truncated) scope.launch { extendedRead.withLock { runCatching {
                        write(AMS,ATTRIBUTE,byteArrayOf(update.entity.toByte(),update.attribute.toByte()))
                        val c = gatt?.getService(AMS)?.getCharacteristic(ATTRIBUTE) ?: return@runCatching
                        val r = queue.execute { try { gatt!!.readCharacteristic(c) } catch (_:SecurityException) { false } }; check(r.status == BluetoothGatt.GATT_SUCCESS)
                        applyMedia(update.copy(value = r.bytes.toString(Charsets.UTF_8), truncated = false))
                    } } }
                }
            }
        }.onFailure {
            trace("Ignored invalid accessory event")
            if (id == DATA || id == SOURCE) app.ancsStatus.value = "Invalid notification response"
            else app.amsStatus.value = "Invalid media response"
        }
    }
    private fun applyMedia(u: MediaUpdate) {
        val old = app.media.value
        app.media.value = when (u.entity to u.attribute) {
            0 to 0 -> old.copy(player = u.value,stale = false)
            0 to 1 -> old.copy(playback = u.value,stale = false)
            2 to 0 -> old.copy(artist = u.value,stale = false)
            2 to 2 -> old.copy(title = u.value,stale = false)
            else -> return
        }
        status.update { it.copy(music = ServiceState.Received) }
        app.amsStatus.value = "Player state received"
    }
    private fun present(event: NotificationEvent, result: NotificationAttributes, label: String, identifier: String) {
        val settings = app.getSharedPreferences("annex-settings",0)
        if (identifier in settings.getStringSet("blockedApps",emptySet()).orEmpty()) return
        val note = WatchNotification(event.uid,label,result.attributes[1].orEmpty(),result.attributes[3].orEmpty(),if(event.hasPositive) result.attributes[6]?.takeIf { it.isNotEmpty() } else null,if(event.hasNegative) result.attributes[7]?.takeIf { it.isNotEmpty() } else null,appId = identifier)
        val previous = app.inbox.value
        val next = (previous.filterNot { it.uid == event.uid } + note).takeLast(64)
        for(old in previous) if(next.none { it.uid == old.uid }) { nm.cancel("annex-iphone",old.uid.toInt()); shownIds.remove(old.uid.toInt()) }
        app.inbox.value = next
        val builder = NotificationCompat.Builder(app,"annex-iphone").setSmallIcon(R.drawable.annex_small).setContentTitle(note.title.ifEmpty { label }).setContentText(note.message).setSubText(label).setGroup("annex.$identifier").setStyle(NotificationCompat.BigTextStyle().bigText(note.message)).setOnlyAlertOnce(true)
        val hour = java.time.LocalTime.now().hour; val quietStart = settings.getInt("quietStart",22); val quietEnd = settings.getInt("quietEnd",7)
        val quiet = settings.getBoolean("quietEnabled",false) && if (quietStart > quietEnd) hour >= quietStart || hour < quietEnd else hour >= quietStart && hour < quietEnd
        if (event.event != 0 || event.preExisting || quiet) builder.setSilent(true)
        refreshAlerts()
        if (status.value.alertsEnabled && (Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)) {
            nm.notify("annex-iphone",event.uid.toInt(),builder.build())
            shownIds.add(event.uid.toInt())
        }
        status.update { it.copy(notifications = ServiceState.Received) }
        app.ancsStatus.value = if (status.value.alertsEnabled) "Notification received" else "Received · watch alerts off"
    }
    private fun retire(uid: Long) { events.remove(uid); app.inbox.value = app.inbox.value.filterNot { it.uid == uid }; nm.cancel("annex-iphone",uid.toInt()); shownIds.remove(uid.toInt()) }
    override fun dismiss(uid: Long) { if(dismissed.size >= 128) dismissed.firstOrNull()?.let { dismissed.remove(it) }; dismissed.add(uid); retire(uid) }
    override fun action(uid: Long, positive: Boolean) {
        val e = events[uid]?.first ?: return
        if (!active || !(if(positive) e.hasPositive else e.hasNegative)) return
        scope.launch { runCatching { write(ANCS,CONTROL,byteArrayOf(2) + ByteArray(4) { (uid shr (it*8)).toByte() } + byteArrayOf(if(positive) 0 else 1),true) }.onFailure { app.notice.value = "Notification action delivery failed" } }
    }
    override fun command(command: Int) {
        if (!active || app.media.value.stale || command !in app.media.value.commands) return
        scope.launch { runCatching { write(AMS,COMMAND,byteArrayOf(command.toByte()),true); app.notice.value = "Command delivered; waiting for player state" }.onFailure { app.notice.value = "Media command failed" } }
    }
    private fun trace(event: String) {
        if (BuildConfig.BUILD_TYPE == "debug") android.util.Log.d("AnnexBridge", event)
    }
    // Android can release the shared LE link on gatt.close(). The bridge owns
    // that lifetime. An optional accessory failure may only stop its own work.
    private fun suspendAccessory(reason: String) {
        unavailable()
        trace(reason)
        app.ancsStatus.value = "Notification service paused"
        app.amsStatus.value = "Music service paused"
        stopOperations()
    }

    fun close() {
        stopOperations()
        try { gatt?.close() } catch (_: SecurityException) { app.notice.value = "Bluetooth permission revoked" }
        gatt = null
    }

    private fun stopOperations() {
        active = false
        scope.cancel()
        queue.close()
        events.clear()
        labels.clear()
        for (id in shownIds) nm.cancel("annex-iphone",id)
        shownIds.clear(); dismissed.clear()
        app.inbox.value = emptyList(); app.media.value = app.media.value.copy(stale = true,commands = emptySet())
        if (app.notificationProvider === this) app.notificationProvider = null
        if (app.mediaProvider === this) app.mediaProvider = null
    }
    companion object {
        val ANCS = UUID.fromString("7905f431-b5ce-4e99-a40f-4b1e122d00d0")
        val SOURCE = UUID.fromString("9fbf120d-6301-42d9-8c58-25e699a21dbd")
        val CONTROL = UUID.fromString("69d1d8f3-45e1-49a8-9821-9bbdfdaad9d9")
        val DATA = UUID.fromString("22eac6e9-24d6-4bb5-be44-b36ace7c7bfb")
        val AMS = UUID.fromString("89d3502b-0f36-433a-8ef4-c502ad55f8dc")
        val COMMAND = UUID.fromString("9b3c81d8-57b1-4a8a-b8df-0e56f7ca51c2")
        val UPDATE = UUID.fromString("2f7cabce-808d-411f-9a0c-bb92ba96c102")
        val ATTRIBUTE = UUID.fromString("c6b2f38c-23ab-46d8-a6ab-a3a870bbd5d7")
        val GENERIC = UUID.fromString("00001801-0000-1000-8000-00805f9b34fb")
        val CHANGED = UUID.fromString("00002a05-0000-1000-8000-00805f9b34fb")
    }
}
