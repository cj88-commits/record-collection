package com.recordcollection.app.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * Observes network connectivity and exposes it as [StateFlow]s.
 *
 * "Online" means a real connection: Wi-Fi or Ethernet, or mobile data that Android has confirmed
 * reaches the internet. VPNs are excluded. A VPN (for example Tailscale) stays "up" with
 * internet capability even when the connection underneath it is gone (flight mode, no signal), so
 * counting it would make the app believe it is online when it is not.
 *
 * Requires [android.Manifest.permission.ACCESS_NETWORK_STATE].
 */
class ConnectivityMonitor(context: Context) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private data class Snapshot(val online: Boolean, val unmetered: Boolean)

    /** True while a validated, non-VPN network with internet is available. */
    val isOnline: StateFlow<Boolean>

    /** True while that connection is Wi-Fi or Ethernet (not mobile data). */
    val isOnWifi: StateFlow<Boolean>

    private val _isOnline: MutableStateFlow<Boolean>
    private val _isOnWifi: MutableStateFlow<Boolean>

    init {
        val initial = snapshot()
        _isOnline = MutableStateFlow(initial.online)
        _isOnWifi = MutableStateFlow(initial.unmetered)
        isOnline = _isOnline.asStateFlow()
        isOnWifi = _isOnWifi.asStateFlow()
        startListening()
    }

    private fun startListening() {
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh("available")

            // The lost network may still be listed for a moment; leave it out.
            override fun onLost(network: Network) = refresh("lost", excluding = network)

            // Validation (and so "really online") arrives later as a capabilities change.
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                refresh("capabilities")
        }

        runCatching {
            connectivityManager.registerNetworkCallback(request, callback)
        }.onFailure {
            Timber.tag("[Sync]").e(it, "Failed to register network callback")
        }
    }

    /** Recomputes both flags from every network, not from whichever one just changed. */
    private fun refresh(why: String, excluding: Network? = null) {
        val s = snapshot(excluding)
        if (s.online != _isOnline.value || s.unmetered != _isOnWifi.value) {
            Timber.tag("[Sync]").d("Network %s — online=%b wifi=%b", why, s.online, s.unmetered)
        }
        _isOnline.value = s.online
        _isOnWifi.value = s.unmetered
    }

    private fun snapshot(excluding: Network? = null): Snapshot {
        var online = false
        var unmetered = false
        for (network in connectivityManager.allNetworks) {
            if (network == excluding) continue
            val caps = connectivityManager.getNetworkCapabilities(network) ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue   // up even with nothing beneath it
            val local = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            // Mobile data must be confirmed as really reaching the internet. Wi-Fi/Ethernet counts even
            // when Android hasn't confirmed internet, because a server on the home network can be
            // reached over a LAN that has no internet at all.
            if (!local && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) continue
            online = true
            if (local) unmetered = true
        }
        return Snapshot(online, unmetered)
    }
}
