package com.luminaauth.fallback

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.net.http.SslError
import com.luminaauth.plugin.WebviewFallbackConfig
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * A（无窗口 WebView）和 C（普通时透明离屏 / manual_required 时可见页面）共用的页面执行器：
 * 加载登录页 → 等待 DOM/表单 → 注入账号密码与 extra_fields → 提交 → 轮询成功/失败规则；
 * manual_required 时只预填不自动提交，等待用户在可见页面完成验证后点击继续。
 * 所有 WebView 回调都在主线程；generation 递增用于丢弃旧页面/旧回调。
 */
class WebViewRunner(
    private val webView: WebView,
    private val request: FallbackRequest,
    private val cfg: WebviewFallbackConfig,
    private val timeouts: RunnerTimeouts,
    private val isCancelled: () -> Boolean,
    private val onProgress: (String) -> Unit = {},
    private val onResult: (code: String, detail: String, selectorHit: Boolean) -> Unit,
) {
    data class RunnerTimeouts(
        val totalMs: Long,
        val loadMs: Long,
        val domMs: Long,
        val verifyMs: Long,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val startAt = SystemClock.elapsedRealtime()
    private var phase = "idle"
    private var generation = 0
    private var finished = false
    private var retriesLeft = cfg.retry.coerceIn(0, 5)
    private var iframeFollowed = false
    private var verifyStartedAt = 0L
    private var selectorHit = false
    private var domNullCount = 0
    private val manualMode: Boolean get() = request.manualRequired
    private val effectiveHosts: List<String> = buildList {
        addAll(request.allowedHosts)
        addAll(cfg.allowedHosts)
        if (isEmpty()) {
            Uri.parse(request.loginUrl).host?.let { add(it) }
        }
    }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()

    private var loadRunnable: Runnable? = null
    private var domRunnable: Runnable? = null
    private var verifyDeadlineRunnable: Runnable? = null
    private var pollRunnable: Runnable? = null
    private val totalRunnable = Runnable {
        if (!finished) finish(FallbackProtocol.Code.TIMEOUT_TOTAL, "total_timeout", selectorHit)
    }

    fun start() {
        if (finished) return
        val myGen = ++generation
        handler.postDelayed(totalRunnable, timeouts.totalMs)
        val uri = runCatching { Uri.parse(request.loginUrl) }.getOrNull()
        if (uri == null || !hostAllowed(uri)) {
            finish(FallbackProtocol.Code.HOST_NOT_ALLOWED, "login_url_host", false)
            return
        }
        configureWebView()
        webView.webViewClient = client
        webView.webChromeClient = object : WebChromeClient() {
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
        loadPage(myGen, request.loginUrl, timeouts.loadMs)
    }

    fun stop() {
        if (finished) return
        finished = true
        generation++
        clearAllTimers()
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
        s.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        val ua = s.userAgentString.orEmpty()
        if (!ua.contains(UA_SUFFIX)) s.userAgentString = ua + " " + UA_SUFFIX
        // 跨域 iframe（统一认证/SSO 常见）需要第三方 Cookie；只在本应用 WebView 内生效。
        runCatching {
            val cm = android.webkit.CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(webView, true)
        }
    }

    private fun loadPage(myGen: Int, url: String, timeoutMs: Long) {
        if (finished || myGen != generation) return
        phase = "load"
        onProgress("load")
        loadRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!finished && myGen == generation && phase == "load") {
                fail(FallbackProtocol.Code.TIMEOUT_LOAD, "load_timeout")
            }
        }
        loadRunnable = r
        handler.postDelayed(r, timeoutMs.coerceAtLeast(500L))
        webView.loadUrl(url)
    }

    private fun handleMainFrameNavigation(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return true
        if (hostAllowed(uri)) return false
        // 已经注入并提交账号密码后，门户常会跳到外部的认证成功页/校园主页；
        // 此时不再注入任何凭据，允许跟随跳转并继续按 success/fail 规则判定。
        if (phase == "inject" || phase == "verify" || phase == "manual") return false
        fail(FallbackProtocol.Code.HOST_NOT_ALLOWED, "url_host_denied")
        return true
    }

    private val client = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, req: WebResourceRequest?): Boolean {
            if (req == null) return true
            if (!req.isForMainFrame) return false
            val uri = req.url ?: return true
            return handleMainFrameNavigation(uri)
        }

        @Deprecated("Deprecated in Java")
        override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
            val uri = url?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: return true
            return handleMainFrameNavigation(uri)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            if (finished || phase != "load") return
            loadRunnable?.let { handler.removeCallbacks(it) }
            loadRunnable = null
            startDomWait(generation)
        }

        override fun onReceivedError(view: WebView?, req: WebResourceRequest?, error: WebResourceError?) {
            if (finished || req == null || !req.isForMainFrame) return
            // ERR_ABORTED 常由 JS/meta 跳转或重定向取消当前导航产生，不是页面错误。
            if (error?.errorCode == -3) return // ERROR_ABORTED：JS/meta 跳转取消当前导航
            // 提交后跳转到成功页失败时，仍让 verify 轮询/服务侧 check 决定结果，避免重复提交。
            // 手动验证阶段同样不因跳转/资源错误直接结束，由用户和总超时控制。
            if (phase == "verify" || phase == "manual") return
            fail(FallbackProtocol.Code.PAGE_ERROR, "main_frame_error")
        }

        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            val url = error?.url.orEmpty()
            val uri = runCatching { Uri.parse(url) }.getOrNull()
            // 校园网门户常使用自签名/过期证书（HTTP 插件链路同样允许信任兜底）。
            // 仅对白名单主机的证书错误放行；非白名单子资源（统计/广告等）直接取消，不影响整页。
            if (uri != null && hostAllowed(uri)) {
                try { handler?.proceed(); return } catch (_: Throwable) {}
            }
            try { handler?.cancel() } catch (_: Throwable) {}
            if (phase == "load" && uri?.host != null && uri.host == runCatching { Uri.parse(request.loginUrl).host }.getOrNull()) {
                if (!finished) finish(FallbackProtocol.Code.SSL_ERROR, "ssl_error", selectorHit)
            }
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            // 返回 true 表示宿主已处理，系统不再杀进程
            if (!finished) finish(FallbackProtocol.Code.RENDER_GONE, "render_gone", selectorHit)
            return true
        }
    }

    private fun startDomWait(myGen: Int) {
        if (finished || myGen != generation) return
        phase = "dom"
        onProgress("dom")
        domNullCount = 0
        domRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!finished && myGen == generation && phase == "dom") {
                fail(FallbackProtocol.Code.TIMEOUT_DOM, "dom_timeout")
            }
        }
        domRunnable = r
        handler.postDelayed(r, timeouts.domMs.coerceAtLeast(500L))
        pollDom(myGen)
    }

    private fun pollDom(myGen: Int) {
        if (finished || myGen != generation || phase != "dom") return
        if (isCancelled()) { finish(FallbackProtocol.Code.USER_CANCEL, "cancelled", selectorHit); return }
        webView.evaluateJavascript(buildDomJs(), object : ValueCallback<String?> {
            override fun onReceiveValue(value: String?) {
                if (finished || myGen != generation || phase != "dom") return
                val obj = parseJsJson(value)
                if (obj == null) {
                    // 页面 JS/meta 跳转期间 evaluateJavascript 可能短暂返回 null：先重试，
                    // 连续多次都拿不到结果才判定 JS 不可用，避免正常跳转被误判 JS_BLOCKED。
                    domNullCount++
                    if (domNullCount >= 12) {
                        fail(FallbackProtocol.Code.JS_BLOCKED, "readystate_null")
                    } else {
                        schedulePoll { pollDom(myGen) }
                    }
                    return
                }
                domNullCount = 0
                if (obj.optBoolean("ok", false)) {
                    domRunnable?.let { handler.removeCallbacks(it) }
                    domRunnable = null
                    beginInject(myGen)
                } else {
                    schedulePoll { pollDom(myGen) }
                }
            }
        })
    }

    private fun beginInject(myGen: Int) {
        if (finished || myGen != generation) return
        phase = "inject"
        onProgress("inject")
        webView.evaluateJavascript(buildInjectJs(), object : ValueCallback<String?> {
            override fun onReceiveValue(value: String?) {
                if (finished || myGen != generation) return
                val obj = parseJsJson(value)
                if (obj == null) {
                    fail(FallbackProtocol.Code.JS_BLOCKED, "inject_null")
                    return
                }
                val err = obj.optString("error")
                if (err == "CROSS_ORIGIN") {
                    val src = obj.optString("src")
                    if (!iframeFollowed && src.isNotBlank()) {
                        iframeFollowed = true
                        val uri = runCatching { Uri.parse(src) }.getOrNull()
                        if (uri == null || !hostAllowed(uri)) {
                            fail(FallbackProtocol.Code.HOST_NOT_ALLOWED, "iframe_host")
                            return
                        }
                        clearPageTimers()
                        val nextGen = ++generation
                        phase = "load"
                        loadPage(nextGen, src, timeouts.domMs.coerceAtLeast(1000L))
                    } else {
                        fail(FallbackProtocol.Code.NO_FORM, "iframe_cross")
                    }
                    return
                }
                if (err.isNotEmpty()) {
                    val code = when (err) {
                        "INJECT_FAILED" -> FallbackProtocol.Code.INJECT_FAILED
                        else -> FallbackProtocol.Code.NO_FORM
                    }
                    fail(code, err.lowercase())
                    return
                }
                selectorHit = obj.optBoolean("selectorHit", false) || obj.optBoolean("submitHit", false)
                if (manualMode) startManualWait(myGen) else startVerify(myGen)
            }
        })
    }

    private fun startManualWait(myGen: Int) {
        if (finished || myGen != generation) return
        phase = "manual"
        onProgress("manual")
    }

    /** 用户在可见前台页面完成验证码/滑块并确认后调用：交给协调器做在线校验。 */
    fun manualConfirm() {
        if (finished) return
        if (phase != "manual") return
        finish(FallbackProtocol.Code.PAGE_SUCCESS, "manual_confirm", selectorHit)
    }

    private fun startVerify(myGen: Int) {
        if (finished || myGen != generation) return
        phase = "verify"
        onProgress("verify")
        verifyStartedAt = SystemClock.elapsedRealtime()
        verifyDeadlineRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!finished && myGen == generation && phase == "verify") {
                fail(FallbackProtocol.Code.TIMEOUT_VERIFY, "verify_timeout")
            }
        }
        verifyDeadlineRunnable = r
        handler.postDelayed(r, timeouts.verifyMs.coerceAtLeast(500L))
        pollVerify(myGen)
    }

    private fun pollVerify(myGen: Int) {
        if (finished || myGen != generation || phase != "verify") return
        if (isCancelled()) { finish(FallbackProtocol.Code.USER_CANCEL, "cancelled", selectorHit); return }
        webView.evaluateJavascript(buildVerifyJs(), object : ValueCallback<String?> {
            override fun onReceiveValue(value: String?) {
                if (finished || myGen != generation || phase != "verify") return
                val obj = parseJsJson(value)
                if (obj == null) {
                    // 页面正在跳转/JS 暂不可用：继续轮询直到 verify 截止
                    schedulePoll { pollVerify(myGen) }
                    return
                }
                val href = obj.optString("href")
                val text = obj.optString("text")
                val cap = obj.optBoolean("cap", false)
                // fail 优先于 success
                for (t in cfg.fail.textContains) {
                    if (t.isNotEmpty() && text.contains(t, ignoreCase = true)) {
                        finish(classifyFailText(t), "fail_text", selectorHit)
                        return
                    }
                }
                if (cap) {
                    finish(FallbackProtocol.Code.CAPTCHA, "captcha_selector", selectorHit)
                    return
                }
                val successPresent = cfg.success.present || cfg.success.urlContains.isNotEmpty() ||
                    cfg.success.textContains.isNotEmpty()
                if (successPresent) {
                    val urlOk = cfg.success.urlContains.any { it.isNotEmpty() && href.contains(it, ignoreCase = true) }
                    val textOk = cfg.success.textContains.any { it.isNotEmpty() && text.contains(it, ignoreCase = true) }
                    if (urlOk || textOk) {
                        finish(FallbackProtocol.Code.PAGE_SUCCESS, "success_rule", selectorHit)
                        return
                    }
                } else if (SystemClock.elapsedRealtime() - verifyStartedAt >= 1200L) {
                    // 没有显式成功规则时：注入提交完成后交给服务侧 check 复核
                    finish(FallbackProtocol.Code.PAGE_SUCCESS, "no_success_rule", selectorHit)
                    return
                }
                schedulePoll { pollVerify(myGen) }
            }
        })
    }

    private fun schedulePoll(task: () -> Unit) {
        pollRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { task() }
        pollRunnable = r
        handler.postDelayed(r, POLL_MS)
    }

    private fun fail(code: String, detail: String, hit: Boolean = selectorHit) {
        if (finished) return
        if (isRetryable(code) && retriesLeft > 0 && !isCancelled() &&
            SystemClock.elapsedRealtime() - startAt < timeouts.totalMs - 1500L) {
            retriesLeft--
            clearPageTimers()
            phase = "idle"
            iframeFollowed = false
            selectorHit = false
            val nextGen = ++generation
            loadPage(nextGen, request.loginUrl, timeouts.loadMs)
            return
        }
        finish(code, detail, hit)
    }

    private fun finish(code: String, detail: String, hit: Boolean) {
        if (finished) return
        finished = true
        generation++
        clearAllTimers()
        val elapsed = SystemClock.elapsedRealtime() - startAt
        val host = runCatching { Uri.parse(request.loginUrl).host.orEmpty() }.getOrDefault("")
        // 只记结构化结果，不记密码、不记整页文本
        FallbackClient.appendLog(
            webView.context,
            "rid=${request.requestId} stage=${request.stage} method=${request.stage} host=$host " +
                "result=$code reason=$detail selector_hit=${if (hit) 1 else 0} elapsed_ms=$elapsed"
        )
        onResult(code, detail, hit)
    }

    private fun clearPageTimers() {
        loadRunnable?.let { handler.removeCallbacks(it) }; loadRunnable = null
        domRunnable?.let { handler.removeCallbacks(it) }; domRunnable = null
        verifyDeadlineRunnable?.let { handler.removeCallbacks(it) }; verifyDeadlineRunnable = null
        pollRunnable?.let { handler.removeCallbacks(it) }; pollRunnable = null
    }

    private fun clearAllTimers() {
        clearPageTimers()
        handler.removeCallbacks(totalRunnable)
    }

    private fun isRetryable(code: String): Boolean =
        code == FallbackProtocol.Code.TIMEOUT_LOAD ||
            code == FallbackProtocol.Code.PAGE_ERROR ||
            code == FallbackProtocol.Code.TIMEOUT_DOM

    private fun classifyFailText(matched: String): String {
        val t = matched.lowercase()
        return when {
            t.contains("验证码") || t.contains("滑块") || t.contains("captcha") || t.contains("slide") ->
                FallbackProtocol.Code.CAPTCHA
            t.contains("锁定") || t.contains("冻结") || t.contains("停用") || t.contains("欠费") ->
                FallbackProtocol.Code.ACCOUNT_LOCKED
            else -> FallbackProtocol.Code.PASSWORD_WRONG
        }
    }

    private fun hostAllowed(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase() ?: return false
        val port = uri.port
        val effectivePort = if (port >= 0) port else if (scheme == "https") 443 else 80
        return effectiveHosts.any { entry ->
            if (entry == host) return@any true          // 只写主机名：任意端口都允许
            val colon = entry.lastIndexOf(':')
            // host:port 写法精确匹配端口；IPv6 字面量保留 host-only 或 [host] 匹配
            if (colon > 0 && entry.indexOf(':') == colon) {
                val eHost = entry.substring(0, colon)
                val ePort = entry.substring(colon + 1).toIntOrNull()
                eHost == host && ePort == effectivePort
            } else {
                entry == "[$host]" || entry == "[$host]:$effectivePort"
            }
        }
    }

    private fun capSelector(): String {
        val configured = cfg.fail.selectorExists.trim()
        return configured.ifEmpty { DEFAULT_CAPTCHA_SELECTOR }
    }

    private fun parseJsJson(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed == "null" || trimmed == "\"\"") return null
        val unwrapped = try {
            if (trimmed.startsWith("\"")) (JSONTokener(trimmed).nextValue() as? String) ?: trimmed else trimmed
        } catch (_: Throwable) {
            trimmed
        }
        return try { JSONObject(unwrapped) } catch (_: Throwable) { null }
    }

    private fun buildDomJs(): String {
        val waitSel = if (iframeFollowed) "" else cfg.waitForSelector
        val iframeSel = if (iframeFollowed) "" else cfg.iframeSelector
        val userSel = cfg.usernameSelector
        val passSel = cfg.passwordSelector
        val allowedHostsJson = JSONArray(effectiveHosts).toString()
        // JS/SPA 页面常常先 readyState=complete 再异步渲染表单：DOM 阶段同时等待
        // wait_for_selector / iframe_selector / 用户名密码输入框出现，而不是立刻判 NO_FORM。
        return """(function(){
  try {
    var r = String(document.readyState || '');
    var waitSel = ${JSONObject.quote(waitSel)};
    var iframeSel = ${JSONObject.quote(iframeSel)};
    var userSel = ${JSONObject.quote(userSel)};
    var passSel = ${JSONObject.quote(passSel)};
    var allowedHosts = $allowedHostsJson;
    function frameUrl(fr){
      var s = '';
      try {
        s = String(fr.src || '');
        if (!s || s === 'about:blank') {
          s = String(fr.getAttribute('data-src') || fr.getAttribute('data-url') || '');
        }
      } catch(e) {}
      if (s) { try { return new URL(s, location.href).href; } catch(e) {} }
      return s;
    }
    function hostOk(src){
      try {
        var u = new URL(src, location.href);
        if (u.protocol !== 'http:' && u.protocol !== 'https:') return false;
        var h = String(u.hostname || '').toLowerCase();
        var p = String(u.port || (u.protocol === 'https:' ? '443' : '80'));
        var hp = h + ':' + p;
        for (var i = 0; i < allowedHosts.length; i++) {
          var e = String(allowedHosts[i] || '').toLowerCase();
          if (e === h || e === hp || e === '[' + h + ']' || e === '[' + h + ']:' + p) return true;
        }
      } catch(e) {}
      return false;
    }
    function usable(el){
      if(!el) return false;
      var t = String(el.tagName || '').toLowerCase();
      if(t === 'input' && String(el.type || '').toLowerCase() === 'hidden') return false;
      if(el.disabled) return false;
      try {
        var w = (el.ownerDocument && el.ownerDocument.defaultView) || window;
        var p = el;
        while(p && p.nodeType === 1){
          var cs = w.getComputedStyle ? w.getComputedStyle(p) : null;
          if(cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse')) return false;
          p = p.parentElement;
        }
      } catch(e) {}
      return true;
    }
    function pick(root, sel){
      if(!sel) return null;
      var list = null; try { list = root.querySelectorAll(sel); } catch(e) { return null; }
      for(var i = 0; i < list.length; i++){ if(usable(list[i])) return list[i]; }
      return null;
    }
    function hasForm(doc){
      var p = passSel ? pick(doc, passSel) : null;
      var u = userSel ? pick(doc, userSel) : null;
      if(passSel && userSel) return !!(p && u);
      if(passSel) return !!p;
      if(userSel) return !!u;
      return true;
    }
    var waitOk = true;
    if (waitSel) {
      try { waitOk = !!document.querySelector(waitSel); } catch(e) { waitOk = false; }
    } else {
      waitOk = (r === 'complete' || r === 'interactive');
    }
    if (!waitOk) return JSON.stringify({ready: r, ok: false});
    var doc = document;
    if (iframeSel) {
      var fr = null;
      try { fr = document.querySelector(iframeSel); } catch(e) {}
      if (fr) {
        var fd = null;
        var cross = false;
        try { fd = fr.contentDocument; if (!fd) cross = true; } catch(e) { cross = true; }
        var fu = frameUrl(fr);
        if (cross) {
          // 跨域 iframe：交给 inject 阶段读取 src/data-src 后顶层跳转（仍由 hostOk 决定是否允许）
          return JSON.stringify({ready: r, ok: true});
        }
        if (hasForm(fd)) return JSON.stringify({ready: r, ok: true});
        var rawSrc = '';
        try { rawSrc = String(fr.getAttribute('src') || ''); } catch(e) {}
        if ((!rawSrc || rawSrc === 'about:blank') && fu && fu !== 'about:blank' && hostOk(fu)) {
          // 懒加载 iframe：原生 src 为空，data-src 指向登录页，交给 inject 顶层跳转
          return JSON.stringify({ready: r, ok: true});
        }
        return JSON.stringify({ready: r, ok: false});
      }
    }
    if (hasForm(doc)) return JSON.stringify({ready: r, ok: true});
    // 未配置 iframe_selector 时也自动查找同源 iframe；跨域且主机在白名单内的 iframe 交给 inject 跟随。
    try {
      var frs = document.querySelectorAll('iframe,frame');
      for (var i = 0; i < frs.length; i++) {
        var cd = null;
        try { cd = frs[i].contentDocument; } catch(e) { cd = null; }
        if (cd) {
          if (hasForm(cd)) return JSON.stringify({ready: r, ok: true});
        } else {
          var u = frameUrl(frs[i]);
          if (u && u !== 'about:blank' && hostOk(u)) return JSON.stringify({ready: r, ok: true});
        }
      }
    } catch(e) {}
    return JSON.stringify({ready: r, ok: false});
  } catch(e) {
    return JSON.stringify({ready: '', ok: false});
  }
})()""".trim()
    }

    private fun buildInjectJs(): String {
        val userSel = JSONObject.quote(cfg.usernameSelector)
        val passSel = JSONObject.quote(cfg.passwordSelector)
        val submitSel = JSONObject.quote(cfg.submitSelector)
        val iframeSel = JSONObject.quote(if (iframeFollowed) "" else cfg.iframeSelector)
        val allowedHostsJson = JSONArray(effectiveHosts).toString()
        val extra = JSONArray()
        cfg.extraFields.forEach {
            extra.put(JSONObject().apply {
                put("selector", it.selector)
                put("value", it.value)
                put("event", it.event)
            })
        }
        val extraJson = extra.toString()
        val user = JSONObject.quote(request.username)
        val pass = JSONObject.quote(request.password)
        val isp = JSONObject.quote(request.isp)
        val manualFlag = if (manualMode) "true" else "false"
        return """(function(){
  try {
    var extra = $extraJson;
    var allowedHosts = $allowedHostsJson;
    var userSel = $userSel;
    var passSel = $passSel;
    var submitSel = $submitSel;
    var manualMode = $manualFlag;
    var loginUser = $user;
    var loginPass = $pass;
    var isp = $isp;
    function expand(v){
      var s = String(v == null ? '' : v);
      s = s.split('${'$'}{isp}').join(isp);
      s = s.split('${'$'}{username}').join(loginUser);
      s = s.split('${'$'}{password}').join(loginPass);
      return s;
    }
    function usable(el){
      if(!el) return false;
      var t = String(el.tagName || '').toLowerCase();
      if(t === 'input' && String(el.type || '').toLowerCase() === 'hidden') return false;
      if(el.disabled) return false;
      try {
        var w = (el.ownerDocument && el.ownerDocument.defaultView) || window;
        var p = el;
        while(p && p.nodeType === 1){
          var cs = w.getComputedStyle ? w.getComputedStyle(p) : null;
          if(cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse')) return false;
          p = p.parentElement;
        }
      } catch(e) {}
      return true;
    }
    function scoreField(el, isUser){
      var attrs = ' ' + String((el.name || '') + ' ' + (el.id || '') + ' ' +
        (el.getAttribute ? (el.getAttribute('autocomplete') || '') : '') + ' ' +
        (el.getAttribute ? (el.getAttribute('placeholder') || '') : '') + ' ' +
        (el.getAttribute ? (el.getAttribute('aria-label') || '') : '') + ' ' +
        String(el.className || '')).toLowerCase() + ' ';
      var sc = 0;
      var tp = String(el.type || 'text').toLowerCase();
      if(isUser){
        if(/(username|user|account|login|uname|student|学号|账号|用户|手机|email|邮箱)/.test(attrs)) sc += 8;
        if((el.getAttribute && (el.getAttribute('autocomplete') || '').toLowerCase()) === 'username') sc += 6;
        if(/search|搜索|captcha|verify|验证码|code/.test(attrs)) sc -= 8;
        if(tp === 'password' || tp === 'hidden' || tp === 'checkbox' || tp === 'radio' || tp === 'submit' || tp === 'button' || tp === 'file' || tp === 'image') sc -= 20;
        else sc += 1;
      } else {
        if(tp === 'password') sc += 10;
        if(/password|passwd|pwd|密码/.test(attrs)) sc += 4;
        if(tp !== 'password') sc -= 10;
      }
      return sc;
    }
    function pick(root, sel, isUser, strict){
      if(!sel) return null;
      var list = null; try { list = root.querySelectorAll(sel); } catch(e) { return null; }
      var best = null, bestScore = -9999, fallback = null;
      for (var i = 0; i < list.length; i++) {
        var el = list[i];
        if (!fallback) fallback = el;
        if (!usable(el)) continue;
        var sc = scoreField(el, isUser);
        if (sc > bestScore) { best = el; bestScore = sc; }
      }
      if (best) return best;
      return strict ? null : fallback;
    }
    function hostOk(src){
      try {
        var u = new URL(src, location.href);
        if (u.protocol !== 'http:' && u.protocol !== 'https:') return false;
        var h = String(u.hostname || '').toLowerCase();
        var p = String(u.port || (u.protocol === 'https:' ? '443' : '80'));
        var hp = h + ':' + p;
        for (var i = 0; i < allowedHosts.length; i++) {
          var e = String(allowedHosts[i] || '').toLowerCase();
          if (e === h || e === hp || e === '[' + h + ']' || e === '[' + h + ']:' + p) return true;
        }
      } catch(e) {}
      return false;
    }
    function frameUrl(fr){
      var s = '';
      try {
        s = String(fr.src || '');
        if (!s || s === 'about:blank') {
          s = String(fr.getAttribute('data-src') || fr.getAttribute('data-url') || '');
        }
      } catch(e) {}
      if (s) { try { return new URL(s, location.href).href; } catch(e) {} }
      return s;
    }
    function docHasForm(doc){
      return !!(pick(doc, passSel, false, true) && pick(doc, userSel, true, true));
    }
    var d = document;
    var iframeSel = $iframeSel;
    var configuredFrame = false;
    if (iframeSel) {
      var fr = null; try { fr = document.querySelector(iframeSel); } catch(e) { fr = null; }
      if (fr) {
        configuredFrame = true;
        var cross = false;
        try { d = fr.contentDocument; if (!d) cross = true; }
        catch(e) { cross = true; }
        if (cross) {
          var cu = frameUrl(fr);
          if (cu && cu !== 'about:blank') return JSON.stringify({error:'CROSS_ORIGIN', src: cu});
          return JSON.stringify({error:'NO_FORM'});
        }
        if (!docHasForm(d)) {
          var fu = frameUrl(fr);
          var rawSrc = '';
          try { rawSrc = String(fr.getAttribute('src') || ''); } catch(e) {}
          // 懒加载/空白 iframe（src 为空或 about:blank，但 data-src 指向白名单登录页）改为顶层加载。
          if (fu && fu !== 'about:blank' && (!rawSrc || rawSrc === 'about:blank') && hostOk(fu)) {
            return JSON.stringify({error:'CROSS_ORIGIN', src: fu});
          }
        }
      }
    }
    if (!configuredFrame && !docHasForm(d)) {
      // 未配置 iframe_selector：先尝试同源 iframe；跨域时只在主机位于白名单时跳转。
      var frs = [];
      try { frs = document.querySelectorAll('iframe,frame'); } catch(e) {}
      var switched = false;
      for (var fi = 0; fi < frs.length; fi++) {
        var cd = null;
        try { cd = frs[fi].contentDocument; } catch(e) { cd = null; }
        if (cd) {
          if (docHasForm(cd)) { d = cd; switched = true; break; }
          continue;
        }
        var fsrc = frameUrl(frs[fi]);
        if (fsrc && fsrc !== 'about:blank' && hostOk(fsrc)) return JSON.stringify({error:'CROSS_ORIGIN', src:fsrc});
      }
      if (!switched && !docHasForm(d)) return JSON.stringify({error:'NO_FORM'});
    }
    function setVal(el, val){
      try { el.focus(); } catch(e) {}
      try {
        var tag = String(el.tagName || '').toLowerCase();
        var proto = tag === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
        var desc = Object.getOwnPropertyDescriptor(proto, 'value');
        if (desc && desc.set) desc.set.call(el, val); else el.value = val;
      } catch(e) { try { el.value = val; } catch(_) {} }
      try { el.dispatchEvent(new Event('input', {bubbles:true})); } catch(e) {}
      try { el.dispatchEvent(new Event('change', {bubbles:true})); } catch(e) {}
    }
    var p = pick(d, passSel, false, true);
    var u = null;
    if (p && p.form) u = pick(p.form, userSel, true, true);
    if (!u && p) {
      // React/Vue 表单常不使用 <form>：从密码框向上找最近同时包含账号框的容器。
      var box = p.parentElement;
      for (var depth = 0; depth < 4 && box && !u; depth++, box = box.parentElement) {
        u = pick(box, userSel, true, true);
      }
    }
    if (!u) u = pick(d, userSel, true, true);
    if (!p) p = pick(d, passSel, false, true);
    if (!u || !p) return JSON.stringify({error:'NO_FORM'});
    setVal(u, loginUser);
    setVal(p, loginPass);
    var selectorHit = true;
    for (var i = 0; i < extra.length; i++) {
      var ef = extra[i];
      var el = pick(d, ef.selector, false, false);
      if (!el) continue;
      var val = expand(ef.value);
      var tag = String(el.tagName || '').toLowerCase();
      var type = String(el.type || '').toLowerCase();
      var evName = ef.event || 'change';
      try {
        if (tag === 'select') {
          el.value = val;
          if (el.value !== val) {
            for (var k = 0; k < el.options.length; k++) {
              if (el.options[k].value === val || el.options[k].text === val) { el.selectedIndex = k; break; }
            }
          }
          el.dispatchEvent(new Event('input', {bubbles:true}));
          el.dispatchEvent(new Event(evName, {bubbles:true}));
          if (evName === 'click') el.click();
        } else if (type === 'radio') {
          if (!val || val === 'true' || el.value === val) {
            el.checked = true;
            el.dispatchEvent(new Event('change', {bubbles:true}));
            if (evName === 'click') { try { el.click(); } catch(e) {} }
          }
        } else if (type === 'checkbox') {
          var on = (val === '' || val === 'true' || val === '1' || val === el.value);
          if (on !== !!el.checked) {
            if (evName === 'click') { try { el.click(); } catch(e) { el.checked = on; el.dispatchEvent(new Event('change', {bubbles:true})); } }
            else { el.checked = on; el.dispatchEvent(new Event('change', {bubbles:true})); }
          }
        } else {
          setVal(el, val);
          if (evName === 'click') { try { el.click(); } catch(e) {} }
        }
      } catch(e) {}
    }
    var form = (p && p.form) || (u && u.form) || null;
    if (!form && p && p.closest) { try { form = p.closest('form'); } catch(e) {} }
    if (manualMode) {
      // 手动验证模式：只预填账号密码/额外字段，不自动提交，把页面交给用户完成验证码后手动登录。
      return JSON.stringify({ok:true, selectorHit:selectorHit, submitHit:false, manual:true});
    }
    function clickable(el){
      if(!el || el.disabled) return false;
      try {
        var w = (el.ownerDocument && el.ownerDocument.defaultView) || window;
        var cs = w.getComputedStyle ? w.getComputedStyle(el) : null;
        if(cs && (cs.display === 'none' || cs.visibility === 'hidden')) return false;
      } catch(e) {}
      if(el.getAttribute && el.getAttribute('aria-disabled') === 'true') return false;
      return true;
    }
    function submitText(el){
      return String((el.innerText || el.value || (el.getAttribute && (el.getAttribute('aria-label') || el.getAttribute('title'))) || '')).replace(/\s+/g, ' ').trim();
    }
    function submitScore(el){
      if(!clickable(el)) return -999;
      var tag = String(el.tagName || '').toLowerCase();
      var type = String(el.type || '').toLowerCase();
      var txt = submitText(el);
      var cls = String(el.className || '') + ' ' + String(el.id || '');
      var sc = 0;
      try { if (form && (el.form === form || (form.contains && form.contains(el)))) sc += 12; } catch(e) {}
      if (tag === 'button' || tag === 'input') sc += 4;
      if (type === 'submit' || type === 'image' || (tag === 'button' && !type)) sc += 4;
      if (txt.length > 0 && txt.length <= 24 && /(登\s*录|登\s*陆|认证|提交|确定|进入|继续|next|login|sign\s*in|sign-in|submit|continue)/i.test(txt)) sc += 8;
      if (txt.length > 32) sc -= 6;
      if (/(注册|找回|忘记|取消|返回|重置|register|forgot|reset|cancel|back|close|关闭)/i.test(txt)) sc -= 12;
      if (/(captcha|verify|send|获取|发送|验证码)/i.test(txt)) sc -= 10;
      if (/(btn|button|submit|login)/i.test(cls)) sc += 3;
      try { if (el.closest && el.closest('nav,header,footer')) sc -= 4; } catch(e) {}
      return sc;
    }
    var submitHit = false;
    var sub = null;
    var bestScore = -9999;
    var seenSubmit = [];
    function considerSubmit(el, minScore, preferTie){
      if (!el || seenSubmit.indexOf(el) >= 0) return;
      seenSubmit.push(el);
      var sc = submitScore(el);
      if (sc < minScore || sc <= -900) return;
      if (sc > bestScore || (preferTie && sc === bestScore)) { bestScore = sc; sub = el; }
    }
    if (submitSel) {
      var fixed = [];
      try { fixed = d.querySelectorAll(submitSel); } catch(e) {}
      for (var si = 0; si < fixed.length && si < 80; si++) considerSubmit(fixed[si], -899, false);
    }
    function addHeuristicSubmit(root){
      if (!root) return;
      var sel = "button, input[type='submit'], input[type='image'], input[type='button'], [role='button'], a[role='button'], a[class*='btn'], a[class*='login'], a[class*='submit'], div[class*='login-btn'], span[class*='login-btn'], div[class*='submit-btn'], span[class*='submit-btn'], [class*='btn-login'], [class*='signin-btn'], [class*='login-button']";
      try {
        var list = root.querySelectorAll(sel);
        for (var i = 0; i < list.length && i < 120; i++) {
          // 启发式候选至少要有登录按钮特征分（>=8），避免标题栏/搜索等无关按钮压过登录按钮。
          considerSubmit(list[i], 8, true);
        }
      } catch(e) {}
    }
    if (form) addHeuristicSubmit(form);
    addHeuristicSubmit(d);
    if (sub) {
      submitHit = true;
      try { sub.click(); } catch(e) { try { sub.dispatchEvent(new MouseEvent('click', {bubbles:true, cancelable:true})); } catch(_) {} }
    } else if (form) {
      try { if (form.requestSubmit) form.requestSubmit(); else HTMLFormElement.prototype.submit.call(form); } catch(e) { return JSON.stringify({error:'INJECT_FAILED'}); }
    } else {
      return JSON.stringify({error:'NO_FORM'});
    }
    return JSON.stringify({ok:true, selectorHit:selectorHit, submitHit:submitHit});
  } catch(e) {
    return JSON.stringify({error:'INJECT_FAILED'});
  }
})()""".trim()
    }

    private fun buildVerifyJs(): String {
        val capSel = JSONObject.quote(capSelector())
        return """(function(){
  try {
    function shown(el){
      if(!el) return false;
      try {
        var w = (el.ownerDocument && el.ownerDocument.defaultView) || window;
        var p = el;
        while(p && p.nodeType === 1){
          var cs = w.getComputedStyle ? w.getComputedStyle(p) : null;
          if(cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse' || parseFloat(cs.opacity) === 0)) return false;
          p = p.parentElement;
        }
      } catch(e) {}
      try {
        if (el.getClientRects && el.getClientRects().length === 0 && el.offsetWidth === 0 && el.offsetHeight === 0) return false;
      } catch(e) {}
      return true;
    }
    var docs = [document];
    try {
      var frs = document.querySelectorAll('iframe,frame');
      for (var fi = 0; fi < frs.length && fi < 6; fi++) {
        try {
          var cd = frs[fi].contentDocument;
          if (cd && cd.body) docs.push(cd);
        } catch(e) {}
      }
    } catch(e) {}
    var hrefs = [];
    var texts = [];
    var cap = false;
    var sel = $capSel;
    for (var di = 0; di < docs.length; di++) {
      var doc = docs[di];
      try { hrefs.push(String(doc.location ? doc.location.href : '')); } catch(e) {}
      try {
        var t = String(doc.body ? doc.body.innerText : '');
        if (t) texts.push(t.slice(0, 4000));
      } catch(e) {}
      if (!cap && sel) {
        try {
          var nodes = doc.querySelectorAll(sel);
          for (var i = 0; i < nodes.length; i++) { if (shown(nodes[i])) { cap = true; break; } }
        } catch(e) {}
      }
    }
    return JSON.stringify({
      href: hrefs.filter(function(h){ return !!h; }).join('\n'),
      text: texts.join('\n').slice(0, 8000),
      cap: cap
    });
  } catch(e) {
    return JSON.stringify({href: '', text: '', cap: false});
  }
})()""".trim()
    }

    companion object {
        private const val UA_SUFFIX = "LuminaAuthFallback/1.0"
        private const val POLL_MS = 300L
        private const val DEFAULT_CAPTCHA_SELECTOR =
            ".captcha, .slider-verify, .geetest_panel, .geetest_holder, .nc_wrapper, .nc-container, #nc_1_wrapper, [class*='captcha']"

        fun timeoutsFor(request: FallbackRequest, headless: Boolean): RunnerTimeouts {
            val cfg = request.config
            val total = if (headless) {
                request.headlessTotalMs.coerceIn(3000, 60000).toLong()
            } else if (request.manualRequired) {
                // 手动验证模式按协调器给足的操作时长计时，不再被 fallback.timeout_ms(默认30s) 压短。
                request.activityTotalMs.coerceIn(10000, 180000).toLong()
            } else {
                val a = request.activityTotalMs.coerceIn(5000, 120000).toLong()
                val b = if (cfg.timeoutMs > 0) cfg.timeoutMs else a
                minOf(a, b).coerceIn(5000, 120000)
            }
            val load = minOf(if (headless) 8000L else 15000L, total)
            val dom = minOf(if (headless) 4000L else 8000L, total)
            val verify = minOf(if (headless) 8000L else 15000L, total)
            return RunnerTimeouts(total, load, dom, verify)
        }
    }
}
