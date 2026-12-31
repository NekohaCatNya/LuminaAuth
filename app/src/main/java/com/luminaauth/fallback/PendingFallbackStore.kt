package com.luminaauth.fallback

import com.luminaauth.NativeBridge
import org.json.JSONObject

/**
 * :autologin 进程内存里的唯一 active WebView 兜底请求（状态与等待已迁移到 C++）。
 * 密码只存在原生内存和请求 JSON 中，不写文件、不进 Intent、不进日志；同一时间只允许一个 active request。
 * Kotlin 这里只保留面向 Provider / Coordinator 的薄封装。
 */
object PendingFallbackStore {
    fun begin(request: FallbackRequest): Boolean =
        NativeBridge.nativeFallbackPendingBegin(request.toJson(), request.requestId)

    fun getRequestJson(requestId: String): String? =
        runCatching { NativeBridge.nativeFallbackPendingGetRequest(requestId) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }

    fun clear(requestId: String) {
        runCatching { NativeBridge.nativeFallbackPendingClear(requestId) }
    }

    fun markState(requestId: String, state: String): Boolean =
        runCatching { NativeBridge.nativeFallbackPendingMarkState(requestId, state) }.getOrDefault(false)

    fun markRunning(requestId: String): Boolean =
        runCatching { NativeBridge.nativeFallbackPendingMarkRunning(requestId) }.getOrDefault(false)

    fun cancel(requestId: String, reason: String = FallbackProtocol.Code.USER_CANCEL): Boolean =
        runCatching { NativeBridge.nativeFallbackPendingCancel(requestId, reason) }.getOrDefault(false)

    fun report(
        requestId: String,
        stage: String,
        code: String,
        detail: String,
        selectorHit: Boolean,
    ): Boolean = runCatching {
        NativeBridge.nativeFallbackPendingReport(requestId, stage, code, detail, selectorHit)
    }.getOrDefault(false)

    fun stateOf(requestId: String): String = stateObject(requestId).optString("state", "NONE")

    fun isCancelled(requestId: String): Boolean =
        runCatching { NativeBridge.nativeFallbackPendingIsCancelled(requestId) }.getOrDefault(true)

    fun selectorHit(requestId: String): Boolean =
        runCatching { NativeBridge.nativeFallbackPendingSelectorHit(requestId) }.getOrDefault(false)

    fun currentId(): String? =
        runCatching { NativeBridge.nativeFallbackPendingCurrentId() }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** 返回 null 表示等待超时；返回值非空时是统一结果码。 */
    fun awaitActivity(requestId: String, waitUserMs: Long, runningMs: Long): String? =
        parseAwait(runCatching {
            NativeBridge.nativeFallbackPendingAwaitActivity(requestId, waitUserMs, runningMs)
        }.getOrNull())

    /** 返回 null 表示等待超时；返回值非空时是统一结果码。 */
    fun await(requestId: String, stage: String, timeoutMs: Long): String? =
        parseAwait(runCatching {
            NativeBridge.nativeFallbackPendingAwait(requestId, stage, timeoutMs)
        }.getOrNull())

    private fun stateObject(requestId: String): JSONObject {
        val raw = runCatching { NativeBridge.nativeFallbackPendingStateJson(requestId) }.getOrNull()
        if (raw.isNullOrEmpty()) return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    private fun parseAwait(raw: String?): String? {
        if (raw.isNullOrEmpty()) return FallbackProtocol.Code.USER_CANCEL
        return try {
            val o = JSONObject(raw)
            if (o.isNull("code")) null else o.optString("code").takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            FallbackProtocol.Code.USER_CANCEL
        }
    }
}
