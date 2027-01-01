package com.luminaauth

import android.app.ActivityManager
import android.app.Application
import android.webkit.WebView
import com.luminaauth.bridge.LogBridge
import com.luminaauth.bridge.LogForwarder

class LuminaApp : Application() {
    override fun onCreate() {
        val process = runCatching { Application.getProcessName() }.getOrDefault("")
        // :webview 进程只服务 WebView 兜底：数据目录后缀必须是该进程的第一件事，
        // 且不初始化 Compose / Miuix / 插件引擎 / 日志转发，避免把 WebView 的内存基线抬进常驻进程。
        if (process.endsWith(WEBVIEW_PROCESS_SUFFIX)) {
            WebView.setDataDirectorySuffix("webview_fallback")
            super.onCreate()
            CrashLog.install(this)
            return
        }
        super.onCreate()
        CrashLog.install(this)
        if (process.endsWith(LogBridge.SERVICE_PROCESS_SUFFIX)) {
            // :autologin 进程：日志宿主 + 服务，不碰界面初始化；插件引擎在需要时由 JNI 懒加载。
            LogBuffer.clearAll()
            LogForwarder.attach(this)
            runCatching { NativeBridge.isNativeAvailable() }
            runCatching { PrefUtils.migrateLegacyConfig(this) }
            return
        }
        if (process.contains(":")) {
            // 其他子进程只接日志转发，不做界面初始化。
            LogForwarder.attach(this)
            return
        }
        // 每次冷启动都从空日志开始；原生环形缓冲本身也有容量上限。
        LogBuffer.clearAll()
        // 界面进程把日志转给服务进程统一持有；服务进程自己就是宿主，不再转发。
        LogForwarder.attach(this)
        runCatching { PrefUtils.migrateLegacyConfig(this) }
        // 冷启动时上一轮服务进程可能已被系统回收，这里纠正一次运行态标记，
        // 否则界面会一直以为服务在跑、把日志白白转发出去。
        runCatching {
            if (!isServiceAlive()) PrefUtils.setServiceRunning(this, false)
        }
    }

    /** 只校验进程存活，不去 bind 服务，避免为了一个标记把服务拉起来。 */
    private fun isServiceAlive(): Boolean = runCatching {
        val am = getSystemService(ActivityManager::class.java) ?: return true
        am.runningAppProcesses?.any { it.processName.endsWith(LogBridge.SERVICE_PROCESS_SUFFIX) } ?: true
    }.getOrDefault(true)

    companion object {
        const val WEBVIEW_PROCESS_SUFFIX = ":webview"
    }
}
