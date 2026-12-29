package app.rcstext.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address

/** No Wi-Fi and no mobile data. Texts and calls can still work. */
@Suppress("DEPRECATION")
fun isOffline(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    if (manager.activeNetwork == null) return true
    // A VPN stays up without anything under it.
    return manager.allNetworks.mapNotNull(manager::getNetworkCapabilities)
        .none { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
}

/** Whether the home network can be right here: Wi-Fi or a cable, not mobile data. */
@Suppress("DEPRECATION")
fun isOnLocalNetwork(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    return manager.allNetworks.mapNotNull(manager::getNetworkCapabilities)
        .any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) }
}

/** Wi-Fi IPv4 address, or "" when there is no Wi-Fi. */
@Suppress("DEPRECATION")
fun wifiAddress(context: Context): String {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    return manager.allNetworks.asSequence()
        .filter { network ->
            val abilities = manager.getNetworkCapabilities(network)
            abilities != null && abilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !abilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
        .flatMap { manager.getLinkProperties(it)?.linkAddresses.orEmpty().asSequence() }
        .mapNotNull { (it.address as? Inet4Address)?.hostAddress }
        .firstOrNull().orEmpty()
}
