package com.luminaauth.fallback

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.webkit.WebView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * WebView 兜底 C：运行在 :webview 进程。
 * 由通知点开，Intent 只带 requestId；启动先用 Provider 校验状态必须是 WAITING_USER。
 * 普通兜底用 1dp×1dp 容器 attach 在屏幕外自动提交；manual_required（验证码/滑块）时
 * 显示完整可见页面与底部「已完成验证，点击继续」按钮，由用户手动完成验证。
 */
class WebViewFallbackActivity : Activity() {
    private var requestId = ""
    private var request: FallbackRequest? = null
    private var root: ViewGroup? = null
    private var webView: WebView? = null
    private var runner: WebViewRunner? = null
    private var started = false
    private var reported = false
    private var ownsRequest = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)) }
        requestId = intent?.getStringExtra(FallbackProtocol.EXTRA_REQUEST_ID).orEmpty()
        if (requestId.isBlank()) { finish(); return }
        // 启动先 getState 校验必须 WAITING_USER，否则 finish
        val state = FallbackClient.getState(applicationContext, requestId)
        if (state != FallbackProtocol.STATE_WAITING_USER) {
            finish()
            return
        }
        if (!FallbackClient.markRunning(applicationContext, requestId)) {
            finish()
            return
        }
        ownsRequest = true
        FallbackNotifications.cancel(applicationContext)
        val req = FallbackClient.getRequest(applicationContext, requestId)
        request = req
        if (req == null) {
            reportAndFinish(FallbackProtocol.Code.PAGE_ERROR, "request_missing", false)
            return
        }
        if (!FallbackWebViewOps.hasWebView()) {
            reportAndFinish(FallbackProtocol.Code.NO_WEBVIEW, "no_webview", false)
            return
        }
        val wv = FallbackWebViewOps.create(this, useActivityContext = true)
        if (wv == null) {
            reportAndFinish(FallbackProtocol.Code.NO_WEBVIEW, "webview_create_failed", false)
            return
        }
        webView = wv
        if (req.manualRequired) {
            // 需要用户手动完成验证码/滑块：显示完整可见页面，底部提供「已完成验证」继续按钮。
            runCatching { window.setBackgroundDrawable(ColorDrawable(Color.WHITE)) }
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.WHITE)
            }
            layout.addView(
                wv,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                ),
            )
            val confirm = Button(this).apply {
                text = "已完成验证，点击继续"
                isAllCaps = false
                setOnClickListener { runner?.manualConfirm() }
            }
            layout.addView(
                confirm,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            // Android 15 强制 edge-to-edge：给底部按钮和顶部页面让出状态栏/导航栏区域。
            ViewCompat.setOnApplyWindowInsetsListener(layout) { v, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                v.setPadding(0, bars.top, 0, bars.bottom)
                insets
            }
            root = layout
            setContentView(
                layout,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            ViewCompat.requestApplyInsets(layout)
        } else {
            val density = resources.displayMetrics.density
            val px = (1f * density).toInt().coerceAtLeast(1)
            val container = FrameLayout(this)
            container.setBackgroundColor(Color.TRANSPARENT)
            val lp = FrameLayout.LayoutParams(px, px)
            lp.gravity = Gravity.TOP or Gravity.START
            wv.layoutParams = lp
            // 屏幕外 attach：1dp×1dp，避免 0×0 被某些 ROM 判定不可见而暂停计时器
            wv.translationX = -10f * density
            wv.translationY = -10f * density
            container.addView(wv)
            root = container
            setContentView(
                container,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
        runner = WebViewRunner(
            webView = wv,
            request = req,
            cfg = req.config,
            timeouts = WebViewRunner.timeoutsFor(req, false),
            isCancelled = { FallbackClient.isCancelled(applicationContext, requestId) },
            onResult = { code, detail, hit ->
                reportAndFinish(code, detail, hit)
            },
        )
    }

    override fun onResume() {
        super.onResume()
        webView?.let {
            runCatching { it.onResume() }
            runCatching { it.resumeTimers() }
        }
        if (!started && runner != null) {
            started = true
            val rq = request
            if (rq != null) {
                FallbackClient.appendLog(
                    applicationContext,
                    "rid=$requestId stage=activity event=start timeout_ms=${WebViewRunner.timeoutsFor(rq, false).totalMs}"
                )
            }
            runner?.start()
        }
    }

    override fun onPause() {
        webView?.let {
            runCatching { it.pauseTimers() }
            runCatching { it.onPause() }
        }
        super.onPause()
    }

    private fun reportAndFinish(code: String, detail: String, hit: Boolean) {
        if (!reported) {
            reported = true
            FallbackClient.reportResult(applicationContext, requestId, "activity", code, detail, hit)
        }
        FallbackNotifications.cancel(applicationContext)
        cleanup()
        finishAndRemoveTask()
    }

    private fun cleanup() {
        val r = runner
        runner = null
        runCatching { r?.stop() }
        val wv = webView
        webView = null
        root?.removeAllViews()
        FallbackWebViewOps.destroy(wv)
    }

    override fun onDestroy() {
        // 用户按返回/任务被清理：若还没结果，按 USER_CANCEL 上报
        if (ownsRequest && !reported && requestId.isNotBlank()) {
            reported = true
            FallbackClient.reportResult(
                applicationContext, requestId, "activity",
                FallbackProtocol.Code.USER_CANCEL, "activity_destroy", false
            )
        }
        cleanup()
        super.onDestroy()
    }
}
