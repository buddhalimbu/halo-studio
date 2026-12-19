package app.halostudio

import android.Manifest
import android.annotation.SuppressLint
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
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.halostudio.Studio.Companion.studio
import app.halostudio.core.Trail

/**
 * Keeps camera, microphone, AirPlay, phone mirroring and the live stream running when the screen
 * turns off or the user switches to the game. Android requires a visible notification for this.
 *
 * The receivers, decoders and network live in the Studio (not the screen), and this service holds
 * a CPU wake lock and a Wi-Fi lock for as long as it runs, so mirroring keeps going while the app
 * is in the background.
 */
class StudioService : Service() {

    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var multicast: WifiManager.MulticastLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        holdLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val projectionResult = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val projectionData: Intent? = when {
            intent == null -> null
            Build.VERSION.SDK_INT >= 33 -> intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            else -> @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        val withProjection = projectionData != null
        Trail.mark("Service: startForeground")
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), types(withProjection || hasProjection))
        } catch (t: Throwable) {
            // Android 14+ refuses some types if a permission was taken back; keep the rest running
            Trail.mark("Service: startForeground failed $t")
            runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), baseType()) }
        }
        if (withProjection) {
            // must come after startForeground with the mediaProjection type (Android 14+)
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            runCatching { mpm.getMediaProjection(projectionResult, projectionData!!) }.getOrNull()?.let {
                hasProjection = true
                studio().screen.setProjection(it)
            }
        }
        if (intent?.action == ACTION_STOP) {
            if (studio().engine.isRunning) {
                // "End stream" from the notification: stop the stream, keep the studio and mirroring running
                studio().stopLive()
                refresh(this)
            } else {
                studio().stopStudio()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun baseType(): Int = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

    private fun types(projection: Boolean): Int {
        if (Build.VERSION.SDK_INT < 29) return 0
        var t = baseType()
        // camera and microphone service types exist from Android 11; on 10 they are covered by the manifest
        if (Build.VERSION.SDK_INT >= 30 && granted(Manifest.permission.CAMERA)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (Build.VERSION.SDK_INT >= 30 && granted(Manifest.permission.RECORD_AUDIO)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (projection) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        return t
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun holdLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HaloStudio:studio").apply { setReferenceCounted(false); acquire() }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifi = wm.createWifiLock(mode, "HaloStudio:wifi").apply { setReferenceCounted(false); acquire() }
            // AirPlay and the phone finder are found through multicast, which some phones drop in the background
            multicast = wm.createMulticastLock("HaloStudio:mdns").apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun releaseLocks() {
        runCatching { wake?.release() }; wake = null
        runCatching { wifi?.release() }; wifi = null
        runCatching { multicast?.release() }; multicast = null
    }

    private fun notification(): Notification = build(this)

    /**
     * The app was swiped away from recent apps. If nothing is live or recording, turn the camera,
     * mic and mirroring off and stop. If something is, keep going so the stream doesn't cut off;
     * the notification can still end it.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!studio().isBroadcasting) {
            studio().shutdown()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        running = false
        hasProjection = false
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "studio"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_STOP = "app.halostudio.STOP"
        private const val EXTRA_RESULT_CODE = "code"
        private const val EXTRA_RESULT_DATA = "data"
        @Volatile private var hasProjection = false
        @Volatile var running = false; private set

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, StudioService::class.java)) }
                .onFailure { Trail.mark("Service start refused: $it") }
        }

        /**
         * Refreshes the notification (live or not). Never starts the service: Android 12+ forbids
         * starting a foreground service from the background, which crashed stop and restart.
         */
        fun update(context: Context) { if (running) refresh(context) }

        private fun refresh(context: Context) = runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, build(context))
        }

        private fun build(context: Context): Notification {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Studio running", NotificationManager.IMPORTANCE_LOW))
            }
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), flags)
            val stop = PendingIntent.getService(context, 1, Intent(context, StudioService::class.java).setAction(ACTION_STOP), flags)
            val live = context.studio().engine.isRunning
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_live)
                .setContentTitle(if (live) "You're live" else "Sajilo Live is ready")
                .setContentText(if (live) "Tap to open the studio" else "Camera, mic and game input keep running in the background")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(0, if (live) "End stream" else "Stop studio", stop)
                .build()
        }

        /** Stops the service (Exit). */
        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, StudioService::class.java)) }
        }

        fun startWithProjection(context: Context, resultCode: Int, data: Intent) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, StudioService::class.java)
                    .putExtra(EXTRA_RESULT_CODE, resultCode).putExtra(EXTRA_RESULT_DATA, data))
            }
        }
    }
}
