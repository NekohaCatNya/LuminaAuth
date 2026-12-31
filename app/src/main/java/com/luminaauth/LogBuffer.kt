package com.luminaauth

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object LogBuffer {
    private const val MAX_LINE_LENGTH = 512
    // DateTimeFormatter 是不可变且线程安全的；SimpleDateFormat 不是。
    // 服务线程和主线程会同时写日志，必须避免并发格式化把时间/文本写坏。
    private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var listener: LogListener? = null

    interface LogListener {
        fun onLogUpdated()
    }

    @JvmStatic
    fun setListener(l: LogListener?) { listener = l }

    /** 只解绑自己安装的监听器，避免页面切换时旧页面把新页面的监听器清掉。 */
    @JvmStatic
    fun clearListener(l: LogListener?) {
        if (listener === l) listener = null
    }

    private fun format(tag: String, message: String): String {
        // 时间统一带方括号，UI 与导出文件保持一致
        var line = "[" + LocalTime.now().format(TIME_FORMAT) + "] " + tag + " " + message
        if (line.length > MAX_LINE_LENGTH) line = line.substring(0, MAX_LINE_LENGTH)
        return line
    }

    @JvmStatic
    fun add(tag: String, message: String) {
        val line = format(tag, message)
        NativeBridge.nativeAddLog(line, false)
        com.luminaauth.bridge.LogForwarder.submit(line)
        notifyListener()
    }

    @JvmStatic
    fun addDetail(tag: String, message: String) {
        val line = format(tag, message)
        NativeBridge.nativeAddLog(line, true)
        com.luminaauth.bridge.LogForwarder.submit(line)
        notifyListener()
    }

    @JvmStatic
    fun getAllText(): String = NativeBridge.nativeGetAllText(false)

    @JvmStatic
    fun getDetailAllText(): String = NativeBridge.nativeGetAllText(true)

    /** 当前环形缓冲边界：[最早序号, 最新序号]；空缓冲为 [0,0]。 */
    @JvmStatic
    fun bounds(): LongArray =
        if (NativeBridge.isNativeAvailable()) NativeBridge.nativeLogBounds() else longArrayOf(0L, 0L)

    /** 按序号区间取日志（"seq\t行\n"），供日志页按滚动方向按需拉取。 */
    @JvmStatic
    fun range(startSeq: Long, count: Int): String =
        if (NativeBridge.isNativeAvailable()) NativeBridge.nativeLogRange(startSeq, count) else ""

    /** 追加已格式化的行（跨进程转发时使用，避免重复加时间戳前缀）。 */
    @JvmStatic
    fun addRaw(line: String): Boolean {
        if (!NativeBridge.isNativeAvailable()) return false
        NativeBridge.nativeAddLogRaw(line)
        notifyListener()
        return true
    }

    /** 日志页只取尾部若干行，避免主线程反复复制整份缓冲。 */
    @JvmStatic
    fun getTailText(isDetail: Boolean, maxLines: Int): String =
        NativeBridge.nativeGetTailText(isDetail, maxLines)

    @JvmStatic
    fun clear() {
        NativeBridge.nativeClear(false)
        notifyListener()
    }

    @JvmStatic
    fun clearDetail() {
        NativeBridge.nativeClear(true)
        notifyListener()
    }

    /** 冷启动时一次清空主日志和详细日志，避免上一次进程的缓存继续占用内存。 */
    @JvmStatic
    fun clearAll() {
        if (!NativeBridge.isNativeAvailable()) return
        NativeBridge.nativeClear(false)
        NativeBridge.nativeClear(true)
        notifyListener()
    }

    /** 监听器异常不能冒泡到服务线程；UI 已销毁时也要静默失效。 */
    private fun notifyListener() {
        try {
            listener?.onLogUpdated()
        } catch (_: Exception) {
        }
    }
}
