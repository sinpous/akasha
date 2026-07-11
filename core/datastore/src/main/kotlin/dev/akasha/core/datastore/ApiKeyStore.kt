package dev.akasha.core.datastore

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.UUID

/** Isolated storage for API keys; settings persist only the returned reference. */
interface ApiKeyStore {
    /** Stores [apiKey], reusing [reference] when supplied, and returns its opaque reference. */
    fun store(apiKey: String, reference: String? = null): String

    /** Returns the key for [reference], or null when it has been removed. */
    fun get(reference: String): String?

    /** Removes one key. */
    fun delete(reference: String)

    /** Removes every stored key. */
    fun clear()
}

/** Android Keystore-backed [ApiKeyStore] using encrypted shared preferences. */
class EncryptedApiKeyStore private constructor(
    private val preferences: SharedPreferences,
) : ApiKeyStore {
    override fun store(apiKey: String, reference: String?): String {
        require(apiKey.isNotBlank()) { "API key must not be blank" }
        val keyReference = reference?.takeIf(String::isNotBlank) ?: UUID.randomUUID().toString()
        check(preferences.edit().putString(keyReference, apiKey).commit()) { "Unable to persist API key" }
        return keyReference
    }

    override fun get(reference: String): String? = preferences.getString(reference, null)

    override fun delete(reference: String) {
        check(preferences.edit().remove(reference).commit()) { "Unable to remove API key" }
    }

    override fun clear() {
        check(preferences.edit().clear().commit()) { "Unable to clear API keys" }
    }

    companion object {
        const val FILE_NAME = "akasha_api_keys"

        /** Creates the production encrypted store. */
        fun create(context: Context): EncryptedApiKeyStore {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val preferences = EncryptedSharedPreferences.create(
                context,
                FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
            return EncryptedApiKeyStore(preferences)
        }
    }
}
