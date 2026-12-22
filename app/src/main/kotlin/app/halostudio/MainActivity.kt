package app.halostudio

import android.Manifest
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import app.halostudio.core.Trail
import app.halostudio.Studio.Companion.studio
import app.halostudio.airplay.AirPlayReceiver
import app.halostudio.ui.StudioScreen
import app.halostudio.ui.StudioTheme

class MainActivity : ComponentActivity() {

    private val permissions = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 37) add(AirPlayReceiver.LOCAL_NETWORK_PERMISSION)
    }.toTypedArray()

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        startStudio()
    }

    private val askScreenCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) StudioService.startWithProjection(this, r.resultCode, data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Trail.mark("Main screen: onCreate")
        CrashReport.pending(this)?.let { showCrashReport(it); return }
        openStudio()
    }

    private fun openStudio() {
        Trail.mark("Main screen: building UI")
        setContent {
            StudioTheme {
                StudioScreen(
                    studio = studio(),
                    onRequestScreenCapture = {
                        val mpm = getSystemService(MediaProjectionManager::class.java)
                        askScreenCapture.launch(mpm.createScreenCaptureIntent())
                    },
                    onRetryPermissions = { askPermissions.launch(permissions) },
                    onExit = { exitApp() },
                )
            }
        }
        Trail.mark("Main screen: UI set, checking permissions")
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) startStudio()
        else askPermissions.launch(permissions)
    }

    /** Shown instead of the studio after the app closed by itself, so the report can be copied. */
    private fun showCrashReport(report: String) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            setText(report)
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Color.WHITE)
        }
        val title = TextView(this).apply {
            setText("Sajilo Live closed unexpectedly last time. Copy this report and send it so it can be fixed.")
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, pad)
        }
        val copy = Button(this).apply {
            setText("Copy report")
            setOnClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Sajilo Live crash report", report))
                Toast.makeText(this@MainActivity, "Report copied", Toast.LENGTH_SHORT).show()
            }
        }
        val open = Button(this).apply {
            setText("Open the studio")
            setOnClickListener { CrashReport.clear(this@MainActivity); recreate() }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
            addView(title); addView(copy); addView(open); addView(text)
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(16, 19, 24))
            fitsSystemWindows = true
            addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
    }

    override fun onStart() {
        super.onStart()
        // the studio may have been stopped from the notification while the screen was away
        if (studioOpen && !studio().isStarted && !ScreenSendService.sending) startStudio()
    }

    private var studioOpen = false

    /** Exit: everything off, the background service stopped, and the app closed. */
    private fun exitApp() {
        studioOpen = false
        studio().shutdown()
        StudioService.stop(this)
        finishAndRemoveTask()
    }

    private fun startStudio() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        studioOpen = true
        Trail.mark("Starting foreground service")
        StudioService.start(this)
        Trail.mark("Starting studio")
        studio().startStudio()
        Trail.mark("Studio started")
    }
}
