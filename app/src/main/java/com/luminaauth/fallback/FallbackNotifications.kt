package com.luminaauth.fallback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** WebView 兜底 C 的等待用户通知（点开只带 requestId，忽略走广播）。 */
object FallbackNotifications {
    private const val CHANNEL_ID = "webview_fallback_wait"
    private const val NOTIFY_ID = 2005

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "需要手动完成认证", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    fun showWaiting(context: Context, requestId: String): Boolean {
        try {
            val manager = NotificationManagerCompat.from(context)
            if (!manager.areNotificationsEnabled()) return false
            ensureChannel(context)
            val open = PendingIntent.getActivity(
                context, requestId.hashCode(),
                Intent(context, WebViewFallbackActivity::class.java)
                    .putExtra(FallbackProtocol.EXTRA_REQUEST_ID, requestId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val dismiss = PendingIntent.getBroadcast(
                context, requestId.hashCode() + 1,
                Intent(context, FallbackDismissReceiver::class.java)
                    .setAction(FallbackProtocol.ACTION_DISMISS)
                    .putExtra(FallbackProtocol.EXTRA_REQUEST_ID, requestId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle("需要你完成校园网认证")
                .setContentText("自动登录未完成，点此打开认证页面提交账号密码")
                .setContentIntent(open)
                .addAction(0, "忽略", dismiss)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOnlyAlertOnce(true)
                .build()
            manager.notify(NOTIFY_ID, n)
            return true
        } catch (_: Throwable) {
            return false
        }
    }

    fun cancel(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFY_ID)
        } catch (_: Throwable) {}
    }
}
