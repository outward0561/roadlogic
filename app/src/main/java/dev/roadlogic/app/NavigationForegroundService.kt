package dev.roadlogic.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NavigationServiceState(val sessionId: Long, val running: Boolean, val startFailed: Boolean = false)

class NavigationForegroundService : Service() {
    private var sessionId: Long? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Navigation", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null || !intent.hasExtra(EXTRA_SESSION)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val id = intent.getLongExtra(EXTRA_SESSION, 0L)
        sessionId = id
        try {
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            val started = LocationRepository.getInstance(applicationContext).start()
            mutableState.value = NavigationServiceState(id, started, startFailed = !started)
            if (!started) stopSelf()
        } catch (_: SecurityException) {
            mutableState.value = NavigationServiceState(id, running = false, startFailed = true)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        LocationRepository.getInstance(applicationContext).stop()
        val previous = mutableState.value
        if (previous != null && previous.sessionId == sessionId && previous.running) {
            mutableState.value = previous.copy(running = false)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, NavigationForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("RoadLogic navigation")
            .setContentText("GPS guidance is active")
            .setContentIntent(openApp)
            .setOngoing(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    companion object {
        const val ACTION_STOP = "dev.roadlogic.app.action.STOP_NAVIGATION"
        const val EXTRA_SESSION = "dev.roadlogic.app.extra.NAVIGATION_SESSION"
        private const val CHANNEL_ID = "roadlogic_navigation"
        private const val NOTIFICATION_ID = 42
        private val mutableState = MutableStateFlow<NavigationServiceState?>(null)
        val state = mutableState.asStateFlow()
    }
}
