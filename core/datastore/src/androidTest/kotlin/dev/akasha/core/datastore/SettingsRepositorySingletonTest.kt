package dev.akasha.core.datastore

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsRepositorySingletonTest {
    @Test
    fun repeatedProductionCreationReturnsProcessSingleton() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        val first = DataStoreSettingsRepository.create(context)
        val second = DataStoreSettingsRepository.create(context)

        assertSame(first, second)
    }
}
