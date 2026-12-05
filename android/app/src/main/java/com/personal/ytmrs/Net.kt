package com.personal.ytmrs

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Whether there is a connection, and whether it is one that costs data. */
object Net {
    private var manager: ConnectivityManager? = null
    private var wasFree = false

    var online by mutableStateOf(true)
        private set

    fun init(context: Context) {
        if (manager != null) return
        val m = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        manager = m
        online = m.activeNetwork != null
        m.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                online = true
            }

            /** Back on Wi-Fi (or on any network, if downloads may use it): what waited goes on. */
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val free = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                if (free != wasFree) {
                    wasFree = free
                    if (free) Handler(Looper.getMainLooper()).post { Downloads.resumePending() }
                }
            }

            override fun onLost(network: Network) {
                wasFree = false
                online = false
            }
        })
    }

    fun metered(): Boolean = manager?.isActiveNetworkMetered == true
}
