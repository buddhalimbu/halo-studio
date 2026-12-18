package app.halostudio

import android.app.Application

class HaloApp : Application() {
    lateinit var studio: Studio; private set
    override fun onCreate() {
        super.onCreate()
        studio = Studio(this)
    }
}
