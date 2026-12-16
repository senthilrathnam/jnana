package app.convrec.wear

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.wear.compose.material.ToggleButton
import androidx.wear.compose.material.ToggleButtonDefaults
import app.convrec.shared.Features
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text

class MainActivity : ComponentActivity() {

    private val prefs by lazy { getSharedPreferences("jnana", MODE_PRIVATE) }
    private var features by mutableIntStateOf(Features.DEFAULT)
    private var pending = 0

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true) RecorderService.start(this, pending)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleToggle(intent)
    }

    /** The tile opens us with EXTRA_TOGGLE: start or stop in plain view of the user. */
    private fun handleToggle(intent: Intent?) {
        val remote = intent?.getIntExtra(EXTRA_REMOTE_FEATURES, Int.MIN_VALUE) ?: Int.MIN_VALUE
        if (remote != Int.MIN_VALUE) {
            // Phone asked to record: use its choice of health readings, start here in view.
            intent!!.removeExtra(EXTRA_REMOTE_FEATURES)
            getSystemService(android.app.NotificationManager::class.java).cancel(PhoneCommandService.NOTIF_ID)
            if (RecorderService.state.value.recording) return
            if (remote >= 0) { features = remote and Features.AVAILABLE; prefs.edit().putInt("features", features).apply() }
            requestAndStart()
            return
        }
        if (intent?.getBooleanExtra(RecordTile.EXTRA_TOGGLE, false) != true) return
        intent.removeExtra(RecordTile.EXTRA_TOGGLE)
        if (RecorderService.state.value.recording) RecorderService.stop(this) else requestAndStart()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        features = prefs.getInt("features", Features.DEFAULT) and Features.AVAILABLE
        if (savedInstanceState == null) handleToggle(intent)
        setContent {
            MaterialTheme {
                val s by RecorderService.state.collectAsStateWithLifecycle()
                if (s.recording) {
                    RecordingScreen(s, onStop = { RecorderService.stop(this) }, onEcg = { RecorderService.ecg(this) })
                } else {
                    SetupScreen(
                        features = features,
                        waiting = s.waitingSessions,
                        onFeature = { f ->
                            features = features xor f
                            prefs.edit().putInt("features", features).apply()
                        },
                        onStart = ::requestAndStart,
                    )
                }
            }
        }
    }

    companion object { const val EXTRA_REMOTE_FEATURES = "jnana.remote_features" }

    private fun requestAndStart() {
        pending = features
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Features.has(features, Features.HEALTH)) {
                add(Manifest.permission.BODY_SENSORS)
                if (Build.VERSION.SDK_INT >= 36) add("com.samsung.android.hardware.sensormanager.permission.READ_ADDITIONAL_HEALTH_DATA")
            }
        }
        askPerms.launch(perms.toTypedArray())
    }
}

private val Gold = Color(0xFFF5A623)
private val Indigo = Color(0xFF1A1446)

/** Start in the middle; the things to monitor around it. Mic is always on. */
@Composable
private fun SetupScreen(features: Int, waiting: Int, onFeature: (Int) -> Unit, onStart: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("Jnana", color = Gold, fontSize = 14.sp, modifier = Modifier.offset(y = (-92).dp))
        Button(
            onClick = onStart,
            modifier = Modifier.size(ButtonDefaults.LargeButtonSize),
            colors = ButtonDefaults.buttonColors(backgroundColor = Gold),
        ) { Text("Start", color = Indigo, fontSize = 15.sp) }
        FeatureToggle("HR", Features.HEART, features, onFeature, Modifier.offset(y = (-58).dp))
        FeatureToggle("Temp", Features.SKIN_TEMP, features, onFeature, Modifier.offset(x = (-62).dp))
        FeatureToggle("Move", Features.MOTION, features, onFeature, Modifier.offset(x = 62.dp))
        if (Features.ECG_ENABLED) FeatureToggle("ECG", Features.ECG, features, onFeature, Modifier.offset(y = 58.dp))
        Text(
            if (waiting > 0) "$waiting waiting for phone" else "tap to choose what to monitor",
            fontSize = 10.sp, color = Color.Gray, textAlign = TextAlign.Center,
            modifier = Modifier.offset(y = 92.dp),
        )
    }
}

@Composable
private fun FeatureToggle(label: String, flag: Int, features: Int, onFeature: (Int) -> Unit, modifier: Modifier) {
    val on = Features.has(features, flag)
    ToggleButton(
        checked = on,
        onCheckedChange = { onFeature(flag) },
        modifier = modifier.size(ButtonDefaults.SmallButtonSize),
        colors = ToggleButtonDefaults.toggleButtonColors(
            checkedBackgroundColor = Color(0xFF00695C),
            uncheckedBackgroundColor = Color(0xFF2A2A2A),
        ),
    ) { Text(label, fontSize = 10.sp, color = if (on) Color.White else Color.Gray) }
}

@Composable
private fun RecordingScreen(s: RecorderService.UiState, onStop: () -> Unit, onEcg: () -> Unit) {
    // The screen must stay on while the user holds the button for an ECG.
    val view = LocalView.current
    DisposableEffect(s.ecgActive) {
        view.keepScreenOn = s.ecgActive
        onDispose { view.keepScreenOn = false }
    }
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(if (s.speaking) "● REC  speech" else "● REC", color = Color(0xFFFF4444), fontSize = 16.sp)
        Button(
            onClick = onStop,
            modifier = Modifier.size(ButtonDefaults.DefaultButtonSize),
            colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFFB00020)),
        ) { Text("Stop") }
        val parts = buildList {
            add(if (s.connected) "Phone ✓" else "Phone …")
            if (Features.has(s.features, Features.HEART)) add("♥ ${if (s.bpm > 0) s.bpm else "–"}")
        }
        Text(parts.joinToString("  ") + "\nsegments ${s.segments}", textAlign = TextAlign.Center, fontSize = 12.sp)
        val watching = listOfNotNull(
            "HR".takeIf { Features.has(s.features, Features.HEART) },
            "Temp".takeIf { Features.has(s.features, Features.SKIN_TEMP) },
            "Move".takeIf { Features.has(s.features, Features.MOTION) },
            "ECG".takeIf { Features.has(s.features, Features.ECG) },
        )
        Text(if (watching.isEmpty()) "audio only" else "monitoring: " + watching.joinToString(", "), fontSize = 10.sp, color = Color.Gray)
        if (s.ecgStatus.isNotEmpty()) {
            Text(s.ecgStatus, fontSize = 12.sp, color = Color(0xFF81C784), textAlign = TextAlign.Center)
        } else if (s.sensorStatus.isNotEmpty()) {
            Text(s.sensorStatus, fontSize = 10.sp, color = Color.Gray, textAlign = TextAlign.Center)
        }
        if (Features.has(s.features, Features.ECG) && !s.ecgActive) {
            Button(
                onClick = onEcg,
                modifier = Modifier.size(ButtonDefaults.SmallButtonSize),
                colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFF00695C)),
            ) { Text("ECG", fontSize = 11.sp) }
        }
    }
}
