package app.annex.wear.health

import app.annex.wear.R
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.health.services.client.data.ExerciseType
import app.annex.wear.AnnexApplication
import app.annex.wear.MainActivity
import kotlinx.coroutines.*

class WorkoutService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as AnnexApplication
        val routes = intent?.getBooleanExtra("routes",false) ?: false
        val sweat = intent?.getBooleanExtra("sweat",false) ?: false
        if (!app.health.granted(android.Manifest.permission.ACTIVITY_RECOGNITION) || routes && !app.health.granted(android.Manifest.permission.ACCESS_FINE_LOCATION)) {
            app.notice.value = "Workout needs activity permission and optional route location permission"; stopSelf(); return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("annex-workout","Annex workout",NotificationManager.IMPORTANCE_LOW))
        val pending = PendingIntent.getActivity(this,1,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this,"annex-workout").setSmallIcon(R.drawable.annex_small).setContentTitle("Annex workout").setContentText("Recording your workout locally").setOngoing(true).setContentIntent(pending).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(2,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH or if(routes) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0) else startForeground(2,notification)
        scope.launch {
            runCatching {
                if (intent?.action == "reconnect") {
                    val saved = app.db.dao().activeWorkout()
                    if(saved?.routeEnabled == true && Build.VERSION.SDK_INT >= 34) {
                        check(app.health.granted(android.Manifest.permission.ACCESS_FINE_LOCATION)) { "Location permission needed to recover the GPS workout" }
                        startForeground(2,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                    }
                    app.workouts.reconnect()
                }
                else if(intent?.hasExtra("typeId") == true) app.workouts.startById(intent.getIntExtra("typeId",-1),routes,sweat)
                else app.workouts.start(if(intent?.getStringExtra("type") == "running") ExerciseType.RUNNING else ExerciseType.WALKING,routes,sweat)
            }.onFailure { app.notice.value = it.message ?: "Workout could not start"; stopSelf() }
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
