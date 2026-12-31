package com.luminaauth

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import android.annotation.SuppressLint

/**
 * 统一启动 :autologin 前台服务：走 ContextCompat.startForegroundService，
 * 捕获 Android 12+ 的 ForegroundServiceStartNotAllowedException 并降级为通知让用户点开应用恢复。
 */
object ServiceLaunch {
    private const val CHANNEL_ID = "service_start_blocked"
    private const val NOTIFY_ID = 2003

    fun startAutoLogin(context: Context, action: String? = null, reason: String? = null): Boolean {
        val svc = Intent(context, AutoLoginService::class.java).setPackage(context.packageName)
        if (action != null) svc.action = action
        if (reason != null) svc.putExtra("reason", reason)
        return try {
            ContextCompat.startForegroundService(context, svc)
            true
        } catch (e: Exception) {
            if (isStartNotAllowed(e)) {
                LogBuffer.add("SVC", "start_blocked fgs_not_allowed act=notify")
                notifyStartBlocked(context)
            } else {
                LogBuffer.add("SVC", "start_fail err=${e.message}")
            }
            false
        }
    }

    private fun isStartNotAllowed(e: Exception): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        return runCatching { isStartNotAllowedApi31(e) }.getOrDefault(false)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    private fun isStartNotAllowedApi31(e: Exception): Boolean =
        e is android.app.ForegroundServiceStartNotAllowedException

    /** 后台不允许启动前台服务时，发一条可点击通知作为降级入口。 */
    @SuppressLint("MissingPermission")
    fun notifyStartBlocked(context: Context) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "后台认证服务提醒", NotificationManager.IMPORTANCE_DEFAULT)
                    )
                }
            }
            val pi = PendingIntent.getActivity(
                context, 2003,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle("校园网自动认证服务未启动")
                .setContentText("系统限制了后台启动，点此打开应用恢复自动认证")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(NOTIFY_ID, n)
        } catch (_: Throwable) {}
    }
}
