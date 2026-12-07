package dev.akasha.feature.pairing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PairingTokenTest {
    private val token = PairingToken(
        host = "192.168.1.20",
        port = 45_200,
        psk = PairingToken.newPsk(),
        targetLanguage = "en",
        deviceId = "pixel-a",
    )

    @Test
    fun `uri round trip preserves all fields`() {
        assertEquals(token, PairingToken.decode(PairingToken.encode(token)))
    }

    @Test
    fun `bare base64 token without uri prefix also decodes`() {
        val encoded = PairingToken.encode(token).removePrefix("akasha://pair?token=")
        assertEquals(token, PairingToken.decode(encoded))
    }

    @Test
    fun `malformed or wrong-version payloads decode to null`() {
        assertNull(PairingToken.decode("not a pairing uri"))
        assertNull(PairingToken.decode(""))
        assertNull(PairingToken.decode("akasha://pair?token="))
        val wrongVersion = PairingToken.encode(token.copy(v = token.v + 1))
        assertNull(PairingToken.decode(wrongVersion))
    }

    @Test
    fun `invalid host port or psk is rejected`() {
        assertNull(PairingToken.decode(PairingToken.encode(token.copy(host = ""))))
        assertNull(PairingToken.decode(PairingToken.encode(token.copy(port = 0))))
        assertNull(PairingToken.decode(PairingToken.encode(token.copy(psk = ""))))
    }

    @Test
    fun `toString never leaks the pre-shared key`() {
        val text = token.toString()
        assertTrue(text.contains("192.168.1.20"))
        assertTrue(!text.contains(token.psk))
    }

    @Test
    fun `generated psk is url-safe base64 of 32 random bytes`() {
        val psk = PairingToken.newPsk()
        assertNotNull(psk)
        assertTrue(psk.length >= 40)
        assertTrue(psk.none { it in "+/=" })
        assertTrue(psk != PairingToken.newPsk())
    }
}
