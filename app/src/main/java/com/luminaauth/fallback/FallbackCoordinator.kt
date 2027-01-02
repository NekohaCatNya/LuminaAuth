package com.luminaauth.fallback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.luminaauth.LogBuffer
import com.luminaauth.NativeBridge
import com.luminaauth.LoginService
import com.luminaauth.PrefUtils
import com.luminaauth.plugin.HttpsTransport
import com.luminaauth.plugin.Outcome
import com.luminaauth.plugin.Plugin
import com.luminaauth.plugin.PluginRuntime
import com.luminaauth.plugin.resolveIsp
import com.luminaauth.plugin.SessionState
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/**
 * 认证流程编排的 Android 平台壳：
 * 状态机（有效顺序、attempt 循环、HTTP/验证码/校验决策、日志与结果码）全部在 C++
 * 的 fallbackCoordinator* 中原生执行；Kotlin 只负责执行平台动作（HTTP 插件登录、
 * WebView Worker 绑定、前台 Activity 通知等待、网络状态检查与 SharedPreferences 保存）。
 */
object FallbackCoordinator {
    data class AuthResult(
        val success: Boolean,
        val message: String,
        val method: String? = null,
        val cancelled: Boolean = false,
        /** true 表示直接终止本次事件的重试循环（验证失败/硬失败/用户取消/等待超时）。 */
        val stopRetry: Boolean = false,
    )

    private const val VERIFY_ATTEMPTS = 3
    private const val VERIFY_INTERVAL_MS = 1500L
    private const val HTTP_CANCEL_GRACE_MS = 1500L
    private val nextCancelToken = AtomicLong(1L)

    fun authenticate(
        context: Context,
        plugin: Plugin,
        username: String,
        password: String,
        isp: String,
        ip: String,
        mac: String,
        ssid: String,
    ): AuthResult {
        val app = context.applicationContext
        val hash = plugin.configHash
        // remember_last_success：仅当插件 hash 与 SSID 都没变时把上次成功方法提前
        val remembered = if (plugin.auth.rememberLastSuccess) {
            LastSuccessStore.get(app, plugin.id, hash, ssid)
        } else null
        val input = JSONObject().apply {
            put("pluginId", plugin.id)
            put("username", username)
            put("password", password)
            put("isp", isp)
            put("ip", ip)
            put("mac", mac)
            put("ssid", ssid)
            put("remembered", remembered ?: "")
            put("ssidHash", ssid.hashCode().toString())
            put("prefLoginUrl", runCatching { PrefUtils.getLoginUrl(app) }.getOrDefault(""))
            put("pluginLoginUrl", plugin.loginSteps.firstOrNull()?.url.orEmpty())
            put("hasWebView", FallbackWebViewOps.hasWebView())
        }
        val handle = NativeBridge.nativeFallbackCoordinatorCreate(input.toString())
        if (handle == 0L) return AuthResult(false, "认证失败")
        try {
            var event = JSONObject().apply { put("type", "start") }
            while (true) {
                val action = JSONObject(NativeBridge.nativeFallbackCoordinatorEvent(handle, event.toString()))
                handleSave(app, action)
                emitLogs(action)
                event = when (action.optString("action")) {
                    "http" -> {
                        val http = runHttp(app, plugin, username, password, isp, ip, mac)
                        JSONObject().apply {
                            put("type", "http_result")
                            put("success", http.success)
                            put("message", http.message)
                            put("reason", http.reason)
                        }
                    }
                    "verify" -> {
                        val verified = verifyAfterSuccess(action.optString("rid"), ip)
                        JSONObject().apply {
                            put("type", "verify_result")
                            put("online", verified)
                        }
                    }
                    "webview_headless" -> {
                        val code = runHeadless(
                            app,
                            action.optString("rid"),
                            action.optLong("timeoutMs", 15000L + 2500L),
                        )
                        JSONObject().apply {
                            put("type", "headless_done")
                            put("code", code)
                        }
                    }
                    "webview_activity" -> {
                        val code = runActivity(
                            app,
                            action.optString("rid"),
                            action.optLong("waitUserMs", 5 * 60 * 1000L),
                            action.optLong("runningMs", 30000L + 15000L),
                        )
                        JSONObject().apply {
                            put("type", "activity_done")
                            put("code", code ?: JSONObject.NULL)
                        }
                    }
                    "finish" -> return AuthResult(
                        success = action.optBoolean("success", false),
                        message = action.optString("message", "认证失败"),
                        method = if (action.isNull("method")) null else action.optString("method").takeIf { it.isNotEmpty() },
                        cancelled = action.optBoolean("cancelled", false),
                        stopRetry = action.optBoolean("stopRetry", false),
                    )
                    else -> return AuthResult(false, "认证失败")
                }
            }
        } finally {
            runCatching { NativeBridge.nativeFallbackCoordinatorDestroy(handle) }
        }
    }

