package com.luminaauth.fallback

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView

/** WebView 创建前检查与销毁清理（stopLoading → about:blank → removeAllViews → destroy）。 */
object FallbackWebViewOps {
    /** WebView.getCurrentWebViewPackage()==null 表示系统没有可用的 WebView 实现 → NO_WEBVIEW。 */
    fun hasWebView(): Boolean = runCatching { WebView.getCurrentWebViewPackage() != null }.getOrDefault(false)

    fun create(context: Context, useActivityContext: Boolean): WebView? {
        if (!hasWebView()) return null
        return runCatching {
            if (useActivityContext) WebView(context) else WebView(context.applicationContext)
        }.getOrNull()
    }

    fun destroy(view: WebView?) {
        if (view == null) return
        try { view.stopLoading() } catch (_: Throwable) {}
        try { view.loadUrl("about:blank") } catch (_: Throwable) {}
        try { (view.parent as? ViewGroup)?.removeView(view) } catch (_: Throwable) {}
        try { view.removeAllViews() } catch (_: Throwable) {}
        try { view.destroy() } catch (_: Throwable) {}
    }
}
