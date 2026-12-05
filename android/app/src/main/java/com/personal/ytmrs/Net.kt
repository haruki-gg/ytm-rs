package com.personal.ytmrs

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Whether there is a connection, and whether it is one that costs data. */
object Net {
    private var manager: ConnectivityManager? = null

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

            override fun onLost(network: Network) {
                online = false
            }
        })
    }

    fun metered(): Boolean = manager?.isActiveNetworkMetered == true
}
