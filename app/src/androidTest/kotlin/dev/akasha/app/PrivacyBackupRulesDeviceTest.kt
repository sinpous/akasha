package dev.akasha.app

import android.content.Context
import androidx.annotation.XmlRes
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.akasha.engine.translation.GlossaryEntry
import dev.akasha.engine.translation.TerminologyRepository
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class PrivacyBackupRulesDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun telemetryConsentIsExcludedFromBackupAndDeviceTransfer() {
        assertTrue(hasExclusion(R.xml.backup_rules, "sharedpref", "privacy.xml", requiredCount = 1))
        assertTrue(hasExclusion(R.xml.data_extraction_rules, "sharedpref", "privacy.xml", requiredCount = 2))
    }

    @Test
    fun glossaryCredentialAndLocalFileAreOutsideBackup() = runBlocking {
        assertTrue(hasExclusion(R.xml.backup_rules, "sharedpref", "akasha_api_keys.xml", requiredCount = 1))
        assertTrue(hasExclusion(R.xml.data_extraction_rules, "sharedpref", "akasha_api_keys.xml", requiredCount = 2))
        val file = File(context.noBackupFilesDir, "test-terminology/glossary.json")
        try {
            val entries = TerminologyRepository(file).upsert(GlossaryEntry("GPU", "图形处理器", 1))
            assertEquals(1, entries.size)
            assertTrue(file.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator))
            assertTrue(file.isFile)
        } finally {
            file.parentFile?.deleteRecursively()
        }
    }

    private fun hasExclusion(
        @XmlRes resource: Int,
        domain: String,
        path: String,
        requiredCount: Int,
    ): Boolean {
        var matches = 0
        context.resources.getXml(resource).use { parser ->
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG &&
                    parser.name == "exclude" &&
                    parser.getAttributeValue(null, "domain") == domain &&
                    parser.getAttributeValue(null, "path") == path
                ) {
                    matches++
                }
                parser.next()
            }
        }
        return matches == requiredCount
    }
}
