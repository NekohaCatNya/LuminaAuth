package com.luminaauth.fallback

import android.annotation.SuppressLint
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.luminaauth.NativeBridge
import com.luminaauth.plugin.WebviewFallbackConfig
import org.json.JSONObject

/**
 * WebView 兜底 A（无窗口）/ C（透明离屏或手动可见）的 Kotlin 平台壳。
 *
 * 页面执行器状态机、DOM/注入/校验 JS 生成、成功/失败规则判定、重试与超时决策全部在 C++
 * （fallback_engine.cpp）完成；这里只负责 Android WebView 的加载、evaluateJavascript、
 * 回调转发、主线程计时器和 WebView 配置等无法绕开的平台操作。
 */
class WebViewRunner(
    private val webView: WebView,
    private val request: FallbackRequest,
    @Suppress("unused") private val cfg: WebviewFallbackConfig,
    @Suppress("unused") private val timeouts: RunnerTimeouts,
    private val isCancelled: () -> Boolean,
    @Suppress("unused") private val onProgress: (String) -> Unit = {},
    private val onResult: (code: String, detail: String, selectorHit: Boolean) -> Unit,
) {
    data class RunnerTimeouts(
        val totalMs: Long,
        val loadMs: Long,
        val domMs: Long,
        val verifyMs: Long,
    )

    private val main = Handler(Looper.getMainLooper())
    private var handle: Long = 0L
    private var stopped = false
    private var configured = false
    private var currentGen = 0
    private var phaseTimer: Runnable? = null
    private var pollTimer: Runnable? = null
    private var totalTimer: Runnable? = null

    init {
        handle = runCatching { NativeBridge.nativeFallbackRunnerCreate(request.toJson()) }.getOrDefault(0L)
    }

    fun start() {
        if (stopped) return
        if (handle == 0L) {
            stopped = true
            onResult(FallbackProtocol.Code.PAGE_ERROR, "native_runner_create_failed", false)
            return
        }
        handleAction(dispatch(event("start")), initial = true)
    }

    fun stop() {
        stopped = true
        clearAllTimers()
        destroyNative()
    }

    /** 用户在可见前台页面完成验证码/滑块并确认后调用：交给原生状态机产出结果。 */
    fun manualConfirm() {
        if (stopped || handle == 0L) return
        handleAction(dispatch(event("manual_confirm")))
    }

    private fun event(type: String): JSONObject = JSONObject().put("type", type)

    private fun dispatch(ev: JSONObject): JSONObject {
        val h = handle
        if (stopped || h == 0L) return JSONObject().put("action", "none")
        val raw = runCatching {
            NativeBridge.nativeFallbackRunnerEvent(h, ev.toString())
        }.getOrNull()
        if (raw.isNullOrEmpty()) return JSONObject().put("action", "none")
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject().put("action", "none"))
    }

    private fun destroyNative() {
        val h = handle
        handle = 0L
        if (h != 0L) runCatching { NativeBridge.nativeFallbackRunnerDestroy(h) }
    }

    private fun handleAction(action: JSONObject, initial: Boolean = false) {
        if (stopped) return
        when (action.optString("action", "none")) {
            "none" -> Unit
            "finish" -> finishFromNative(action)
            "load" -> {
                clearPhaseTimer()
                clearPollTimer()
                val gen = action.optInt("gen", currentGen)
                currentGen = gen
                val totalMs = action.optLong("totalMs", -1L)
                if (initial && totalMs > 0L && totalTimer == null) {
                    scheduleTotal(totalMs)
                }
                ensureConfigured()
                schedulePhase("load", gen, action.optLong("timeoutMs", 8000L))
                webView.loadUrl(action.optString("url"))
            }
            "dom" -> {
                clearPhaseTimer()
                clearPollTimer()
                val gen = action.optInt("gen", currentGen)
                currentGen = gen
                ensureConfigured()
                schedulePhase("dom", gen, action.optLong("timeoutMs", 4000L))
                startEvaluating(action.optString("js"), gen, "dom_result")
            }
            "inject" -> {
                clearPhaseTimer()
                clearPollTimer()
                val gen = action.optInt("gen", currentGen)
                currentGen = gen
                ensureConfigured()
                evaluateAndDispatch(action.optString("js"), gen, "inject_result")
            }
            "verify" -> {
                clearPhaseTimer()
                clearPollTimer()
                val gen = action.optInt("gen", currentGen)
                currentGen = gen
                ensureConfigured()
                schedulePhase("verify", gen, action.optLong("timeoutMs", 15000L))
                startEvaluating(action.optString("js"), gen, "verify_result")
            }
            "manual" -> {
                clearPhaseTimer()
                clearPollTimer()
            }
            "poll_dom", "poll_verify" -> {
                val gen = action.optInt("gen", currentGen)
                currentGen = gen
                val resultType = if (action.optString("action") == "poll_dom") "dom_result" else "verify_result"
                schedulePoll(
                    action.optLong("delayMs", 300L),
                    action.optString("js"),
                    gen,
                    resultType,
                )
            }
        }
    }

    private fun ensureConfigured() {
        if (configured) return
        configured = true
        configureWebView()
        webView.webViewClient = client
        webView.webChromeClient = chromeClient
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = false
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setSupportMultipleWindows(false)
        // 不少 SPA 会懒加载图片/组件，验证码也需要显示图片；保持图片加载开启。
        s.loadsImagesAutomatically = true
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.setGeolocationEnabled(false)
        // 禁止 HTTPS 页面加载 HTTP 混合内容，避免降级被中间人利用。
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        val ua = s.userAgentString.orEmpty()
        if (!ua.contains(UA_SUFFIX)) s.userAgentString = ua + " " + UA_SUFFIX
        // 跨域 iframe（统一认证/SSO 常见）需要第三方 Cookie；只在本应用 WebView 内生效。
        runCatching {
            val cm = android.webkit.CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(webView, true)
        }
    }

    private fun scheduleTotal(ms: Long) {
        val r = Runnable {
            totalTimer = null
            if (stopped) return@Runnable
            handleAction(dispatch(event("total_timeout")))
        }
        totalTimer = r
        main.postDelayed(r, ms.coerceAtLeast(500L))
    }

    private fun schedulePhase(kind: String, gen: Int, ms: Long) {
        clearPhaseTimer()
        val r = Runnable {
            phaseTimer = null
            if (stopped) return@Runnable
            val ev = event("${kind}_timeout").put("gen", gen)
            if (kind != "verify") ev.put("cancelled", isCancelled())
            handleAction(dispatch(ev))
        }
        phaseTimer = r
        main.postDelayed(r, ms.coerceAtLeast(500L))
    }

    private fun schedulePoll(delayMs: Long, js: String, gen: Int, resultType: String) {
        clearPollTimer()
        val r = Runnable {
            pollTimer = null
            if (stopped) return@Runnable
            if (isCancelled()) {
                handleAction(dispatch(event("cancel")))
                return@Runnable
            }
            evaluateAndDispatch(js, gen, resultType)
        }
        pollTimer = r
        main.postDelayed(r, delayMs.coerceAtLeast(0L))
    }

    private fun startEvaluating(js: String, gen: Int, resultType: String) {
        if (stopped) return
        if (isCancelled()) {
            handleAction(dispatch(event("cancel")))
            return
        }
        evaluateAndDispatch(js, gen, resultType)
    }

    private fun evaluateAndDispatch(js: String, gen: Int, resultType: String) {
        if (stopped) return
        webView.evaluateJavascript(js) { value ->
            if (stopped) return@evaluateJavascript
            val ev = event(resultType).put("gen", gen)
            if (value != null) ev.put("raw", value)
            handleAction(dispatch(ev))
        }
    }

    private fun finishFromNative(action: JSONObject) {
        if (stopped) return
        stopped = true
        clearAllTimers()
        val code = action.optString("code")
        val detail = action.optString("detail")
        val hit = action.optBoolean("selectorHit", false)
        val logLine = action.optString("logLine")
        if (logLine.isNotEmpty()) {
            FallbackClient.appendLog(webView.context, logLine)
        }
        destroyNative()
        onResult(code, detail, hit)
    }

    private fun clearPhaseTimer() {
        phaseTimer?.let { main.removeCallbacks(it) }
        phaseTimer = null
    }

    private fun clearPollTimer() {
        pollTimer?.let { main.removeCallbacks(it) }
        pollTimer = null
    }

    private fun clearAllTimers() {
        clearPhaseTimer()
        clearPollTimer()
        totalTimer?.let { main.removeCallbacks(it) }
        totalTimer = null
    }

    private fun dispatchShouldOverride(url: String): Boolean {
        val res = dispatch(event("should_override").put("url", url).put("isMainFrame", true))
        handleAction(res)
        return res.optBoolean("block", false)
    }

    private val client = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, req: WebResourceRequest?): Boolean {
            if (req == null) return true
            if (!req.isForMainFrame) return false
            val url = req.url?.toString() ?: return true
            return dispatchShouldOverride(url)
        }

        @Deprecated("Deprecated in Java")
        override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
            val u = url ?: return true
            return dispatchShouldOverride(u)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            if (stopped) return
            handleAction(dispatch(event("page_finished").put("gen", currentGen)))
        }

        override fun onReceivedError(view: WebView?, req: WebResourceRequest?, error: WebResourceError?) {
            if (stopped || req == null || !req.isForMainFrame) return
            val ev = event("main_error")
                .put("isMainFrame", true)
                .put("errorCode", error?.errorCode ?: -1)
                .put("cancelled", isCancelled())
            handleAction(dispatch(ev))
        }

        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            if (stopped) {
                runCatching { handler?.cancel() }
                return
            }
            val url = error?.url.orEmpty()
            val res = dispatch(event("ssl_error").put("url", url))
            if (res.optString("ssl", "cancel") == "proceed") {
                runCatching { handler?.proceed() }
            } else {
                runCatching { handler?.cancel() }
            }
            handleAction(res)
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            if (!stopped) handleAction(dispatch(event("render_gone")))
            // 返回 true 表示宿主已处理，系统不再杀进程
            return true
        }
    }

    private val chromeClient = object : WebChromeClient() {
        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            result?.confirm(); return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            result?.confirm(); return true
        }

        override fun onJsPrompt(
            view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?,
        ): Boolean {
            result?.cancel(); return true
        }
    }

    companion object {
        private const val UA_SUFFIX = "LuminaAuthFallback/1.0"

        fun timeoutsFor(request: FallbackRequest, headless: Boolean): RunnerTimeouts {
            val o = runCatching {
                JSONObject(NativeBridge.nativeFallbackTimeouts(request.toJson(), headless))
            }.getOrNull()
            return RunnerTimeouts(
                totalMs = o?.optLong("totalMs", 15000L) ?: 15000L,
                loadMs = o?.optLong("loadMs", 8000L) ?: 8000L,
                domMs = o?.optLong("domMs", 4000L) ?: 4000L,
                verifyMs = o?.optLong("verifyMs", 8000L) ?: 8000L,
            )
        }
    }
}
