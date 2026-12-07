package com.luminaauth

import android.app.Application

class LuminaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        // 每次冷启动都从空日志开始；原生环形缓冲本身也有容量上限。
        LogBuffer.clearAll()
    }
}
