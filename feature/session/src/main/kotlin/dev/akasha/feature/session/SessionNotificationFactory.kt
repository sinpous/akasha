package dev.akasha.feature.session

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import dev.akasha.engine.pipeline.SessionUtterance

/** Builds a compact latest-translation notification with expanded bilingual context. */
class SessionNotificationFactory(
    private val context: Context,
    private val channelId: String,
) {
    fun build(latest: SessionUtterance?, contentIntent: PendingIntent): Notification {
        val source = latest?.utterance?.sourceText.orEmpty()
        val translation = latest?.utterance?.translatedText.orEmpty()
        val expanded = listOf(source, translation).filter(String::isNotBlank).joinToString("\n")
        return Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(context.getString(R.string.session_title))
            .setContentText(translation.ifBlank { context.getString(R.string.session_active) })
            .setStyle(Notification.BigTextStyle().bigText(expanded.ifBlank { context.getString(R.string.session_active) }))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .build()
    }
}
