package com.luminaauth.bridge

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.luminaauth.ui.SessionCapture

/**
 * 服务进程侧的会话抓取宿主。
 *
 * 自动认证失败时的 HAR 往往只有服务进程里才有；界面进程抓到的（用户点登录触发插件生成）
 * 归界面进程自己。导出时先读本进程，空了再问这里，避免 Issue 附件是空文件。
 */
class LuminaSessionProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        context?.let { appContext = it.applicationContext }
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        when (method) {
            SessionBridge.METHOD_HAS -> out.putBoolean("has", SessionCapture.hasEntries())
            SessionBridge.METHOD_HAR -> out.putString("har", SessionCapture.toHar())
            SessionBridge.METHOD_RESET -> {
                SessionCapture.reset(arg ?: "reset")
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
