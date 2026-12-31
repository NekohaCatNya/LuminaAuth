package com.luminaauth.fallback

import android.os.SystemClock
import java.util.concurrent.CountDownLatch

/**
 * :autologin 进程内存里的唯一 active WebView 兜底请求。
 * 密码只存在这里，不写文件、不进 Intent、不进日志；同一时间只允许一个 active request。
 */
object PendingFallbackStore {
    class Pending(val request: FallbackRequest) {
        @Volatile var state: String = FallbackProtocol.STATE_CREATED
        @Volatile var cancelled: Boolean = false
        @Volatile var resultCode: String? = null
        @Volatile var resultDetail: String = ""
        @Volatile var selectorHit: Boolean = false
        @Volatile var createdAt: Long = SystemClock.elapsedRealtime()
        val headlessLatch = CountDownLatch(1)
        val activityLatch = CountDownLatch(1)
        val cancelLatch = CountDownLatch(1)
    }

    private val lock = Any()
    @Volatile private var active: Pending? = null

    fun begin(request: FallbackRequest): Pending {
        synchronized(lock) {
            active?.let { old ->
                // 新请求先取消旧请求，并唤醒所有等待者
                old.cancelled = true
                old.state = FallbackProtocol.STATE_CANCELLED
                old.cancelLatch.countDown()
                old.headlessLatch.countDown()
                old.activityLatch.countDown()
            }
            val p = Pending(request)
            active = p
            return p
        }
    }

    fun get(requestId: String): Pending? = active?.takeIf { it.request.requestId == requestId }

    fun current(): Pending? = active

    fun clear(requestId: String) {
        synchronized(lock) {
            if (active?.request?.requestId == requestId) active = null
        }
    }

    fun markState(requestId: String, state: String): Boolean {
        val p = get(requestId) ?: return false
        if (!p.cancelled) p.state = state
        return true
    }

    fun markRunning(requestId: String): Boolean {
        val p = get(requestId) ?: return false
        if (p.cancelled || p.state != FallbackProtocol.STATE_WAITING_USER) return false
        p.state = FallbackProtocol.STATE_RUNNING_ACTIVITY
        return true
    }

    fun cancel(requestId: String, reason: String = FallbackProtocol.Code.USER_CANCEL): Boolean {
        val p = get(requestId) ?: return false
        p.cancelled = true
        p.state = FallbackProtocol.STATE_CANCELLED
        if (p.resultCode == null) p.resultCode = reason
        p.cancelLatch.countDown()
        p.activityLatch.countDown()
        p.headlessLatch.countDown()
        return true
    }

    fun report(
        requestId: String,
        stage: String,
        code: String,
        detail: String,
        selectorHit: Boolean,
    ): Boolean {
        val p = get(requestId) ?: return false
        if (p.cancelled) return false
        p.resultCode = code
        p.resultDetail = detail
        p.selectorHit = selectorHit
        p.state = when (code) {
            FallbackProtocol.Code.PAGE_SUCCESS, FallbackProtocol.Code.SUCCESS -> FallbackProtocol.STATE_DONE
            FallbackProtocol.Code.USER_CANCEL -> FallbackProtocol.STATE_CANCELLED
            else -> FallbackProtocol.STATE_FAILED
        }
        if (stage == "activity") p.activityLatch.countDown() else p.headlessLatch.countDown()
        return true
    }

    /**
     * C 阶段等待：WAITING_USER 的 5 分钟只限制“用户点通知之前”；
     * 一旦 Activity 接管进入 RUNNING_ACTIVITY，改为按本次 Activity 总超时 + 缓冲重新计时。
     */
    fun awaitActivity(requestId: String, waitUserMs: Long, runningMs: Long): String? {
        val p = get(requestId) ?: return FallbackProtocol.Code.USER_CANCEL
        val waitDeadline = SystemClock.elapsedRealtime() + waitUserMs
        var runningDeadline = -1L
        while (true) {
            if (p.cancelled || p.cancelLatch.count == 0L) return FallbackProtocol.Code.USER_CANCEL
            if (p.activityLatch.count == 0L) return p.resultCode ?: FallbackProtocol.Code.USER_CANCEL
            val now = SystemClock.elapsedRealtime()
            if (runningDeadline < 0 && p.state == FallbackProtocol.STATE_RUNNING_ACTIVITY) {
                runningDeadline = now + runningMs
            }
            val deadline = if (runningDeadline > 0) runningDeadline else waitDeadline
            val left = deadline - now
            if (left <= 0L) return null
            try {
                if (p.activityLatch.await(minOf(left, 200L), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    return p.resultCode ?: FallbackProtocol.Code.USER_CANCEL
                }
            } catch (_: InterruptedException) {
                return FallbackProtocol.Code.USER_CANCEL
            }
        }
    }

    /** 等 headless/activity 结果，同时响应取消（通知忽略 / 新请求抢占）。 */
    fun await(requestId: String, stage: String, timeoutMs: Long): String? {
        val p = get(requestId) ?: return FallbackProtocol.Code.USER_CANCEL
        val latch = if (stage == "activity") p.activityLatch else p.headlessLatch
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            if (p.cancelled || p.cancelLatch.count == 0L) return FallbackProtocol.Code.USER_CANCEL
            if (latch.count == 0L) return p.resultCode ?: FallbackProtocol.Code.USER_CANCEL
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0L) return null
            try {
                if (latch.await(minOf(left, 200L), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    return p.resultCode ?: FallbackProtocol.Code.USER_CANCEL
                }
            } catch (_: InterruptedException) {
                return FallbackProtocol.Code.USER_CANCEL
            }
        }
    }
}
