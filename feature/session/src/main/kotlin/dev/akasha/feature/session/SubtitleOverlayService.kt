package dev.akasha.feature.session

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

object OverlayPermission {
    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))

    fun openSettings(context: Context) {
        context.startActivity(settingsIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Optional, non-interactive subtitle overlay; it is never started without explicit system permission. */
class SubtitleOverlayService : Service() {
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }
    private var subtitle: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
        if (text.isBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val view = subtitle ?: createView().also { subtitle = it }
        view.text = text
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        subtitle?.let { runCatching { windowManager.removeView(it) } }
        subtitle = null
        super.onDestroy()
    }

    private fun createView(): TextView = TextView(this).apply {
        setTextColor(Color.WHITE)
        setBackgroundColor(0xD9202428.toInt())
        textSize = 18f
        setPadding(24, 14, 24, 14)
        maxLines = 3
        gravity = Gravity.CENTER
        windowManager.addView(
            this,
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                verticalMargin = 0.08f
            },
        )
    }

    companion object {
        private const val EXTRA_TEXT = "translation"

        fun show(context: Context, text: String): Boolean {
            if (!Settings.canDrawOverlays(context) || text.isBlank()) return false
            context.startService(Intent(context, SubtitleOverlayService::class.java).putExtra(EXTRA_TEXT, text))
            return true
        }

        fun hide(context: Context) {
            context.stopService(Intent(context, SubtitleOverlayService::class.java))
        }
    }
}
