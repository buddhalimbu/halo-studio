package app.sajiloshare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import app.halostudio.capture.mirror.MirrorSender
import app.halostudio.capture.mirror.SendLevel

/** Keeps the sharing going while you play. Android shows its notification for as long as the screen is captured. */
class ShareService : Service() {
    private var sender: MirrorSender? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP) {
            sender?.stop(); sender = null
            state = MirrorSender.State(MirrorSender.Phase.STOPPED)
            end()
            return START_NOT_STICKY
        }
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("data", Intent::class.java) else intent.getParcelableExtra("data")
        val name = intent.getStringExtra("name").orEmpty()
        // must be in place before the capture is used (Android 10 and newer)
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification(name), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, notification(name))
        val projection = data?.let { (getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(intent.getIntExtra("code", 0), it) }
        if (projection == null) { state = MirrorSender.State(MirrorSender.Phase.FAILED, "Android didn't allow sharing. Try again."); end(); return START_NOT_STICKY }
        sender?.stop()
        hold()
        val s = MirrorSender(this, projection, intent.getStringExtra("host").orEmpty(), intent.getIntExtra("port", 0), "${Build.MANUFACTURER} ${Build.MODEL}".take(40),
            MirrorSender.Settings(SendLevel.entries.firstOrNull { it.name == intent.getStringExtra("level") } ?: SendLevel.NORMAL, intent.getBooleanExtra("sound", true)))
        sender = s
        s.start()
        main.removeCallbacksAndMessages(null)
        main.post(object : Runnable {
            override fun run() {
                if (sender !== s) return
                state = s.state.value
                if (sharing) main.postDelayed(this, 400) else { sender = null; end() }
            }
        })
        return START_NOT_STICKY
    }

    private fun hold() {
        if (wake == null) wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SajiloShare:send").apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        if (wifi == null) wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SajiloShare:send")
            .apply { setReferenceCounted(false); acquire() }
    }

    private fun end() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        sender?.stop(); sender = null
        if (sharing) state = MirrorSender.State(MirrorSender.Phase.STOPPED)
        wake?.let { if (it.isHeld) it.release() }
        wifi?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notification(name: String): Notification {
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("share", "Sharing", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "share")
        } else Notification.Builder(this)
        val stop = PendingIntent.getService(this, 1, Intent(this, ShareService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        return b.setSmallIcon(R.drawable.ic_stat).setColor(0xFFFF4D5A.toInt()).setContentTitle("Sharing this screen").setContentText(if (name.isEmpty()) "to Sajilo Live" else "to $name")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true).addAction(Notification.Action.Builder(null, "Stop sharing", stop).build()).build()
    }

    companion object {
        private const val STOP = "app.sajiloshare.STOP"
        @Volatile var state = MirrorSender.State(MirrorSender.Phase.STOPPED)
        /** The phone it is shared to, for the screen. */
        @Volatile var name = ""
        val sharing get() = state.phase == MirrorSender.Phase.CONNECTING || state.phase == MirrorSender.Phase.SENDING || state.phase == MirrorSender.Phase.RETRYING

        fun start(c: Context, code: Int, data: Intent, to: Target, level: SendLevel, sound: Boolean) {
            state = MirrorSender.State(MirrorSender.Phase.CONNECTING); name = to.name
            val i = Intent(c, ShareService::class.java).putExtra("code", code).putExtra("data", data).putExtra("name", to.name)
                .putExtra("host", to.host).putExtra("port", to.port).putExtra("level", level.name).putExtra("sound", sound)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) { c.startService(Intent(c, ShareService::class.java).setAction(STOP)) }
    }
}

/** A streaming phone. */
data class Target(val name: String, val host: String, val port: Int)
