package dev.akasha.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.akasha.core.datastore.DataStoreSettingsRepository
import dev.akasha.core.datastore.EncryptedApiKeyStore
import dev.akasha.core.datastore.ProviderProbe
import dev.akasha.feature.settings.SettingsScreen
import dev.akasha.feature.session.MicrophoneMode
import dev.akasha.feature.session.SessionOutputMode
import dev.akasha.feature.session.SessionScreen
import dev.akasha.engine.pipeline.SessionUiState
import okhttp3.OkHttpClient

class MainActivity : ComponentActivity() {
    private val apiKeyStore by lazy { EncryptedApiKeyStore.create(applicationContext) }
    private val settingsRepository by lazy {
        DataStoreSettingsRepository.create(applicationContext, apiKeyStore)
    }
    private val providerProbe by lazy { ProviderProbe(OkHttpClient(), apiKeyStore) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface {
                    var settingsVisible by remember { mutableStateOf(false) }
                    if (settingsVisible) {
                        BackHandler { settingsVisible = false }
                        SettingsScreen(
                            repository = settingsRepository,
                            probe = providerProbe,
                        )
                    } else {
                        var microphone by remember { mutableStateOf(MicrophoneMode.Phone) }
                        var output by remember { mutableStateOf(SessionOutputMode.SubtitleOnly) }
                        var paused by remember { mutableStateOf(false) }
                        SessionScreen(
                            state = SessionUiState(),
                            microphoneMode = microphone,
                            outputMode = output,
                            paused = paused,
                            onMicrophoneMode = { microphone = it },
                            onOutputMode = { output = it },
                            onPaused = { paused = it },
                            onClarify = { _, _ -> Unit },
                            onSettings = { settingsVisible = true },
                            onDiagnostics = { },
                        )
                    }
                }
            }
        }
    }
}
