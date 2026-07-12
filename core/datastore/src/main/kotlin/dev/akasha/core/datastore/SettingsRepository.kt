package dev.akasha.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.dataStoreFile
import dev.akasha.core.common.ProviderHeaderPolicy
import dev.akasha.core.datastore.proto.SettingsStateProto
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Observable settings and secure provider-profile persistence. */
interface SettingsRepository {
    /** Observes provider profiles without resolving their API keys. */
    fun observeProfiles(): Flow<List<ProviderProfile>>

    /** Observes the routing policy, or null until the user configures one. */
    fun observeRoutingPolicy(): Flow<RoutingPolicy?>

    /** Inserts or replaces a profile and stores [apiKey] outside DataStore when supplied. */
    suspend fun upsert(profile: ProviderProfile, apiKey: String? = null): Result<ProviderProfile>

    /** Deletes a profile and its referenced key. */
    suspend fun delete(uuid: String): Result<Unit>

    /** Replaces the routing policy. */
    suspend fun setRoutingPolicy(policy: RoutingPolicy): Result<Unit>

    /** Resolves an API key for a profile only at the point of use. */
    fun getApiKey(apiKeyRef: String): String?
}

class DataStoreSettingsRepository(
    private val dataStore: DataStore<SettingsStateProto>,
    private val apiKeyStore: ApiKeyStore,
) : SettingsRepository {
    override fun observeProfiles(): Flow<List<ProviderProfile>> =
        dataStore.data.map { state -> state.profilesList.map { it.toDomain() } }

    override fun observeRoutingPolicy(): Flow<RoutingPolicy?> =
        dataStore.data.map { state -> if (state.hasRoutingPolicy()) state.routingPolicy.toDomain() else null }

    override suspend fun upsert(profile: ProviderProfile, apiKey: String?): Result<ProviderProfile> = runCatching {
        require(ProviderHeaderPolicy.validate(profile.extraHeaders) == null) {
            "Provider profile contains invalid extra headers"
        }
        val keyReference = when {
            apiKey != null -> apiKeyStore.store(apiKey, profile.apiKeyRef)
            profile.apiKeyRef.isNotBlank() -> profile.apiKeyRef
            else -> ""
        }
        val storedProfile = profile.copy(apiKeyRef = keyReference)
        dataStore.updateData { state ->
            val profiles = state.profilesList
                .filterNot { it.uuid == storedProfile.uuid }
                .plus(storedProfile.toProto())
            state.toBuilder().clearProfiles().addAllProfiles(profiles).build()
        }
        storedProfile
    }

    override suspend fun delete(uuid: String): Result<Unit> = runCatching {
        val reference = dataStore.data.first().profilesList.firstOrNull { it.uuid == uuid }?.apiKeyRef
        dataStore.updateData { state ->
            state.toBuilder()
                .clearProfiles()
                .addAllProfiles(state.profilesList.filterNot { it.uuid == uuid })
                .build()
        }
        reference?.takeIf(String::isNotBlank)?.let(apiKeyStore::delete)
    }

    override suspend fun setRoutingPolicy(policy: RoutingPolicy): Result<Unit> = runCatching {
        dataStore.updateData { state -> state.toBuilder().setRoutingPolicy(policy.toProto()).build() }
        Unit
    }

    override fun getApiKey(apiKeyRef: String): String? = apiKeyStore.get(apiKeyRef)

    companion object {
        private const val FILE_NAME = "akasha_settings.pb"
        @Volatile private var singleton: DataStoreSettingsRepository? = null

        /** Creates the production repository for [context]. */
        fun create(
            context: Context,
            apiKeyStore: ApiKeyStore = EncryptedApiKeyStore.create(context.applicationContext),
        ): DataStoreSettingsRepository {
            singleton?.let { return it }
            val appContext = context.applicationContext
            return synchronized(this) {
                singleton ?: DataStoreSettingsRepository(
                    DataStoreFactory.create(
                        serializer = SettingsStateSerializer,
                        produceFile = { appContext.dataStoreFile(FILE_NAME) },
                    ),
                    apiKeyStore,
                ).also { singleton = it }
            }
        }
    }
}
