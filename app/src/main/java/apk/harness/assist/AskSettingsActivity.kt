package apk.harness.assist

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import apk.harness.ui.HarnessTheme

/** The Ask Agent section: the assistant role, and on Android 11 the microphone for other apps' voice input. */
class AskSettingsActivity : ComponentActivity() {
    private var held by mutableStateOf(false)
    /** Android 11: the forwarder needs the app's own microphone for other apps' voice input. */
    private var otherAppsMic by mutableStateOf(false)
    /** The microphone denied for good: only the app's settings can grant it now. */
    private var micBlocked by mutableStateOf(false)
    /** Whether the app asked for the microphone before the request in flight. */
    private var micAskedBefore = false
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        otherAppsMic = asksMicForOtherApps(this)
        micBlocked = micBlocked(granted, shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO), micAskedBefore)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HarnessTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.safeDrawingPadding().padding(16.dp)) {
                        Text(TITLE, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp))
                        Section()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        held = holdsAssistant(this)
        otherAppsMic = asksMicForOtherApps(this)
    }

    @Composable
    private fun Section() {
        Action(if (held) HELD else NOT_HELD) {
            runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
                .recoverCatching { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
        }
        if (otherAppsMic && micBlocked) Action(MIC_BLOCKED) {
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
        } else if (otherAppsMic) Action(OTHER_APPS_MIC) {
            micAskedBefore = Assistant.askingMic(this)
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @Composable
    private fun Action(text: String, onClick: () -> Unit) {
        Text(text, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp))
    }
}

private const val TITLE = "Ask Agent"
private const val HELD = "Ask Agent is the assistant"
private const val NOT_HELD = "Make Ask Agent the assistant"
