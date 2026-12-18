package app.halostudio

import android.app.Application
import app.halostudio.core.Trail

class HaloApp : Application() {
    /** Created on first use (by the main screen), not at process start, so a failure here can be reported. */
    val studio: Studio by lazy {
        Trail.mark("Studio: creating")
        Studio(this).also { Trail.mark("Studio: created") }
    }

    override fun onCreate() {
        super.onCreate()
        Trail.init(filesDir)
        CrashReport.install(this)
        Trail.mark("App started")
    }
}
