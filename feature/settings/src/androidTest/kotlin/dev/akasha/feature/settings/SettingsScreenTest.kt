package dev.akasha.feature.settings

import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import dev.akasha.core.datastore.ApiKeyStore
import dev.akasha.core.datastore.ProviderProbe
import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.LocalAsrModelState
import dev.akasha.core.model.LocalTranslationModelState
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun emptyListOpensProviderEditor() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repository = FakeSettingsRepository()
        compose.setContent {
            MaterialTheme {
                SettingsScreen(repository, ProviderProbe(OkHttpClient(), EmptyKeyStore()))
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.add_provider)).performClick()

        compose.onNodeWithText(context.getString(R.string.provider_name)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.test_connection)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.save)).assertIsDisplayed()
    }

    @Test
    fun offlinePublicProbeFinishesWithinOneAndHalfSeconds() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        compose.setContent {
            MaterialTheme {
                SettingsScreen(
                    FakeSettingsRepository(),
                    ProviderProbe(
                        OkHttpClient(),
                        EmptyKeyStore(),
                        networkAvailable = { false },
                    ),
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.add_provider)).performClick()
        compose.onNodeWithText(context.getString(R.string.template_custom)).performClick()
        compose.onNodeWithText(context.getString(R.string.template_siliconflow)).performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(11)

        val startedAtMs = SystemClock.elapsedRealtime()
        compose.onNodeWithText(context.getString(R.string.test_connection)).performClick()
        compose.waitUntil(timeoutMillis = 1_500) {
            compose.onAllNodesWithText(context.getString(R.string.probe_timeout))
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertTrue(SystemClock.elapsedRealtime() - startedAtMs < 1_500)
    }

    @Test
    fun routingOffersBuiltInTtsWithoutCloudProfile() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repository = FakeSettingsRepository()
        compose.setContent {
            MaterialTheme {
                SettingsScreen(repository, ProviderProbe(OkHttpClient(), EmptyKeyStore()))
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.routing_title)).performClick()

        compose.onNodeWithText(context.getString(R.string.tts_builtin_local)).assertIsDisplayed()
    }

    @Test
    fun routingShowsReadyLocalTranslationModel() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repository = FakeSettingsRepository()
        compose.setContent {
            MaterialTheme {
                SettingsScreen(
                    repository,
                    ProviderProbe(OkHttpClient(), EmptyKeyStore()),
                    localTranslationModelState = LocalTranslationModelState.Ready,
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.routing_title)).performClick()

        compose.onNodeWithText(context.getString(R.string.local_translation_ready)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.manage_local_translation)).assertIsDisplayed()
    }

    @Test
    fun routingShowsLocalAsrFailureAndRetries() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        var attempts = 0
        compose.setContent {
            MaterialTheme {
                SettingsScreen(
                    FakeSettingsRepository(),
                    ProviderProbe(OkHttpClient(), EmptyKeyStore()),
                    localAsrModelState = LocalAsrModelState.Failed,
                    onPrepareLocalAsrModel = {
                        attempts++
                        Result.failure(IllegalStateException("offline"))
                    },
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.routing_title)).performClick()
        compose.onNodeWithText(context.getString(R.string.local_asr_failed)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.retry_local_asr)).performClick()

        compose.waitForIdle()
        assertEquals(1, attempts)
    }

    @Test
    fun terminologyPageShowsEntriesAndDisablesSyncInPrivacyMode() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        compose.setContent {
            MaterialTheme {
                SettingsScreen(
                    FakeSettingsRepository(),
                    ProviderProbe(OkHttpClient(), EmptyKeyStore()),
                    terminologyEntries = listOf(TerminologyUiEntry("Akasha", "阿卡夏")),
                    terminologySyncAvailable = true,
                    terminologySyncAllowed = false,
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.terminology_title)).performClick()

        compose.onNodeWithText("Akasha").assertIsDisplayed()
        compose.onNodeWithText("阿卡夏").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.terminology_sync_offline)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.sync_terminology)).assertIsNotEnabled()
    }

    @Test
    fun terminologyEditorSubmitsTrimmedSourceAndTarget() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        var saved: Triple<String?, String, String>? = null
        compose.setContent {
            MaterialTheme {
                SettingsScreen(
                    FakeSettingsRepository(),
                    ProviderProbe(OkHttpClient(), EmptyKeyStore()),
                    onSaveTerminology = { previous, source, target ->
                        saved = Triple(previous, source, target)
                        Result.success(Unit)
                    },
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.terminology_title)).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.add_terminology)).performClick()
        compose.onNodeWithText(context.getString(R.string.terminology_source)).performTextInput("  GPU  ")
        compose.onNodeWithText(context.getString(R.string.terminology_target)).performTextInput("  图形处理器  ")
        compose.onNodeWithText(context.getString(R.string.save)).performClick()

        compose.waitForIdle()
        assertEquals(Triple(null, "GPU", "图形处理器"), saved)
    }
}

private class FakeSettingsRepository : SettingsRepository {
    private val profiles = MutableStateFlow<List<ProviderProfile>>(emptyList())
    private val policy = MutableStateFlow<RoutingPolicy?>(null)

    override fun observeProfiles(): Flow<List<ProviderProfile>> = profiles
    override fun observeRoutingPolicy(): Flow<RoutingPolicy?> = policy
    override suspend fun upsert(profile: ProviderProfile, apiKey: String?): Result<ProviderProfile> {
        profiles.value = profiles.value.filterNot { it.uuid == profile.uuid } + profile
        return Result.success(profile)
    }
    override suspend fun delete(uuid: String): Result<Unit> {
        profiles.value = profiles.value.filterNot { it.uuid == uuid }
        return Result.success(Unit)
    }
    override suspend fun setRoutingPolicy(policy: RoutingPolicy): Result<Unit> {
        this.policy.value = policy
        return Result.success(Unit)
    }
    override fun getApiKey(apiKeyRef: String): String? = null
}

private class EmptyKeyStore : ApiKeyStore {
    override fun store(apiKey: String, reference: String?): String = reference.orEmpty()
    override fun get(reference: String): String? = null
    override fun delete(reference: String) = Unit
    override fun clear() = Unit
}
