package com.luminaauth

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * 统一读取当前 WiFi 的 SSID / WifiInfo。
 *
 * Android 10+ 的 WifiManager.connectionInfo 已废弃且在后台/新系统上经常返回
 * <unknown ssid>，这里改用 ConnectivityManager + NetworkCapabilities.transportInfo：
 * - API 29–32 需要 ACCESS_FINE_LOCATION；
 * - API 33+ 需要 NEARBY_WIFI_DEVICES；
 * - 两种情况都要求系统定位服务处于开启状态（否则 transportInfo 里的 SSID 会被打码）。
 */
object WifiSsidReader {

    data class Result(
        val ssid: String?,
        val wifiConnected: Boolean,
        val permissionDenied: Boolean,
        val locationOff: Boolean,
        val supplicantState: SupplicantState? = null,
    )

    fun normalizeSsid(raw: String?): String {
        if (raw == null) return ""
        var s = raw.trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length - 1)
        }
        if (s.equals("<unknown ssid>", ignoreCase = true)) return ""
        return s
    }

    /** API 33+ 用 NEARBY_WIFI_DEVICES，API 29–32 用 ACCESS_FINE_LOCATION。 */
    fun ssidPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }

    fun hasSsidPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, ssidPermission()) == PackageManager.PERMISSION_GRANTED

    fun isLocationServiceEnabled(context: Context): Boolean {
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm.isLocationEnabled
            else !lm.isProviderEnabled(LocationManager.GPS_PROVIDER).not() ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (_: Throwable) {
            true
        }
    }

    private fun wifiCapabilities(context: Context): Pair<ConnectivityManager, Pair<android.net.Network, NetworkCapabilities>?>? {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        var fallback: Pair<android.net.Network, NetworkCapabilities>? = null
        try {
            @Suppress("DEPRECATION")
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
                // 优先取当前默认/已验证的 WiFi 网络
                if (cm.activeNetwork == network) return cm to (network to caps)
                if (fallback == null) fallback = network to caps
            }
        } catch (_: Throwable) {
            return cm to null
        }
        return cm to fallback
    }

    /** 是否存在（未断开）的 WiFi 网络，不依赖定位权限。 */
    fun isWifiConnected(context: Context): Boolean = wifiCapabilities(context)?.second != null

    /**
     * 读取当前 WiFi 的原始 WifiInfo（来自 NetworkCapabilities.transportInfo，非废弃 connectionInfo）。
     * 权限/定位不满足时返回 null。
     */
    fun currentWifiInfo(context: Context): WifiInfo? {
        val pair = wifiCapabilities(context)?.second ?: return null
        if (!hasSsidPermission(context)) return null
        if (!isLocationServiceEnabled(context)) return null
        return try {
            @Suppress("DEPRECATION")
            pair.second.transportInfo as? WifiInfo
        } catch (_: Throwable) {
            null
        }
    }

    /** 返回带明确降级原因（无权/定位关闭）的读取结果。 */
    fun read(context: Context): Result {
        val pair = wifiCapabilities(context)?.second
            ?: return Result(null, false, false, false, null)
        val permissionOk = hasSsidPermission(context)
        val locationOk = isLocationServiceEnabled(context)
        if (!permissionOk) return Result(null, true, true, !locationOk, null)
        if (!locationOk) return Result(null, true, false, true, null)
        val info = try {
            @Suppress("DEPRECATION")
            pair.second.transportInfo as? WifiInfo
        } catch (_: Throwable) {
            null
        } ?: return Result(null, true, false, false, null)
        val ssid = normalizeSsid(info.ssid)
        val state = try { info.supplicantState } catch (_: Throwable) { null }
        return Result(ssid.ifEmpty { null }, true, false, false, state)
    }

    fun currentSsid(context: Context): String? = read(context).ssid
}
