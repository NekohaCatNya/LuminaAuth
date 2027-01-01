package com.luminaauth.fallback

import android.app.Activity
import android.content.Intent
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
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)) }
        val id = intent?.getStringExtra(FallbackProtocol.EXTRA_REQUEST_ID).orEmpty()
        if (id.isBlank()) { finish(); return }
        loadRequest(id)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newId = intent.getStringExtra(FallbackProtocol.EXTRA_REQUEST_ID).orEmpty()
        if (newId.isBlank() || newId == requestId) return
        // singleTask 复用旧实例时，如果旧请求还没上报结果，先按取消结束旧请求，
        // 再装载新 requestId，避免旧请求一直悬空等待。
        if (ownsRequest && !reported && requestId.isNotBlank()) {
            reported = true
            FallbackClient.reportResult(
                applicationContext, requestId, "activity",
                FallbackProtocol.Code.USER_CANCEL, "activity_replaced", false
            )
        }
        cleanup()
        resetForNewRequest(newId)
        loadRequest(newId)
    }

    private fun resetForNewRequest(id: String) {
        requestId = id
        request = null
        root = null
        webView = null
        runner = null
        started = false
        reported = false
        ownsRequest = false
        runCatching { window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)) }
    }

    private fun loadRequest(id: String) {
        requestId = id
        // 启动先 getState 校验必须 WAITING_USER，否则 finish
        val state = FallbackClient.getState(applicationContext, id)
        if (state != FallbackProtocol.STATE_WAITING_USER) {
            finish()
            return
        }
        if (!FallbackClient.markRunning(applicationContext, id)) {
            finish()
            return
        }
        ownsRequest = true
        FallbackNotifications.cancel(applicationContext)
        val req = FallbackClient.getRequest(applicationContext, id)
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
        val rid = id
        runner = WebViewRunner(
            webView = wv,
            request = req,
            cfg = req.config,
            timeouts = WebViewRunner.timeoutsFor(req, false),
            isCancelled = { FallbackClient.isCancelled(applicationContext, rid) },
            onResult = { code, detail, hit ->
                if (requestId == rid) reportAndFinish(code, detail, hit)
            },
        )
        maybeStartRunner()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        webView?.let {
            runCatching { it.onResume() }
            runCatching { it.resumeTimers() }
        }
        maybeStartRunner()
    }

    override fun onPause() {
        resumed = false
        webView?.let {
            runCatching { it.pauseTimers() }
            runCatching { it.onPause() }
        }
        super.onPause()
    }

    private fun maybeStartRunner() {
        if (!resumed || started || runner == null) return
        started = true
        // onNewIntent 复用已 resumed 的 Activity 时不会再次走 onResume，
        // 这里补一次新 WebView 的恢复调用。
        webView?.let {
            runCatching { it.onResume() }
            runCatching { it.resumeTimers() }
        }
        val rq = request
        if (rq != null) {
            FallbackClient.appendLog(
                applicationContext,
                "rid=$requestId stage=activity event=start timeout_ms=${WebViewRunner.timeoutsFor(rq, false).totalMs}"
            )
        }
        runner?.start()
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
        root = null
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
