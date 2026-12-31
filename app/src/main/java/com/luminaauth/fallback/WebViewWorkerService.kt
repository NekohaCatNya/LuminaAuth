package com.luminaauth.fallback

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.webkit.WebView

/**
 * WebView 兜底 A（无窗口）：运行在 :webview 进程。
 * :autologin 通过 bindService(BIND_AUTO_CREATE) + Intent 里的 requestId 启动本服务；
 * 密码等参数不放进 Intent，服务通过 FallbackProvider.getRequest(requestId) 取。
 * 无窗口 WebView(applicationContext)：不 attach、不 setContentView、不加 WindowManager；
 * 调用 onResume()/resumeTimers()，让页面 JS 与定时器在无窗口状态下运行。
 */
class WebViewWorkerService : Service() {
    private val binder = LocalBinder()
    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var reported = false
    private var requestId = ""
    private var webView: WebView? = null
    private var runner: WebViewRunner? = null

    inner class LocalBinder : Binder()

    override fun onBind(intent: Intent?): IBinder {
        val id = intent?.getStringExtra(FallbackProtocol.EXTRA_REQUEST_ID).orEmpty()
        if (id.isNotEmpty() && id != requestId) {
            // 同一时间只允许一个 active request：新请求到来时先停掉旧 runner/WebView，再启动新任务。
            val previousId = requestId
            requestId = id
            started = true
            reported = false
            main.post {
                if (requestId != id) return@post
                if (previousId.isNotEmpty()) {
                    runCatching { runner?.stop() }
                    runner = null
                    val oldWv = webView
                    webView = null
                    FallbackWebViewOps.destroy(oldWv)
                }
                startHeadless(id)
            }
        } else if (!started && id.isNotEmpty()) {
            started = true
            requestId = id
            main.post { if (requestId == id) startHeadless(id) }
        }
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private fun startHeadless(rid: String) {
        if (rid != requestId || reported) return
        if (!FallbackWebViewOps.hasWebView()) {
            reportAndStop(rid, FallbackProtocol.Code.NO_WEBVIEW, "no_webview", false)
            return
        }
        val req = FallbackClient.getRequest(applicationContext, rid)
        if (req == null) {
            reportAndStop(rid, FallbackProtocol.Code.PAGE_ERROR, "request_missing", false)
            return
        }
        val wv = FallbackWebViewOps.create(this, useActivityContext = false)
        if (wv == null) {
            reportAndStop(rid, FallbackProtocol.Code.NO_WEBVIEW, "webview_create_failed", false)
            return
        }
        webView = wv
        // 无窗口页面也要 resume，否则页面里的定时器/JS 会被暂停
        runCatching { wv.onResume() }
        runCatching { wv.resumeTimers() }
        FallbackClient.appendLog(
            applicationContext,
            "rid=$rid stage=headless event=start timeout_ms=${WebViewRunner.timeoutsFor(req, true).totalMs}"
        )
        val r = WebViewRunner(
            webView = wv,
            request = req,
            cfg = req.config,
            timeouts = WebViewRunner.timeoutsFor(req, true),
            isCancelled = { FallbackClient.isCancelled(applicationContext, rid) },
            onResult = { code, detail, hit ->
                // 已被新请求抢占的旧 runner 回调直接丢弃，不能改写新请求的 reported 状态。
                if (rid == requestId) {
                    if (!reported) {
                        reported = true
                        FallbackClient.reportResult(applicationContext, rid, "headless", code, detail, hit)
                    }
                    cleanupAndStop()
                }
            },
        )
        runner = r
        r.start()
    }

    private fun reportAndStop(rid: String, code: String, detail: String, hit: Boolean) {
        if (rid != requestId) return
        if (!reported) {
            reported = true
            FallbackClient.reportResult(applicationContext, rid, "headless", code, detail, hit)
        }
        cleanupAndStop()
    }

    private fun cleanupAndStop() {
        val r = runner
        runner = null
        runCatching { r?.stop() }
        val wv = webView
        webView = null
        FallbackWebViewOps.destroy(wv)
        runCatching { stopSelf() }
    }

    override fun onDestroy() {
        val r = runner
        runner = null
        runCatching { r?.stop() }
        val wv = webView
        webView = null
        FallbackWebViewOps.destroy(wv)
        super.onDestroy()
    }
}
