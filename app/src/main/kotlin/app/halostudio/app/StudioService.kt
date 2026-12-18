package app.halostudio.app

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import app.halostudio.app.session.StudioSession

/**
 * Foreground service that owns the [StudioSession], so camera, AirPlay, mixing and streaming keep
 * running when the app is in the background or the screen turns off.
 */
class StudioService : LifecycleService() {

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Halo Studio is running")
            .setContentText("Camera, mic and AirPlay receiver are active")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, n,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (StudioSession.current.value == null) StudioSession.current.value = StudioSession(applicationContext, this)
    }

    override fun onDestroy() {
        StudioSession.current.value?.release()
        StudioSession.current.value = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "studio"
        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, StudioService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, StudioService::class.java))
    }
}
