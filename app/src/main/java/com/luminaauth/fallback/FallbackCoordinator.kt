package com.luminaauth.fallback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.os.SystemClock
import com.luminaauth.LogBuffer
import com.luminaauth.LoginService
import com.luminaauth.PrefUtils
import com.luminaauth.plugin.AuthMethod
import com.luminaauth.plugin.Outcome
import com.luminaauth.plugin.Plugin
import com.luminaauth.plugin.PluginRuntime
import com.luminaauth.plugin.resolveIsp
import com.luminaauth.plugin.SessionState

/**
 * 认证流程编排（运行在 :autologin 进程的登录线程）：
 * 按 auth.order 依次尝试 HTTP → webview_headless(A) → webview_activity(C)，
 * 负责 remember_last_success 重排、统一结果码归并、3 次 check 复核与日志。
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
    private const val WAIT_USER_TIMEOUT_MS = 5 * 60 * 1000L
    private val seq = java.util.concurrent.atomic.AtomicInteger(0)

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
        val baseOrder = plugin.auth.order.filter { it in AuthMethod.ALL }.ifEmpty { listOf(AuthMethod.HTTP) }
        val hash = plugin.configHash
        // remember_last_success：仅当插件 hash 与 SSID 都没变时把上次成功方法提前
        val remembered = if (plugin.auth.rememberLastSuccess) {
            LastSuccessStore.get(app, plugin.id, hash, ssid)
        } else null
        val effective = if (remembered != null && remembered in baseOrder) {
            listOf(remembered) + baseOrder.filter { it != remembered }
        } else baseOrder
        val orderText = effective.joinToString(",")
        val flowId = "flow-${System.currentTimeMillis()}-${seq.incrementAndGet()}"
        logAuth("rid=$flowId pluginId=${plugin.id} effective_order=$orderText remembered=${remembered ?: "none"} ssid_hash=${ssid.hashCode()}")
        LogBuffer.addDetail("AUTH", "order=${orderText} auth_present=${if (plugin.auth.present) 1 else 0} hash=${hash.take(8)}")

        var lastMessage = "认证失败"
        var lastMethod: String? = null
        var webviewUnavailable = false
        var forceManualActivity = false
        var index = 0
        while (index < effective.size) {
            val method = effective[index]
            // NO_WEBVIEW：跳过剩余 webview 方法；若 order 后面还有 HTTP，仍允许尝试 HTTP。
            if (webviewUnavailable && AuthMethod.isWebview(method)) {
                index++
                continue
            }
            val attemptIndex = index + 1
            val rid = "$flowId-a$attemptIndex"
            val started = SystemClock.elapsedRealtime()
            val loginUrl = resolveLoginUrl(app, plugin)
            val host = runCatching { Uri.parse(loginUrl).host.orEmpty() }.getOrDefault("")
            logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=start host=$host")
            LogBuffer.add("AUTH_FLOW", "attempt=$attemptIndex method=$method start")

            if (method == AuthMethod.HTTP) {
                val http = runHttp(app, plugin, username, password, isp, ip, mac)
                val elapsed = SystemClock.elapsedRealtime() - started
                if (http.success) {
                    logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=http stage=submit result=SUCCESS reason=${http.reason} elapsed_ms=$elapsed host=$host selector_hit=0")
                    val verified = verifyAfterSuccess(rid, ip)
                    if (verified) {
                        saveLastSuccess(app, plugin, ssid, AuthMethod.HTTP)
                        logAuth("rid=$rid pluginId=${plugin.id} method=http stage=verify result=DONE reason=check_online elapsed_ms=${SystemClock.elapsedRealtime() - started} host=$host")
                        return AuthResult(true, http.message, AuthMethod.HTTP)
                    }
                    logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=http stage=verify result=VERIFY_FAILED reason=check_not_online elapsed_ms=${SystemClock.elapsedRealtime() - started} host=$host")
                    if (plugin.auth.continueOnVerifyFailed && index < effective.size - 1) {
                        lastMessage = "认证后校验未通过"
                        lastMethod = AuthMethod.HTTP
                        index++
                        continue
                    }
                    return AuthResult(false, "认证后校验未通过", AuthMethod.HTTP, stopRetry = true)
                }
                // HTTP 失败按 FAIL_SOFT 继续 order 里的下一方法
                val softCode = mapHttpFailure(http.reason)
                logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=http stage=submit result=FAIL_SOFT reason=$softCode elapsed_ms=$elapsed host=$host selector_hit=0")
                lastMessage = http.message
                lastMethod = AuthMethod.HTTP
                index++
                continue
            }

            if (!AuthMethod.isWebview(method)) {
                index++
                continue
            }

            val headless = method == AuthMethod.WEBVIEW_HEADLESS
            if (loginUrl.isBlank()) {
                val code = FallbackProtocol.Code.PAGE_ERROR
                logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=prepare result=FAIL_SOFT reason=$code elapsed_ms=${SystemClock.elapsedRealtime() - started} host= selector_hit=0")
                lastMessage = "未配置登录页地址"
                lastMethod = method
                index++
                continue
            }
            if (!FallbackWebViewOps.hasWebView()) {
                val code = FallbackProtocol.Code.NO_WEBVIEW
                logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=prepare result=FAIL_HARD reason=$code elapsed_ms=${SystemClock.elapsedRealtime() - started} host=$host selector_hit=0")
                lastMessage = codeMessage(code)
                lastMethod = method
                webviewUnavailable = true
                val hasNonWebviewAfter = effective.drop(index + 1).any { !AuthMethod.isWebview(it) }
                if (!hasNonWebviewAfter) {
                    LogBuffer.add("AUTH_FLOW", "rid=$rid pluginId=${plugin.id} effective_order=$orderText result=FAILED reason=NO_WEBVIEW")
                    return AuthResult(false, lastMessage, method, stopRetry = true)
                }
                index++
                continue
            }
            val cfg = effectiveWebviewConfig(plugin, loginUrl)
            val webviewPageUrl = cfg.loginPageUrl.trim().ifBlank { loginUrl }
            val baseActivityMs = minOf(
                plugin.auth.timeouts.webviewActivityMs,
                if (cfg.timeoutMs > 0) cfg.timeoutMs.toInt() else plugin.auth.timeouts.webviewActivityMs,
            ).coerceIn(5000, 120000)
            // 需要用户手动完成验证码/滑块时给足操作时间，避免 30 秒内还没输完就被超时关闭。
            val needManualActivity = plugin.auth.manualRequired || forceManualActivity
            val totalForActivity = if (needManualActivity) 120000L else baseActivityMs.toLong()
            val request = FallbackRequest(
                requestId = rid,
                pluginId = plugin.id,
                loginUrl = webviewPageUrl,
                username = username,
                password = password,
                isp = isp,
                config = cfg,
                headlessTotalMs = plugin.auth.timeouts.webviewHeadlessMs,
                activityTotalMs = totalForActivity.toInt(),
                stage = method,
                allowedHosts = cfg.allowedHosts,
                // 手动验证模式只作用于前台可见 Activity；headless 仍自动预填并提交，检测到验证码再转 Activity。
                manualRequired = needManualActivity && !headless,
            )
            val pending = PendingFallbackStore.begin(request)
            var code: String? = null
            var stage = if (headless) "headless" else "activity"
            try {
                if (headless) {
                    PendingFallbackStore.markState(rid, FallbackProtocol.STATE_TRYING_HEADLESS)
                    LogBuffer.add("FALLBACK", "rid=$rid stage=headless event=bind host=$host timeout_ms=${plugin.auth.timeouts.webviewHeadlessMs}")
                    val headlessTimeout = plugin.auth.timeouts.webviewHeadlessMs.toLong() + 2500L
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
                            code = PendingFallbackStore.await(rid, "headless", headlessTimeout)
                                ?: FallbackProtocol.Code.TIMEOUT_TOTAL
                        } finally {
                            runCatching { app.unbindService(conn) }
                            runCatching { app.stopService(svc) }
                        }
                    }
                } else {
                    PendingFallbackStore.markState(rid, FallbackProtocol.STATE_WAITING_USER)
                    FallbackNotifications.showWaiting(app, rid)
                    LogBuffer.add("FALLBACK", "rid=$rid stage=wait_user event=notify host=$host")
                    // 5 分钟只限制用户点通知前；Activity 接管后重新按 Activity 运行超时计时。
                    code = PendingFallbackStore.awaitActivity(
                        rid, WAIT_USER_TIMEOUT_MS, totalForActivity + 15000L,
                    )
                    if (code == null) {
                        // 5 分钟未处理：清 store、取消通知、标 CANCELLED
                        val cur = PendingFallbackStore.current()
                        if (cur != null && cur.request.requestId == rid) cur.state = FallbackProtocol.STATE_CANCELLED
                        FallbackNotifications.cancel(app)
                        logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=wait_user result=CANCELLED reason=timeout_5min elapsed_ms=${SystemClock.elapsedRealtime() - started} host=$host selector_hit=0")
                        lastMessage = "等待用户操作超时，已取消"
                        lastMethod = method
                        return AuthResult(false, lastMessage, method, cancelled = true, stopRetry = true)
                    }
                }
            } finally {
                FallbackNotifications.cancel(app)
                PendingFallbackStore.clear(rid)
            }
            val elapsed = SystemClock.elapsedRealtime() - started
            val finalCode = code ?: FallbackProtocol.Code.TIMEOUT_TOTAL
            val hit = pending.selectorHit
            when {
                finalCode == FallbackProtocol.Code.PAGE_SUCCESS || finalCode == FallbackProtocol.Code.SUCCESS -> {
                    logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=submit result=PAGE_SUCCESS reason=$finalCode elapsed_ms=$elapsed host=$host selector_hit=${if (hit) 1 else 0}")
                    val verified = verifyAfterSuccess(rid, ip)
                    if (verified) {
                        saveLastSuccess(app, plugin, ssid, method)
                        logAuth("rid=$rid pluginId=${plugin.id} method=$method stage=verify result=DONE reason=check_online elapsed_ms=${SystemClock.elapsedRealtime() - started} host=$host")
                        return AuthResult(true, "认证成功", method)
                    }
                    logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=verify result=VERIFY_FAILED reason=check_not_online elapsed_ms=${SystemClock.elapsedRealtime() - started} host=$host")
                    // 校验不通且配置允许继续：A 也继续尝试后续的 C（前台 WebView），不再直接停在 VERIFY_FAILED。
                    if (plugin.auth.continueOnVerifyFailed && index < effective.size - 1) {
                        lastMessage = "认证后校验未通过"
                        lastMethod = method
                        index++
                        continue
                    }
                    return AuthResult(false, "认证后校验未通过", method, stopRetry = true)
                }
                finalCode == FallbackProtocol.Code.USER_CANCEL -> {
                    logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=${if (headless) "headless" else "wait_user"} result=FAIL_HARD reason=USER_CANCEL elapsed_ms=$elapsed host=$host selector_hit=0")
                    return AuthResult(false, "已取消后台认证", method, cancelled = true, stopRetry = true)
                }
                finalCode == FallbackProtocol.Code.NO_WEBVIEW -> {
                    logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=prepare result=FAIL_HARD reason=NO_WEBVIEW elapsed_ms=$elapsed host=$host selector_hit=0")
                    lastMessage = codeMessage(finalCode)
                    lastMethod = method
                    webviewUnavailable = true
                    val hasNonWebviewAfter = effective.drop(index + 1).any { !AuthMethod.isWebview(it) }
                    if (!hasNonWebviewAfter) {
                        return AuthResult(false, lastMessage, method, stopRetry = true)
                    }
                    index++
                }
                finalCode == FallbackProtocol.Code.CAPTCHA &&
                    effective.drop(index + 1).any { it == AuthMethod.WEBVIEW_ACTIVITY } -> {
                    // 检测到验证码/滑块（含动态弹出）：强制把后续前台 WebView 切到可见手动模式继续尝试。
                    forceManualActivity = true
                    logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=submit result=FAIL_SOFT reason=CAPTCHA_MANUAL_ACTIVITY elapsed_ms=$elapsed host=$host selector_hit=${if (hit) 1 else 0}")
                    lastMessage = codeMessage(finalCode)
                    lastMethod = method
                    index++
                }
                FallbackProtocol.Code.isHard(finalCode) -> {
                    logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=submit result=FAIL_HARD reason=$finalCode elapsed_ms=$elapsed host=$host selector_hit=${if (hit) 1 else 0}")
                    return AuthResult(false, codeMessage(finalCode), method, stopRetry = true)
                }
                else -> {
                    // FAIL_SOFT（含未知结果码）：继续下一方法
                    logAuth("rid=$rid pluginId=${plugin.id} effective_order=$orderText attempt_index=$attemptIndex method=$method stage=submit result=FAIL_SOFT reason=$finalCode elapsed_ms=$elapsed host=$host selector_hit=${if (hit) 1 else 0}")
                    lastMessage = codeMessage(finalCode)
                    lastMethod = method
                    index++
                }
            }
        }
        logAuth("rid=$flowId pluginId=${plugin.id} effective_order=$orderText result=FAILED reason=exhausted method=${lastMethod ?: "none"}")
        return AuthResult(false, lastMessage, lastMethod)
    }

    /** 取消当前 active 兜底请求（通知忽略 / 服务销毁 / 用户停止）。 */
    fun cancelActive(reason: String) {
        val p = PendingFallbackStore.current() ?: return
        PendingFallbackStore.cancel(p.request.requestId, FallbackProtocol.Code.USER_CANCEL)
        FallbackNotifications.cancel(com.luminaauth.AppContext.get())
        LogBuffer.add("FALLBACK", "rid=${p.request.requestId} event=cancel reason=$reason")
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
            val worker = Thread({
                try { outcomeRef.set(PluginRuntime.login(state)) } catch (t: Throwable) { errorRef.set(t) }
            }, "fallback-http")
            worker.isDaemon = true
            worker.start()
            worker.join(timeoutMs)
            if (worker.isAlive) return HttpResult(false, "认证超时", FallbackProtocol.Code.HTTP_TIMEOUT)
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

    private fun mapHttpFailure(reason: String): String = when {
        reason == FallbackProtocol.Code.HTTP_TIMEOUT || reason == "timeout" -> FallbackProtocol.Code.HTTP_TIMEOUT
        reason == "transport" || reason.contains("timeout", true) -> FallbackProtocol.Code.HTTP_NETWORK_ERROR
        else -> FallbackProtocol.Code.HTTP_UNEXPECTED_STATUS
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

    private fun saveLastSuccess(app: Context, plugin: Plugin, ssid: String, method: String) {
        if (!plugin.auth.rememberLastSuccess) return
        if (plugin.configHash.isEmpty()) return
        LastSuccessStore.save(app, plugin.id, plugin.configHash, ssid, method)
        LogBuffer.add("FALLBACK", "remember_last_success pluginId=${plugin.id} method=$method")
    }

    private fun resolveLoginUrl(app: Context, plugin: Plugin): String {
        val pref = runCatching { PrefUtils.getLoginUrl(app) }.getOrDefault("")
        if (pref.isNotBlank()) return pref
        return plugin.loginSteps.firstOrNull()?.url?.substringBefore('?').orEmpty()
    }

    private fun effectiveWebviewConfig(plugin: Plugin, loginUrl: String): com.luminaauth.plugin.WebviewFallbackConfig {
        val cfg = plugin.fallback.webview
        val pageHost = runCatching { Uri.parse(cfg.loginPageUrl).host }.getOrNull()
        val actionHost = runCatching { Uri.parse(loginUrl).host }.getOrNull()
        val baseHosts = cfg.allowedHosts.ifEmpty { plugin.hosts }
        return cfg.copy(
            allowedHosts = (baseHosts + listOfNotNull(actionHost, pageHost))
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .distinct(),
        )
    }

    private fun codeMessage(code: String): String = when (code) {
        FallbackProtocol.Code.PASSWORD_WRONG -> "账号或密码错误"
        FallbackProtocol.Code.CAPTCHA -> "需要验证码/滑块验证，请在通知打开后手动完成"
        FallbackProtocol.Code.HOST_NOT_ALLOWED -> "登录页所在域名不在允许列表内"
        FallbackProtocol.Code.NO_WEBVIEW -> "系统 WebView 不可用"
        FallbackProtocol.Code.SSL_ERROR -> "登录页证书校验失败"
        FallbackProtocol.Code.ACCOUNT_LOCKED -> "账号已被锁定或限制"
        FallbackProtocol.Code.TIMEOUT_TOTAL -> "页面认证超时"
        FallbackProtocol.Code.TIMEOUT_LOAD -> "登录页加载超时"
        FallbackProtocol.Code.TIMEOUT_DOM -> "登录表单加载超时"
        FallbackProtocol.Code.TIMEOUT_VERIFY -> "等待认证结果超时"
        FallbackProtocol.Code.JS_BLOCKED -> "页面脚本不可用"
        FallbackProtocol.Code.NO_FORM -> "未找到登录表单"
        FallbackProtocol.Code.INJECT_FAILED -> "表单填写失败"
        FallbackProtocol.Code.PAGE_ERROR -> "页面加载失败"
        FallbackProtocol.Code.RENDER_GONE -> "WebView 渲染进程退出"
        FallbackProtocol.Code.USER_CANCEL -> "已取消后台认证"
        else -> "登录失败: $code"
    }

    private fun logAuth(msg: String) {
        LogBuffer.add("AUTH_FLOW", msg.take(480))
    }
}
