package com.tossfront.launcher.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager

class WifiMonitor(private val context: Context) {
    @Suppress("DEPRECATION")
    fun currentWifiName(): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (!onWifi) {
            return if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) {
                "유선 네트워크"
            } else {
                "Wi-Fi 미연결"
            }
        }

        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val ssid = wm?.connectionInfo?.ssid?.trim()?.removeSurrounding("\"")
        return when {
            ssid.isNullOrBlank() || ssid.equals("<unknown ssid>", ignoreCase = true) -> "Wi-Fi 연결됨"
            else -> ssid
        }
    }
}
