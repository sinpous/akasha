package dev.akasha.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import dev.akasha.core.datastore.DataStoreSettingsRepository
import dev.akasha.core.datastore.EncryptedApiKeyStore
import dev.akasha.core.datastore.ProviderProbe
import dev.akasha.feature.settings.SettingsScreen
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
                    SettingsScreen(
                        repository = settingsRepository,
                        probe = providerProbe,
                    )
                }
            }
        }
    }
}
