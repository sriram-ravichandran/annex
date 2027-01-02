package app.annex.wear.health

import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import app.annex.wear.AnnexApplication
import app.annex.core.Measurement
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

class PassiveService : PassiveListenerService() {
    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) { (application as AnnexApplication).health.ingest(dataPoints, "passive") }
    override fun onPermissionLost() {
        val app = application as AnnexApplication
        app.notice.value = "Health permission revoked. Capture paused; existing records preserved."
        app.scope.launch {
            val now = java.time.Instant.now().toString()
            runCatching { app.save(Measurement(sourceDeviceId=app.peers.deviceId,metric="collection_gap",startUtc=now,endUtc=now,unit="structured",timezoneId=java.time.ZoneId.systemDefault().id,sourceBootId=android.provider.Settings.Global.getInt(app.contentResolver,android.provider.Settings.Global.BOOT_COUNT,0).toString(),sourceMonotonicNanos=android.os.SystemClock.elapsedRealtimeNanos().toString(),details=buildJsonObject { put("reason","passive_permission_revoked"); put("duration","unknown_until_capture_reenabled") }),"permission-gap:$now") }
        }
    }
}
