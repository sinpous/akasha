package dev.akasha.provider.localasr

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Android network policy that defaults large model downloads to Wi-Fi. */
class AndroidModelDownloadPolicy(
    context: Context,
    private val wifiOnly: Boolean = true,
) : ModelDownloadPolicy {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override fun canDownload(): Boolean {
        val network = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return false
        return !wifiOnly || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
}
