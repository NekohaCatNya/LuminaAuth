package com.luminaauth

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager

class AutoLoginReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_TRIGGER_CHECK = "com.luminaauth.TRIGGER_CHECK"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val networkChanged = WifiManager.NETWORK_STATE_CHANGED_ACTION == action
        val suppChanged = WifiManager.SUPPLICANT_CONNECTION_CHANGE_ACTION == action
        val connectivityChanged = "android.net.conn.CONNECTIVITY_CHANGE" == action
        if (!networkChanged && !suppChanged && !connectivityChanged) return
        if (!PrefUtils.isAutoAuthEnabled(context)) return
        // ContextCompat.startForegroundService + ForegroundServiceStartNotAllowedException 降级通知
        ServiceLaunch.startAutoLogin(context, ACTION_TRIGGER_CHECK)
    }
}
