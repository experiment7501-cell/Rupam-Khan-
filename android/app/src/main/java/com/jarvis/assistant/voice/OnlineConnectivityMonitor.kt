package com.jarvis.assistant.voice

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight ConnectivityManager network monitor for 100% online Gemini Live sessions.
 * Drives `isOnline` StateFlow and notifies the ViewModel when internet drops or restores
 * so Gemini Live resumes automatically without offline STT/TTS fallback engines.
 */
class OnlineConnectivityMonitor(
    appContext: Context,
    private val onConnectivityChanged: (Boolean) -> Unit
) {

    private val context = appContext.applicationContext
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _isOnline = MutableStateFlow(checkCurrentlyOnline())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val callbackRegistered = AtomicBoolean(false)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun checkCurrentlyOnline(): Boolean {
        val cm = connectivityManager ?: return true
        return try {
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    fun startMonitoring() {
        val cm = connectivityManager ?: return
        if (!callbackRegistered.compareAndSet(false, true)) return

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateOnline(true)
            }

            override fun onLost(network: Network) {
                val stillOnline = checkCurrentlyOnline()
                updateOnline(stillOnline)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                updateOnline(hasInternet)
            }
        }
        networkCallback = cb
        try {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {
            runCatching { cm.registerDefaultNetworkCallback(cb) }
        }
    }

    private fun updateOnline(online: Boolean) {
        val prev = _isOnline.value
        _isOnline.value = online
        if (prev != online) {
            onConnectivityChanged(online)
        }
    }

    fun release() {
        val cm = connectivityManager
        val cb = networkCallback
        if (cm != null && cb != null && callbackRegistered.getAndSet(false)) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
    }

    companion object {
        fun isNetworkOnline(context: Context): Boolean = runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(false)
    }
}