    /** 取消当前 active 兜底请求（通知忽略 / 服务销毁 / 用户停止）。 */
    fun cancelActive(reason: String) {
        val rid = PendingFallbackStore.currentId() ?: return
        PendingFallbackStore.cancel(rid, FallbackProtocol.Code.USER_CANCEL)
        FallbackNotifications.cancel(com.luminaauth.AppContext.get())
        LogBuffer.add("FALLBACK", "rid=$rid event=cancel reason=$reason")
    }

    private fun handleSave(app: Context, action: JSONObject) {
        val save = action.optJSONObject("saveLastSuccess") ?: return
        LastSuccessStore.save(
            app,
            save.optString("pluginId"),
            save.optString("hash"),
            save.optString("ssid"),
            save.optString("method"),
        )
    }

    private fun emitLogs(action: JSONObject) {
        val logs: JSONArray = action.optJSONArray("logs") ?: return
        for (i in 0 until logs.length()) {
            val o = logs.optJSONObject(i) ?: continue
            val channel = o.optString("c")
            val text = o.optString("t")
            if (o.optBoolean("d", false)) LogBuffer.addDetail(channel, text)
            else LogBuffer.add(channel, text)
        }
    }

    private fun runHeadless(app: Context, rid: String, timeoutMs: Long): String {
        var code: String? = null
        try {
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
                override fun onServiceDisconnected(name: ComponentName?) {}
            }
            val svc = Intent(app, WebViewWorkerService::class.java)
                .setPackage(app.packageName)
                .putExtra(FallbackProtocol.EXTRA_REQUEST_ID, rid)
            val bound = runCatching { app.bindService(svc, conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
            if (!bound) {
                code = FallbackProtocol.Code.NO_WEBVIEW
                LogBuffer.add("FALLBACK", "rid=$rid stage=headless bind=0 result=$code")
            } else {
                try {
                    code = PendingFallbackStore.await(rid, "headless", timeoutMs)
                        ?: FallbackProtocol.Code.TIMEOUT_TOTAL
                } finally {
                    runCatching { app.unbindService(conn) }
                    runCatching { app.stopService(svc) }
                }
            }
        } finally {
            FallbackNotifications.cancel(app)
        }
        return code ?: FallbackProtocol.Code.TIMEOUT_TOTAL
    }

    private fun runActivity(app: Context, rid: String, waitUserMs: Long, runningMs: Long): String? {
        if (!FallbackNotifications.showWaiting(app, rid)) {
            LogBuffer.add(
                "FALLBACK",
                "rid=$rid stage=activity notify=0 result=${FallbackProtocol.Code.NOTIFICATION_DENIED}",
            )
            return FallbackProtocol.Code.NOTIFICATION_DENIED
        }
        try {
            val code = PendingFallbackStore.awaitActivity(rid, waitUserMs, runningMs)
            if (code == null) {
                // 5 分钟未处理：取消当前请求
                PendingFallbackStore.cancel(rid, FallbackProtocol.Code.USER_CANCEL)
            }
            return code
        } finally {
            FallbackNotifications.cancel(app)
        }
    }

    private data class HttpResult(val success: Boolean, val message: String, val reason: String)

    private fun runHttp(
        app: Context, plugin: Plugin, username: String, password: String, isp: String, ip: String, mac: String,
    ): HttpResult {
        try {
            val inputs = HashMap<String, String>()
            inputs[Plugin.FIELD_USERNAME] = username
            inputs[Plugin.FIELD_PASSWORD] = password
            val suffix = plugin.resolveIsp(isp).takeIf { it.isNotEmpty() }
            val state = SessionState(plugin, inputs, suffix)
            state.ip = ip
            state.mac = mac
            state.loginUrlOverride = PluginRuntime.getEffectiveLoginUrl(app, PrefUtils.getLoginUrl(app))
            // auth.timeouts_ms.http 是本次 HTTP 尝试的总时限；底层 connect/read 超时仍由插件 timing 控制。
            val timeoutMs = plugin.auth.timeouts.httpMs.coerceIn(1000, 120000).toLong()
            val outcomeRef = java.util.concurrent.atomic.AtomicReference<Outcome?>(null)
            val errorRef = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
            val cancelToken = nextCancelToken.getAndIncrement()
            NativeBridge.nativeRegisterCancelToken(cancelToken)
            val worker = Thread({
                try {
                    outcomeRef.set(PluginRuntime.login(state, cancelToken))
                } catch (t: Throwable) {
                    errorRef.set(t)
                } finally {
                    HttpsTransport.releaseCancelToken(cancelToken)
                    runCatching { NativeBridge.nativeReleaseCancelToken(cancelToken) }
                }
            }, "fallback-http")
            worker.isDaemon = true
            try {
                worker.start()
            } catch (t: Throwable) {
                HttpsTransport.releaseCancelToken(cancelToken)
                runCatching { NativeBridge.nativeReleaseCancelToken(cancelToken) }
                throw t
            }
            worker.join(timeoutMs)
            if (worker.isAlive) {
                // 超时后通过原生取消令牌中断 socket / 阻止后续请求步骤；在途 HTTPS
                // 连接也会同步 disconnect，避免旧请求继续提交与后续 WebView 尝试并发。
                runCatching { NativeBridge.nativeCancelRequest(cancelToken) }
                HttpsTransport.cancel(cancelToken)
                worker.join(HTTP_CANCEL_GRACE_MS)
                if (worker.isAlive) {
                    LogBuffer.addDetail("AUTH_FLOW", "fallback-http cancel grace elapsed, worker still active")
                }
                return HttpResult(false, "认证超时", FallbackProtocol.Code.HTTP_TIMEOUT)
            }
            errorRef.get()?.let { throw it }
            return when (outcomeRef.get()) {
                Outcome.SUCCESS -> HttpResult(true, "认证成功", "success")
                Outcome.ALREADY_ONLINE -> HttpResult(true, "已在线，无需操作", "already_online")
                else -> HttpResult(
                    false,
                    "登录失败: ${state.detail?.takeIf { it.isNotEmpty() } ?: state.reason}",
                    state.reason.ifEmpty { "plugin_error" },
                )
            }
        } catch (e: Throwable) {
            return HttpResult(false, "登录失败: ${e.message}", "plugin_error")
        }
    }

    private fun verifyAfterSuccess(rid: String, ip: String): Boolean {
        for (i in 0 until VERIFY_ATTEMPTS) {
            val status = runCatching { LoginService.checkNetworkStatus(ip) }.getOrDefault("unreachable")
            LogBuffer.addDetail("AUTH_FLOW", "rid=$rid stage=verify check=${i + 1}/$VERIFY_ATTEMPTS status=$status")
            if (status == "online") return true
            if (i < VERIFY_ATTEMPTS - 1) {
                try { Thread.sleep(VERIFY_INTERVAL_MS) } catch (_: InterruptedException) { return false }
            }
        }
        return false
    }
}
