package app.halostudio.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.halostudio.BuildConfig
import app.halostudio.R

const val AUTHOR = "Buddha Limbu"
const val AUTHOR_SITE = "https://buddhalimbu.github.io"

@Composable
fun AboutPanel() {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
        Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
        Label("Developer")
        Text(AUTHOR, style = MaterialTheme.typography.titleMedium)
        Text("Stream your game, your face and your voice from a phone.", style = MaterialTheme.typography.bodyMedium)
        Button(onClick = {
            failed = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AUTHOR_SITE))) }.isFailure
        }, modifier = Modifier.fillMaxWidth()) { Text("Visit buddhalimbu.github.io") }
        if (failed) Text("No browser found. Open $AUTHOR_SITE yourself.", style = MaterialTheme.typography.bodySmall)
        Label("Face effects")
        Text("Your face is found on this phone. Camera pictures aren't stored or sent anywhere for it.", style = MaterialTheme.typography.bodySmall)
    }
}
