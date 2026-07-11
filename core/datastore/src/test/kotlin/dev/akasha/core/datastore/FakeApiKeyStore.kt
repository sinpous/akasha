package dev.akasha.core.datastore

import java.util.UUID

internal class FakeApiKeyStore : ApiKeyStore {
    val values = mutableMapOf<String, String>()

    override fun store(apiKey: String, reference: String?): String {
        require(apiKey.isNotBlank())
        val ref = reference?.takeIf(String::isNotBlank) ?: UUID.randomUUID().toString()
        values[ref] = apiKey
        return ref
    }

    override fun get(reference: String): String? = values[reference]

    override fun delete(reference: String) {
        values.remove(reference)
    }

    override fun clear() {
        values.clear()
    }
}
