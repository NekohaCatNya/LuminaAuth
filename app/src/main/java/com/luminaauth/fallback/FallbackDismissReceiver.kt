package com.luminaauth.fallback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.luminaauth.LogBuffer

/** 通知上的「忽略」：取消当前等待中的兜底请求，5 分钟内未处理也会走同一取消路径。 */
class FallbackDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        if (intent?.action != FallbackProtocol.ACTION_DISMISS) return
        val rid = intent.getStringExtra(FallbackProtocol.EXTRA_REQUEST_ID).orEmpty()
        PendingFallbackStore.cancel(rid, FallbackProtocol.Code.USER_CANCEL)
        FallbackNotifications.cancel(ctx)
        LogBuffer.add("FALLBACK", "rid=$rid stage=wait_user result=CANCELLED reason=USER_CANCEL")
    }
}
