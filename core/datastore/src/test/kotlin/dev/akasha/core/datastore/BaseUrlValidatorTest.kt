package dev.akasha.core.datastore

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class BaseUrlValidatorTest {
    @Test
    fun `explicit test host can opt into cleartext without weakening defaults`() {
        val url = "http://test-gateway.example:3001/v1"

        assertInstanceOf(BaseUrlValidation.Invalid::class.java, BaseUrlValidator.validate(url))
        assertInstanceOf(
            BaseUrlValidation.Valid::class.java,
            BaseUrlValidator.validate(url, setOf("test-gateway.example")),
        )
    }

    @Test
    fun `documented HTTPS providers are valid`() {
        assertInstanceOf(BaseUrlValidation.Valid::class.java, BaseUrlValidator.validate("https://api.openai.com/v1"))
        assertInstanceOf(BaseUrlValidation.Valid::class.java, BaseUrlValidator.validate("https://api.deepseek.com/v1"))
        assertInstanceOf(
            BaseUrlValidation.Valid::class.java,
            BaseUrlValidator.validate("https://open.bigmodel.cn/api/paas/v4/"),
        )
    }

    @Test
    fun `localhost loopback and private HTTP providers are valid`() {
        listOf(
            "http://localhost:11434/v1",
            "http://127.0.0.1:11434/v1",
            "http://10.1.2.3/v1",
            "http://172.16.0.1/custom/v1",
            "http://172.31.255.255/v1",
            "http://192.168.1.2/v1",
            "http://[::1]/v1",
            "http://[fd00::1]/v1",
        ).forEach { url ->
            assertInstanceOf(BaseUrlValidation.Valid::class.java, BaseUrlValidator.validate(url), url)
        }
    }

    @Test
    fun `public HTTP is rejected`() {
        assertInvalid("http://example.com/v1", BaseUrlError.INSECURE_HTTP)
        assertInvalid("http://8.8.8.8/v1", BaseUrlError.INSECURE_HTTP)
        assertInvalid("http://172.32.0.1/v1", BaseUrlError.INSECURE_HTTP)
    }

    @Test
    fun `versioned api suffix is required and never added implicitly`() {
        assertInvalid("https://example.com", BaseUrlError.MISSING_VERSION_SUFFIX)
        assertInvalid("https://example.com/api", BaseUrlError.MISSING_VERSION_SUFFIX)
        assertInvalid("https://example.com/v0", BaseUrlError.MISSING_VERSION_SUFFIX)
        assertInstanceOf(BaseUrlValidation.Valid::class.java, BaseUrlValidator.validate("https://example.com/v1/"))
        assertInstanceOf(BaseUrlValidation.Valid::class.java, BaseUrlValidator.validate("https://example.com/v10"))
    }

    @Test
    fun `malformed URLs and URL parameters are rejected`() {
        assertInvalid("not a url", BaseUrlError.MALFORMED)
        assertInvalid("https://user:secret@example.com/v1", BaseUrlError.MALFORMED)
        assertInvalid("https://example.com/v1?token=x", BaseUrlError.QUERY_OR_FRAGMENT)
        assertInvalid("https://example.com/v1#fragment", BaseUrlError.QUERY_OR_FRAGMENT)
    }

    private fun assertInvalid(url: String, expected: BaseUrlError) {
        val result = BaseUrlValidator.validate(url) as BaseUrlValidation.Invalid
        assertEquals(expected, result.reason)
    }
}
