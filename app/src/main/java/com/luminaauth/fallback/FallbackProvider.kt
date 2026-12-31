package com.luminaauth.fallback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.luminaauth.LogBuffer

/**
 * :autologin 进程内的 WebView 兜底桥（exported=false，同 UID 的 :webview 进程可访问）。
 * 接口：getRequest / getState / reportResult / appendLog / isCancelled / markRunning / cancel。
 * 只按 requestId 取内存里的 active 请求，不接受任意文件/Intent 传密码。
 */
class FallbackProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        appContext = context?.applicationContext
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        val rid = extras?.getString("requestId") ?: arg.orEmpty()
        when (method) {
            FallbackProtocol.METHOD_GET_REQUEST -> {
                val p = PendingFallbackStore.get(rid)
                if (p == null) {
                    out.putBoolean("ok", false)
                } else {
                    out.putBoolean("ok", true)
                    out.putString("json", p.request.toJson())
                }
            }
            FallbackProtocol.METHOD_GET_STATE -> {
                val p = PendingFallbackStore.get(rid)
                out.putString("state", p?.state ?: "NONE")
                out.putBoolean("cancelled", p?.cancelled ?: true)
            }
            FallbackProtocol.METHOD_IS_CANCELLED -> {
                val p = PendingFallbackStore.get(rid)
                out.putBoolean("cancelled", p?.cancelled ?: true)
            }
            FallbackProtocol.METHOD_MARK_RUNNING -> {
                out.putBoolean("ok", PendingFallbackStore.markRunning(rid))
            }
            FallbackProtocol.METHOD_REPORT_RESULT -> {
                val stage = extras?.getString("stage") ?: "headless"
                val code = extras?.getString("code") ?: ""
                val detail = extras?.getString("detail") ?: ""
                val selectorHit = extras?.getBoolean("selectorHit", false) ?: false
                val ok = PendingFallbackStore.report(rid, stage, code, detail, selectorHit)
                out.putBoolean("ok", ok)
            }
            FallbackProtocol.METHOD_CANCEL -> {
                val reason = extras?.getString("reason") ?: FallbackProtocol.Code.USER_CANCEL
                out.putBoolean("ok", PendingFallbackStore.cancel(rid, reason))
            }
            FallbackProtocol.METHOD_APPEND_LOG -> {
                val msg = extras?.getString("msg").orEmpty()
                if (msg.isNotEmpty()) LogBuffer.add("FALLBACK", msg.take(480))
                out.putBoolean("ok", true)
            }
            else -> out.putBoolean("ok", false)
        }
        return out
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        private var appContext: Context? = null
    }
}
