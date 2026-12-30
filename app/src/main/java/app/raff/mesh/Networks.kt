package app.raff.mesh

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Which networks this phone is on right now. */
class Networks(context: Context) {
    private val _online = MutableStateFlow(false)
    /** The internet answers, over Wi-Fi or mobile data. */
    val online: StateFlow<Boolean> = _online

    private class Joined(val network: Network, val address: String?)
    @Volatile private var joined: Joined? = null

    init {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                _online.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            override fun onLost(network: Network) {
                _online.value = false
            }
        })
        // A hall's Wi-Fi without internet still joins two phones, so this does not ask for internet.
        val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        manager.registerNetworkCallback(wifi, object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                joined = Joined(network, properties.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress)
            }
            override fun onLost(network: Network) {
                if (joined?.network == network) joined = null
            }
        })
    }

    /** This phone's address on the Wi-Fi it joined, or on the hotspot it runs. */
    fun wifiAddress(): String? = joined?.address ?: hotspotAddress()

    /** Goes out over Wi-Fi even when Android prefers mobile data because that Wi-Fi has no internet. */
    fun dial(): Socket = joined?.network?.socketFactory?.createSocket() ?: Socket()

    private fun hotspotAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && HOTSPOT.containsMatchIn(it.name) }
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }?.hostAddress
    } catch (_: SocketException) {
        null
    }

    private companion object {
        val HOTSPOT = Regex("^(ap|swlan|softap|wlan)")
    }
}
