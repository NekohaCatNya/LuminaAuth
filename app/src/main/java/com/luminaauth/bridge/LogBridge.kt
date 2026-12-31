package com.luminaauth.bridge

import android.app.Application
import android.content.Context
import android.net.Uri
import com.luminaauth.LogBuffer
import com.luminaauth.PrefUtils

/**
 * 日志跨进程桥：日志环形缓冲由服务进程（:autologin）持有，界面进程通过
 * ContentProvider 按序号区间按需拉取，不再用广播推流、也不再整份复制。
 *
 * 服务进程没起来时（例如只开了界面），回退读本进程的缓冲，保证日志页不空白。
 */
object LogBridge {
    const val AUTHORITY_SUFFIX = ".logbridge"

    const val METHOD_BOUNDS = "log_bounds"
    const val METHOD_RANGE = "log_range"
    const val METHOD_APPEND = "log_append"
    const val METHOD_CLEAR = "log_clear"
    const val METHOD_ALL = "log_all"

    /** 服务所在进程名，必须与 AndroidManifest 中 AutoLoginService 的 android:process 一致。 */
    const val SERVICE_PROCESS_SUFFIX = ":autologin"

    /** 本进程是否就是日志宿主（服务进程）。 */
    fun isServiceProcess(): Boolean = runCatching {
        Application.getProcessName().orEmpty().endsWith(SERVICE_PROCESS_SUFFIX)
    }.getOrDefault(false)

    /**
     * 能不能去问服务进程：服务进程没起来时直接读本进程缓冲。
     * 否则光是打开日志页就会把 :autologin 进程拉起来（白占一份内存），得不偿失。
     */
    private fun remoteOk(context: Context): Boolean =
        !isServiceProcess() && PrefUtils.isServiceRunning(context)

    private fun uri(context: Context): Uri =
        Uri.parse("content://" + context.packageName + AUTHORITY_SUFFIX)

    /** [最早序号, 最新序号]；空缓冲为 [0,0]。 */
    fun bounds(context: Context): LongArray {
        if (!remoteOk(context)) return LogBuffer.bounds()
        val bundle = runCatching {
            context.contentResolver.call(uri(context), METHOD_BOUNDS, null, null)
        }.getOrNull() ?: return LogBuffer.bounds()
        return longArrayOf(bundle.getLong("first", 0L), bundle.getLong("last", 0L))
    }

    /** 按序号拉取一段日志，返回按序号升序的 (seq, 行) 列表。 */
    fun range(context: Context, startSeq: Long, count: Int): List<Pair<Long, String>> {
        if (count <= 0 || startSeq <= 0L) return emptyList()
        val raw = if (!remoteOk(context)) {
            LogBuffer.range(startSeq, count)
        } else {
            runCatching {
                context.contentResolver.call(
                    uri(context), METHOD_RANGE, null,
                    android.os.Bundle().apply {
                        putLong("start", startSeq)
                        putInt("count", count)
                    },
                )?.getString("text")
            }.getOrNull() ?: LogBuffer.range(startSeq, count)
        }
        return parse(raw)
    }

    /** 服务进程里的日志总文本（导出/复制用）。 */
    fun allText(context: Context): String {
        if (!remoteOk(context)) return LogBuffer.getAllText()
        return runCatching {
            context.contentResolver.call(uri(context), METHOD_ALL, null, null)?.getString("text")
        }.getOrNull() ?: LogBuffer.getAllText()
    }

    /** 清空服务进程的缓冲；界面进程的缓冲也一起清。 */
    fun clear(context: Context) {
        LogBuffer.clearAll()
        if (!remoteOk(context)) return
        runCatching { context.contentResolver.call(uri(context), METHOD_CLEAR, null, null) }
    }

    internal fun parse(raw: String?): List<Pair<Long, String>> {
        if (raw.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Pair<Long, String>>()
        for (line in raw.split('\n')) {
            if (line.isEmpty()) continue
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val seq = line.substring(0, tab).toLongOrNull() ?: continue
            out.add(seq to line.substring(tab + 1))
        }
        return out
    }
}
