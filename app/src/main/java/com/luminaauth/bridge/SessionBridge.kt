package com.luminaauth.bridge

import android.content.Context
import android.net.Uri
import com.luminaauth.PrefUtils
import com.luminaauth.ui.SessionCapture

/** 会话抓取的跨进程读取：先看本进程，空了再去服务进程要。 */
object SessionBridge {
    const val AUTHORITY_SUFFIX = ".sessionbridge"

    const val METHOD_HAS = "session_has"
    const val METHOD_HAR = "session_har"
    const val METHOD_RESET = "session_reset"

    private fun uri(context: Context): Uri =
        Uri.parse("content://" + context.packageName + AUTHORITY_SUFFIX)

    /** 服务进程没在跑就别去唤醒它，本地没有会话就直接返回空。 */
    private fun remoteOk(context: Context): Boolean =
        !LogBridge.isServiceProcess() && PrefUtils.isServiceRunning(context)

    private fun remoteHas(context: Context): Boolean {
        if (!remoteOk(context)) return false
        return runCatching {
            context.contentResolver.call(uri(context), METHOD_HAS, null, null)?.getBoolean("has", false)
        }.getOrNull() ?: false
    }

    fun hasEntries(context: Context): Boolean =
        SessionCapture.hasEntries() || remoteHas(context)

    /**
     * 导出用 HAR：本进程有就用自己的（用户刚触发的抓取），否则回退服务进程的
     * （自动认证失败留下的那份）。两边都没有时返回 null，由调用方提示“没有可保存的会话”。
     */
    fun har(context: Context): String? {
        if (SessionCapture.hasEntries()) return SessionCapture.toHar()
        if (!remoteOk(context)) return null
        val remote = runCatching {
            context.contentResolver.call(uri(context), METHOD_HAR, null, null)?.getString("har")
        }.getOrNull()
        return remote?.takeIf { it.isNotBlank() }
    }

    /** 保存成功后清空，避免常驻进程长期留 HAR 副本。 */
    fun reset(context: Context, summary: String = "saved") {
        SessionCapture.reset(summary)
        if (!remoteOk(context)) return
        runCatching { context.contentResolver.call(uri(context), METHOD_RESET, summary, null) }
    }
}
