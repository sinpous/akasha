package dev.akasha.core.common

import android.util.Log
import timber.log.Timber

/** Timber tree that strips structured secrets and verbose release logging. */
class SafeLogTree(private val release: Boolean) : Timber.DebugTree() {
    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        if (release && priority <= Log.DEBUG) return
        super.log(priority, tag, sanitize(message), t?.let { SanitizedThrowable(it) })
    }

    internal fun sanitize(message: String): String = SENSITIVE_FIELD.replace(message) { match ->
        "${match.groupValues[1]}=[REDACTED]"
    }

    private class SanitizedThrowable(source: Throwable) : Throwable(source::class.java.simpleName)

    private companion object {
        val SENSITIVE_FIELD = Regex(
            "(?i)\\b(apiKey|Authorization|text)\\b\\s*[:=]\\s*(?:Bearer\\s+)?(?:\\\"[^\\\"]*\\\"|'[^']*'|[^,;\\s}]+)",
        )
    }
}

object SafeLog {
    fun initialize(release: Boolean) {
        Timber.uprootAll()
        Timber.plant(SafeLogTree(release))
    }
}
