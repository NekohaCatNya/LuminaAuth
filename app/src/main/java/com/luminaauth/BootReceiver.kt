package com.luminaauth

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED
            && action != Intent.ACTION_LOCKED_BOOT_COMPLETED
            && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!PrefUtils.isAutoAuthEnabled(context)) return
        if (ServiceLaunch.startAutoLogin(context)) {
            LogBuffer.add("SVC", "boot svc=start action=$action")
        } else {
            LogBuffer.add("SVC", "boot svc=start_fail action=$action act=notify")
        }
    }
}
