package com.luminaauth

import android.app.ActivityManager
import android.app.Application
import com.luminaauth.bridge.LogBridge
import com.luminaauth.bridge.LogForwarder

class LuminaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        // 每次冷启动都从空日志开始；原生环形缓冲本身也有容量上限。
        LogBuffer.clearAll()
        // 界面进程把日志转给服务进程统一持有；服务进程自己就是宿主，不再转发。
        LogForwarder.attach(this)
        if (!LogBridge.isServiceProcess()) {
            // 冷启动时上一轮服务进程可能已被系统回收，这里纠正一次运行态标记，
            // 否则界面会一直以为服务在跑、把日志白白转发出去。
            runCatching {
                if (!isServiceAlive()) PrefUtils.setServiceRunning(this, false)
            }
        }
    }

    /** 只校验进程存活，不去 bind 服务，避免为了一个标记把服务拉起来。 */
    private fun isServiceAlive(): Boolean = runCatching {
        val am = getSystemService(ActivityManager::class.java) ?: return true
        am.runningAppProcesses?.any { it.processName.endsWith(LogBridge.SERVICE_PROCESS_SUFFIX) } ?: true
    }.getOrDefault(true)
}
