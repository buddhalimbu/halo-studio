package app.halostudio

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import app.halostudio.Studio.Companion.studio
import app.halostudio.core.Trail

/**
 * Keeps camera, microphone, AirPlay and the live stream running when the screen turns off or
 * the user switches to the game. Android requires a visible notification for this.
 */
class StudioService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val projectionResult = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val projectionData: Intent? = when {
            intent == null -> null
            Build.VERSION.SDK_INT >= 33 -> intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            else -> @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        val withProjection = projectionData != null
        Trail.mark("Service: startForeground")
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(), types(withProjection || hasProjection))
        else startForeground(NOTIFICATION_ID, notification())
        if (withProjection) {
            // must come after startForeground with the mediaProjection type (Android 14+)
            val mpm = getSystemService(MediaProjectionManager::class.java)
            mpm.getMediaProjection(projectionResult, projectionData!!)?.let {
                hasProjection = true
                studio().screen.setProjection(it)
            }
        }
        if (intent?.action == ACTION_STOP) {
            studio().stopLive()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @androidx.annotation.RequiresApi(29)
    private fun types(projection: Boolean): Int {
        var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        // camera and microphone service types exist from Android 11; on 10 they are covered by the manifest
        if (Build.VERSION.SDK_INT >= 30 && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (Build.VERSION.SDK_INT >= 30 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (projection) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        return t
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Studio running", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, StudioService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val live = studio().engine.isRunning
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(if (live) "You're live" else "Halo Studio is ready")
            .setContentText(if (live) "Tap to open the studio" else "Camera, mic and game input are running")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (live) "End stream" else "Stop", stop).build())
            .build()
    }

    override fun onDestroy() {
        hasProjection = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "studio"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_STOP = "app.halostudio.STOP"
        private const val EXTRA_RESULT_CODE = "code"
        private const val EXTRA_RESULT_DATA = "data"
        @Volatile private var hasProjection = false

        fun start(context: Context) = context.startForegroundService(Intent(context, StudioService::class.java))

        /** Refreshes the notification (live or not). */
        fun update(context: Context) = start(context)

        fun startWithProjection(context: Context, resultCode: Int, data: Intent) =
            context.startForegroundService(Intent(context, StudioService::class.java)
                .putExtra(EXTRA_RESULT_CODE, resultCode).putExtra(EXTRA_RESULT_DATA, data))
    }
}
