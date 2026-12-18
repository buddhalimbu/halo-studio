package app.halostudio.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.halostudio.app.session.StudioSession
import app.halostudio.app.ui.Halo
import app.halostudio.app.ui.HaloTheme
import app.halostudio.app.ui.StudioScreen

class MainActivity : ComponentActivity() {

    private val needed = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 37) add("android.permission.ACCESS_LOCAL_NETWORK")
    }.toTypedArray()

    private val request = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startIfAllowed() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HaloTheme {
                val session by StudioSession.current.collectAsState()
                val s = session
                if (s != null) StudioScreen(s, onQuit = { StudioService.stop(this); finish() })
                else Column(Modifier.fillMaxSize().background(Halo.bg).padding(32.dp),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Halo Studio needs the camera, microphone and local network to build your stream.", color = Halo.text)
                    Button(onClick = { request.launch(needed) }, modifier = Modifier.padding(top = 24.dp)) { Text("Allow and start") }
                }
            }
        }
        startIfAllowed(askIfMissing = true)
    }

    private fun startIfAllowed(askIfMissing: Boolean = false) {
        val core = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (core.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) StudioService.start(this)
        else if (askIfMissing) request.launch(needed)
    }
}
