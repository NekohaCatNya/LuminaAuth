package com.luminaauth.bridge

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.luminaauth.LogBuffer

/**
 * 服务进程内的日志宿主：日志环形缓冲只在这里写、只在这里读，
 * 界面进程用 call("log_range", start, count) 按游标拉取。
 *
 * 之所以放在 :autologin：服务进程才是日志的真正生产者（认证、网络、插件），
 * 界面进程只是消费者，这样界面被杀掉也不影响日志的连续性。
 */
class LuminaLogProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        val ctx = context ?: return false
        appContext = ctx.applicationContext
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        when (method) {
            LogBridge.METHOD_BOUNDS -> {
                val b = LogBuffer.bounds()
                out.putLong("first", b.getOrElse(0) { 0L })
                out.putLong("last", b.getOrElse(1) { 0L })
            }
            LogBridge.METHOD_RANGE -> {
                val start = extras?.getLong("start", 0L) ?: 0L
                var count = extras?.getInt("count", 0) ?: 0
                // 单次事务有大小上限，服务侧再兜一层，避免超长行把 Binder 撑爆。
                if (count > MAX_RANGE) count = MAX_RANGE
                out.putString("text", LogBuffer.range(start, count))
            }
            LogBridge.METHOD_ALL -> out.putString("text", LogBuffer.getAllText())
            LogBridge.METHOD_CLEAR -> LogBuffer.clearAll()
            LogBridge.METHOD_APPEND -> {
                val payload = extras?.getString("text")
                if (!payload.isNullOrEmpty()) {
                    for (line in payload.split('\n')) {
                        if (line.isNotEmpty()) LogBuffer.addRaw(line)
                    }
                }
                out.putBoolean("ok", true)
            }
            else -> out.putBoolean("ok", false)
        }
        return out
    }

    // 本 Provider 只提供 call 接口，不暴露表结构。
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
        /** 一次最多返回这么多行：1000 行 × 512 字符上限仍在 Binder 事务预算内。 */
        private const val MAX_RANGE = 400
        private var appContext: Context? = null
    }
}
