package com.schmitzkr.grimreader.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks whether the device currently has an active network (Wi-Fi, cellular,
 * ethernet or VPN) and signals whenever connectivity comes back or switches
 * networks. Deliberately does not require [NetworkCapabilities.NET_CAPABILITY_VALIDATED]
 * so a self-hosted server on a LAN or VPN without public internet still counts as reachable.
 */
@Singleton
class NetworkMonitor @Inject constructor(private val context: Context) {
    private val manager: ConnectivityManager? =
        context.getSystemService(ConnectivityManager::class.java)

    private val _isOnline = MutableStateFlow(currentOnlineState())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _networkChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    /** Emits when a network becomes available or switches (e.g. cellular -> home Wi-Fi or VPN). */
    val networkChanged: SharedFlow<Unit> = _networkChanged.asSharedFlow()

    @Volatile private var started = false
    @Volatile private var lastNetwork: Network? = manager?.activeNetwork

    fun start() {
        if (started) return
        started = true
        val cm = manager ?: return
        lastNetwork = cm.activeNetwork
        _isOnline.value = hasNetwork(cm)
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val wasOnline = _isOnline.value
                    val changed = network != lastNetwork
                    lastNetwork = network
                    _isOnline.value = true
                    if (!wasOnline || changed) _networkChanged.tryEmit(Unit)
                }

                override fun onLost(network: Network) {
                    if (lastNetwork == network) lastNetwork = cm.activeNetwork
                    _isOnline.value = hasNetwork(cm)
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    val now = isUsable(capabilities)
                    val was = _isOnline.value
                    _isOnline.value = now
                    if (now && !was) _networkChanged.tryEmit(Unit)
                }
            })
        } catch (e: Exception) {
            // Fall back to assuming online if a ROM restricts network callbacks.
            Log.w(TAG, "Could not observe network state; assuming online", e)
            _isOnline.value = true
        }
    }

    private fun currentOnlineState(): Boolean = manager?.let(::hasNetwork) ?: true

    private fun hasNetwork(cm: ConnectivityManager): Boolean {
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return isUsable(caps)
    }

    private fun isUsable(caps: NetworkCapabilities): Boolean =
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)

    private companion object {
        const val TAG = "NetworkMonitor"
    }
}
