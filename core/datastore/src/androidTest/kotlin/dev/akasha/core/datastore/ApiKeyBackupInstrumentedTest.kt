package dev.akasha.core.datastore

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ApiKeyBackupInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var store: ApiKeyStore

    @Before
    fun setUp() {
        store = EncryptedApiKeyStore.create(context)
        store.clear()
    }

    @After
    fun tearDown() {
        store.clear()
    }

    @Test
    fun plaintextKeyDoesNotExistInApplicationFiles() {
        val secret = "instrumented-plaintext-key-never-persist"
        store.store(secret)

        val leaked = context.dataDir.walkTopDown()
            .filter(File::isFile)
            .filterNot { it.path.contains("code_cache") }
            .any { file -> runCatching { file.readBytes().decodeToString().contains(secret) }.getOrDefault(false) }

        assertFalse("Plaintext API key found in application files", leaked)
    }
}
