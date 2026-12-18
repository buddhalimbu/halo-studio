package app.halostudio.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class HaloApp : Application() {
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(StudioService.CHANNEL, "Studio running", NotificationManager.IMPORTANCE_LOW))
    }
}
