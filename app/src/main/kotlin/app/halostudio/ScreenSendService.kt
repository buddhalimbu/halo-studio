package app.halostudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.halostudio.capture.mirror.MirrorSender
import app.halostudio.capture.mirror.SendLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * On the game phone: shares this screen with a Halo Studio phone. Android needs a visible
 * notification while the screen is captured; it also keeps the sending going while you play.
 */
class ScreenSendService : Service() {

    private var sender: MirrorSender? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || intent == null) {
            sender?.stop(); sender = null
            _state.value = MirrorSender.State(MirrorSender.Phase.STOPPED, "Stopped")
            stopForegroundCompat(); stopSelf()
            return START_NOT_STICKY
        }
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
        val host = intent.getStringExtra(EXTRA_HOST) ?: return START_NOT_STICKY
        val port = intent.getIntExtra(EXTRA_PORT, 0)
        val settings = MirrorSender.Settings(
            level = SendLevel.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_LEVEL) } ?: SendLevel.NORMAL,
            sound = intent.getBooleanExtra(EXTRA_SOUND, true))

        val n = notification("Sending this screen to Sajilo Live")
        // the media projection type must be in place before the projection is used (Android 10+)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(ID, n)
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(code, data) ?: run { stopSelf(); return START_NOT_STICKY }
        sender?.stop()
        holdLocks()
        val s = MirrorSender(this, projection, host, port, "${Build.MANUFACTURER} ${Build.MODEL}".take(40), settings)
        sender = s
        s.start()
        // mirror the sender's state to the screen
        Thread({
            while (sender === s) {
                _state.value = s.state.value
                if (s.state.value.phase == MirrorSender.Phase.STOPPED || s.state.value.phase == MirrorSender.Phase.FAILED) {
                    if (sender === s) { sender = null; stopForegroundCompat(); stopSelf() }
                    break
                }
                Thread.sleep(500)
            }
        }, "SendState").start()
        return START_NOT_STICKY
    }

    private fun holdLocks() {
        if (wake == null) wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HaloStudio:Send").apply { setReferenceCounted(false); acquire() }
        if (wifi == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= 29) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                       else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifi = wm.createWifiLock(mode, "HaloStudio:Send").apply { setReferenceCounted(false); acquire() }
        }
    }

    override fun onDestroy() {
        sender?.stop(); sender = null
        wake?.let { if (it.isHeld) it.release() }; wake = null
        wifi?.let { if (it.isHeld) it.release() }; wifi = null
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
    }

    private fun notification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Screen sending", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, SendActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ScreenSendService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_live)
            .setContentTitle("Sajilo Live: sending screen")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, "Stop sending", stop)
            .build()
    }

    companion object {
        private const val CHANNEL = "send"
        private const val ID = 9
        private const val ACTION_STOP = "app.halostudio.SEND_STOP"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val EXTRA_HOST = "host"
        private const val EXTRA_PORT = "port"
        private const val EXTRA_LEVEL = "level"
        private const val EXTRA_SOUND = "sound"

        private val _state = MutableStateFlow(MirrorSender.State(MirrorSender.Phase.STOPPED, ""))
        val state: StateFlow<MirrorSender.State> = _state
        /** True while this phone is the game phone. */
        val sending get() = _state.value.phase.let {
            it == MirrorSender.Phase.CONNECTING || it == MirrorSender.Phase.SENDING || it == MirrorSender.Phase.RETRYING
        }

        fun start(context: Context, code: Int, data: Intent, host: String, port: Int, s: MirrorSender.Settings) {
            _state.value = MirrorSender.State(MirrorSender.Phase.CONNECTING, if (host == MirrorSender.CABLE) "Connecting through the USB cable" else "Connecting to $host")
            ContextCompat.startForegroundService(context, Intent(context, ScreenSendService::class.java)
                .putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data).putExtra(EXTRA_HOST, host).putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_LEVEL, s.level.name)
                .putExtra(EXTRA_SOUND, s.sound))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ScreenSendService::class.java).setAction(ACTION_STOP))
        }
    }
}
