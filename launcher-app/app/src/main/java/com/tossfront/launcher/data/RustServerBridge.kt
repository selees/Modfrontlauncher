package com.tossfront.launcher.data

import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface

object RustServerBridge {
    private const val TAG = "RustServerBridge"
    const val DEFAULT_PORT = 8080

    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    @Volatile
    var isRunning: Boolean = false
        private set

    init {
        isNativeLoaded = runCatching {
            System.loadLibrary("frontserver")
            true
        }.onFailure { err ->
            Log.e(TAG, "Failed to load libfrontserver.so", err)
        }.getOrDefault(false)
    }

    @JvmStatic
    private external fun nativeStartServer(port: Int, dataDir: String, initialConfigJson: String): Boolean

    @JvmStatic
    private external fun nativePushState(stateJson: String)

    @JvmStatic
    private external fun nativeSyncConfig(configJson: String)

    @JvmStatic
    private external fun nativeSetBridgeAuthSession(sessionKey: String, cookie: String)

    @JvmStatic
    private external fun nativeSetHaCredentials(haUrl: String, haToken: String)

    @JvmStatic
    private external fun nativeWaitNextCommand(): String

    fun start(port: Int = DEFAULT_PORT, dataDir: String, initialConfigJson: String): Boolean {
        if (!isNativeLoaded) return false
        if (isRunning) return true
        val ok = runCatching {
            nativeStartServer(port, dataDir, initialConfigJson)
        }.onFailure { err ->
            Log.e(TAG, "nativeStartServer failed", err)
        }.getOrDefault(false)
        isRunning = ok
        return ok
    }

    fun pushState(stateJson: String) {
        if (!isRunning) return
        runCatching { nativePushState(stateJson) }
    }

    fun syncConfig(configJson: String) {
        if (!isRunning) return
        runCatching { nativeSyncConfig(configJson) }
    }

    fun setBridgeAuthSession(sessionKey: String, cookie: String) {
        if (!isRunning) return
        runCatching { nativeSetBridgeAuthSession(sessionKey, cookie) }
    }

    fun setHaCredentials(haUrl: String, haToken: String) {
        if (!isRunning) return
        runCatching { nativeSetHaCredentials(haUrl, haToken) }
    }

    fun waitNextCommand(): String {
        if (!isRunning) return ""
        return runCatching { nativeWaitNextCommand() }.getOrDefault("")
    }

    fun localIpv4Address(): String {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            for (iface in interfaces.toList()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            return ip
                        }
                    }
                }
            }
            "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }
}
