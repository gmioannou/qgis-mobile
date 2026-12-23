package org.qgisplatform.mobile.map

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** One foreground fix on request; all subscriptions end on success, timeout, or navigation. */
internal suspend fun currentDeviceLocation(context: Context): Location? = withTimeoutOrNull(20_000) {
    val manager = context.getSystemService(LocationManager::class.java)
    val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    if (!fine && !coarse) return@withTimeoutOrNull null
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .filter { (fine || it != LocationManager.GPS_PROVIDER) && manager.isProviderEnabled(it) }
    if (providers.isEmpty()) return@withTimeoutOrNull null
    suspendCancellableCoroutine { continuation ->
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                manager.removeUpdates(this)
                if (continuation.isActive) continuation.resume(location)
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Legacy Android callback")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        continuation.invokeOnCancellation { manager.removeUpdates(listener) }
        try {
            providers.forEach { manager.requestLocationUpdates(it, 0L, 0f, listener, Looper.getMainLooper()) }
        } catch (_: SecurityException) {
            manager.removeUpdates(listener)
            if (continuation.isActive) continuation.resume(null)
        } catch (_: IllegalArgumentException) {
            manager.removeUpdates(listener)
            if (continuation.isActive) continuation.resume(null)
        }
    }
}
