package dev.akasha.app

import android.content.Context
import androidx.annotation.XmlRes
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class PrivacyBackupRulesDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun telemetryConsentIsExcludedFromBackupAndDeviceTransfer() {
        assertTrue(hasPrivacyExclusion(R.xml.backup_rules, requiredCount = 1))
        assertTrue(hasPrivacyExclusion(R.xml.data_extraction_rules, requiredCount = 2))
    }

    private fun hasPrivacyExclusion(@XmlRes resource: Int, requiredCount: Int): Boolean {
        var matches = 0
        context.resources.getXml(resource).use { parser ->
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG &&
                    parser.name == "exclude" &&
                    parser.getAttributeValue(null, "domain") == "sharedpref" &&
                    parser.getAttributeValue(null, "path") == "privacy.xml"
                ) {
                    matches++
                }
                parser.next()
            }
        }
        return matches == requiredCount
    }
}
