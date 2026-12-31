package app.raff.mesh

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** «فيه نت؟» — الشرط الوحيد اللي بيسمح بمحاولة رفع. */
object Network {
    fun up(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
