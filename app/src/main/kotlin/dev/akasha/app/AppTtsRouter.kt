package dev.akasha.app

import android.content.Context
import dev.akasha.audio.player.TtsPlaybackController
import dev.akasha.audio.player.TtsPlaybackRoute
import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.BuiltInTtsProviderIds
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import dev.akasha.core.model.VoiceSpec
import dev.akasha.provider.api.TtsProvider
import dev.akasha.provider.localtts.DefaultTtsModels
import dev.akasha.provider.localtts.HttpTtsModelInstaller
import dev.akasha.provider.localtts.LocalTtsProvider
import dev.akasha.provider.openai.OpenAiTtsProvider
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Keeps playback routes synchronized with persisted TTS and privacy settings. */
internal class AppTtsRouter(
    context: Context,
    private val settings: SettingsRepository,
    private val playback: TtsPlaybackController,
    private val systemProvider: TtsProvider,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val allowedCleartextHosts: Set<String> = emptySet(),
) : Closeable {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val started = AtomicBoolean(false)
    private val localProvider = lazy {
        LocalTtsProvider(
            HttpTtsModelInstaller(appContext.filesDir),
            DefaultTtsModels.MeloZhEn,
        )
    }
    private var observationJob: Job? = null
    private var cloudProviders = emptyList<OpenAiTtsProvider>()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        observationJob = scope.launch {
            combine(settings.observeProfiles(), settings.observeRoutingPolicy()) { profiles, policy -> profiles to policy }
                .distinctUntilChanged()
                .collect { (profiles, policy) -> rebuild(profiles, policy) }
        }
    }

    @Synchronized
    override fun close() {
        observationJob?.cancel()
        observationJob = null
        scope.cancel()
        cloudProviders.forEach(OpenAiTtsProvider::close)
        cloudProviders = emptyList()
        if (localProvider.isInitialized()) localProvider.value.close()
    }

    @Synchronized
    private fun rebuild(profiles: List<ProviderProfile>, policy: RoutingPolicy?) {
        val newCloudProviders = mutableListOf<OpenAiTtsProvider>()
        val routes = TtsRoutePlanner.plan(profiles, policy).mapNotNull { route ->
            when (route.type) {
                PlannedTtsType.System -> TtsPlaybackRoute(systemProvider, SYSTEM_ENGLISH_VOICE)
                PlannedTtsType.Local -> TtsPlaybackRoute(localProvider.value, LOCAL_BILINGUAL_VOICE)
                PlannedTtsType.Cloud -> {
                    val profile = route.profile ?: return@mapNotNull null
                    val config = profile.toOpenAiConfig(settings, allowedCleartextHosts) ?: return@mapNotNull null
                    OpenAiTtsProvider(profile.uuid, config).also(newCloudProviders::add).let { provider ->
                        TtsPlaybackRoute(
                            provider,
                            VoiceSpec(
                                id = profile.ttsVoice.orEmpty(),
                                displayName = profile.ttsVoice ?: profile.displayName,
                                language = "en-US",
                            ),
                        )
                    }
                }
            }
        }
        playback.setRoutes(routes)
        val oldCloudProviders = cloudProviders
        cloudProviders = newCloudProviders
        oldCloudProviders.forEach(OpenAiTtsProvider::close)
    }

    private companion object {
        val SYSTEM_ENGLISH_VOICE = VoiceSpec("system-en", "System English", "en-US")
        val LOCAL_BILINGUAL_VOICE = VoiceSpec("bilingual-default", "Bilingual VITS", "zh-Hans,en")
    }
}

internal enum class PlannedTtsType { Local, System, Cloud }

internal data class PlannedTtsRoute(
    val type: PlannedTtsType,
    val profile: ProviderProfile? = null,
)

/** Pure route planner used by both runtime privacy enforcement and unit tests. */
internal object TtsRoutePlanner {
    fun plan(profiles: List<ProviderProfile>, policy: RoutingPolicy?): List<PlannedTtsRoute> {
        if (policy == null) return listOf(PlannedTtsRoute(PlannedTtsType.System))
        val enabledTtsProfiles = profiles
            .filter { it.enabled && ProviderKind.TTS in it.kinds }
            .associateBy(ProviderProfile::uuid)
        val primary = when (policy.ttsPrimary) {
            BuiltInTtsProviderIds.LOCAL -> PlannedTtsRoute(PlannedTtsType.Local)
            BuiltInTtsProviderIds.SYSTEM -> PlannedTtsRoute(PlannedTtsType.System)
            else -> enabledTtsProfiles[policy.ttsPrimary]?.let { PlannedTtsRoute(PlannedTtsType.Cloud, it) }
        }
        val routes = buildList {
            if (policy.offlineOnly) {
                add(
                    when (primary?.type) {
                        PlannedTtsType.Local, PlannedTtsType.System -> checkNotNull(primary)
                        PlannedTtsType.Cloud, null -> PlannedTtsRoute(PlannedTtsType.Local)
                    },
                )
            } else if (primary != null) {
                add(primary)
            }
            if (policy.ttsFallbackToSystem && none { it.type == PlannedTtsType.System }) {
                add(PlannedTtsRoute(PlannedTtsType.System))
            }
        }
        return routes.distinctBy { it.type to it.profile?.uuid }
    }
}
