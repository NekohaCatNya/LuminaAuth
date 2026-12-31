package com.luminaauth.bridge

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.luminaauth.PrefUtils
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 界面进程 → 服务进程的单向日志转发。
 *
 * 只有服务进程在跑的时候才转发（服务不在时不去唤醒 :autologin，避免白起一个进程），
 * 转发按批合并，单批不超过 6KB，减少 Binder 往返；队列本身有上限，溢出丢最旧。
 */
object LogForwarder {
    private const val MAX_QUEUE = 400
    private const val MAX_BATCH_CHARS = 6000

    private val queue = ConcurrentLinkedQueue<String>()
    private val lock = Object()

    @Volatile private var appContext: Context? = null
    @Volatile private var hostProcess = false
    @Volatile private var serviceRunning = false
    private var worker: Thread? = null

    fun attach(context: Context) {
        appContext = context.applicationContext
        hostProcess = LogBridge.isServiceProcess()
        if (hostProcess) return
        // 只在界面的主进程转发：:filedownloader 这类子进程不需要这一步
        if (Application.getProcessName().orEmpty().contains(":")) return
        serviceRunning = PrefUtils.isServiceRunning(context)
        synchronized(lock) {
            if (worker != null) return
            worker = Thread({ loop() }, "log-forward").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
                start()
            }
        }
    }

    fun submit(line: String) {
        if (hostProcess || appContext == null) return
        if (!serviceRunning) return
        while (queue.size >= MAX_QUEUE) queue.poll()
        queue.offer(line)
        synchronized(lock) { lock.notifyAll() }
    }

    private fun loop() {
        while (true) {
            synchronized(lock) {
                if (queue.isEmpty()) runCatching { lock.wait(4000L) }
            }
            serviceRunning = appContext?.let { PrefUtils.isServiceRunning(it) } ?: false
            flush()
        }
    }

    private fun flush() {
        if (queue.isEmpty()) return
        val ctx = appContext ?: return
        val uri = Uri.parse("content://" + ctx.packageName + LogBridge.AUTHORITY_SUFFIX)
        val sb = StringBuilder()
        // 单消费者线程：先 peek 判断批次预算，再 poll，超预算的行留在队列里等下一批，顺序不乱。
        while (true) {
            val line = queue.peek() ?: break
            if (sb.isNotEmpty() && sb.length + line.length + 1 > MAX_BATCH_CHARS) break
            queue.poll()
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(line)
        }
        if (sb.isEmpty()) return
        runCatching {
            ctx.contentResolver.call(
                uri, LogBridge.METHOD_APPEND, null,
                Bundle().apply { putString("text", sb.toString()) },
            )
        }
    }
}
