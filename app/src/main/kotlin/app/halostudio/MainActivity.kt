package app.halostudio

import android.Manifest
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
        setContent {
            StudioTheme {
                StudioScreen(
                    studio = studio(),
                    onRequestScreenCapture = {
                        val mpm = getSystemService(MediaProjectionManager::class.java)
                        askScreenCapture.launch(mpm.createScreenCaptureIntent())
                    },
                    onRetryPermissions = { askPermissions.launch(permissions) },
                )
            }
        }
        if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) startStudio()
        else askPermissions.launch(permissions)
    }

    private fun startStudio() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        StudioService.start(this)
        studio().startStudio()
    }
}
