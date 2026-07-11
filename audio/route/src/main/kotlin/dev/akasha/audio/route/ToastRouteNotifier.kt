package dev.akasha.audio.route

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/** Main-thread user notification for an automatic phone-microphone fallback. */
class ToastRouteNotifier(context: Context) : RouteNotifier {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun headsetFallback() {
        mainHandler.post {
            Toast.makeText(appContext, R.string.headset_route_failed, Toast.LENGTH_LONG).show()
        }
    }
}
