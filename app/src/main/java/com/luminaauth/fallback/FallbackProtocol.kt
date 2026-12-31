package com.luminaauth.fallback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.luminaauth.plugin.AuthMethod
import com.luminaauth.plugin.ExtraFieldDef
import com.luminaauth.plugin.WebviewFallbackConfig
import com.luminaauth.plugin.WebviewFailRule
import com.luminaauth.plugin.WebviewSuccessRule
import org.json.JSONArray
import org.json.JSONObject

/** A+C WebView 兜底共享协议：状态、统一结果码、请求 JSON 与跨进程调用封装。 */
object FallbackProtocol {
    const val AUTHORITY_SUFFIX = ".fallback"
    const val EXTRA_REQUEST_ID = "request_id"
    const val ACTION_DISMISS = "com.luminaauth.action.FALLBACK_DISMISS"

    // 状态机
    const val STATE_CREATED = "CREATED"
    const val STATE_TRYING_HEADLESS = "TRYING_HEADLESS"
    const val STATE_WAITING_USER = "WAITING_USER"
    const val STATE_RUNNING_ACTIVITY = "RUNNING_ACTIVITY"
    const val STATE_DONE = "DONE"
    const val STATE_FAILED = "FAILED"
    const val STATE_CANCELLED = "CANCELLED"

    // Provider 方法名
    const val METHOD_GET_REQUEST = "getRequest"
    const val METHOD_GET_STATE = "getState"
    const val METHOD_REPORT_RESULT = "reportResult"
    const val METHOD_APPEND_LOG = "appendLog"
    const val METHOD_IS_CANCELLED = "isCancelled"
    const val METHOD_MARK_RUNNING = "markRunning"
    const val METHOD_CANCEL = "cancel"

    /** 统一结果码（page_runner 返回，:autologin 侧据此决定继续/终止）。 */
    object Code {
        const val PAGE_SUCCESS = "PAGE_SUCCESS"
        const val SUCCESS = "SUCCESS"
        const val VERIFY_FAILED = "VERIFY_FAILED"

        // FAIL_SOFT：继续 order 里的下一方法
        const val TIMEOUT_LOAD = "TIMEOUT_LOAD"
        const val TIMEOUT_DOM = "TIMEOUT_DOM"
        const val TIMEOUT_TOTAL = "TIMEOUT_TOTAL"
        const val JS_BLOCKED = "JS_BLOCKED"
        const val PAGE_ERROR = "PAGE_ERROR"
        const val RENDER_GONE = "RENDER_GONE"
        const val NO_FORM = "NO_FORM"
        const val INJECT_FAILED = "INJECT_FAILED"
        const val TIMEOUT_VERIFY = "TIMEOUT_VERIFY"
        const val HTTP_TIMEOUT = "HTTP_TIMEOUT"
        const val HTTP_NETWORK_ERROR = "HTTP_NETWORK_ERROR"
        const val HTTP_UNEXPECTED_STATUS = "HTTP_UNEXPECTED_STATUS"

        // FAIL_HARD：直接终止
        const val PASSWORD_WRONG = "PASSWORD_WRONG"
        const val CAPTCHA = "CAPTCHA"
        const val HOST_NOT_ALLOWED = "HOST_NOT_ALLOWED"
        const val NO_WEBVIEW = "NO_WEBVIEW"
        const val SSL_ERROR = "SSL_ERROR"
        const val ACCOUNT_LOCKED = "ACCOUNT_LOCKED"
        const val USER_CANCEL = "USER_CANCEL"

        val SOFT = setOf(
            TIMEOUT_LOAD, TIMEOUT_DOM, TIMEOUT_TOTAL, JS_BLOCKED, PAGE_ERROR, RENDER_GONE,
            NO_FORM, INJECT_FAILED, TIMEOUT_VERIFY,
            HTTP_TIMEOUT, HTTP_NETWORK_ERROR, HTTP_UNEXPECTED_STATUS,
        )
        val HARD = setOf(
            PASSWORD_WRONG, CAPTCHA, HOST_NOT_ALLOWED, NO_WEBVIEW, SSL_ERROR,
            ACCOUNT_LOCKED, USER_CANCEL,
        )
        fun isSoft(code: String): Boolean = code in SOFT
        fun isHard(code: String): Boolean = code in HARD
    }
}

/** 传给 :webview 进程的请求参数；密码只在 :autologin 内存，通过 Provider 按请求 ID 取。 */
data class FallbackRequest(
    val requestId: String,
    val pluginId: String,
    val loginUrl: String,
    val username: String,
    val password: String,
    val isp: String,
    val config: WebviewFallbackConfig,
    val headlessTotalMs: Int = 15000,
    val activityTotalMs: Int = 30000,
    val stage: String = AuthMethod.WEBVIEW_HEADLESS,
    val allowedHosts: List<String> = emptyList(),
    /** 需要用户手动完成（验证码/滑块）时为 true：前台 Activity 显示完整页面并等待用户确认。 */
    val manualRequired: Boolean = false,
) {
    fun toJson(): String = JSONObject().apply {
        put("requestId", requestId)
        put("pluginId", pluginId)
        put("loginUrl", loginUrl)
        put("username", username)
        put("password", password)
        put("isp", isp)
        put("headlessTotalMs", headlessTotalMs)
        put("activityTotalMs", activityTotalMs)
        put("stage", stage)
        put("allowedHosts", JSONArray(allowedHosts))
        put("manualRequired", manualRequired)
        put("config", configToJson(config))
    }.toString()

    companion object {
        fun fromJson(o: JSONObject): FallbackRequest = FallbackRequest(
            requestId = o.optString("requestId"),
            pluginId = o.optString("pluginId"),
            loginUrl = o.optString("loginUrl"),
            username = o.optString("username"),
            password = o.optString("password"),
            isp = o.optString("isp"),
            config = configFromJson(o.optJSONObject("config") ?: JSONObject()),
            headlessTotalMs = o.optInt("headlessTotalMs", 15000),
            activityTotalMs = o.optInt("activityTotalMs", 30000),
            stage = o.optString("stage", AuthMethod.WEBVIEW_HEADLESS),
            allowedHosts = strings(o.optJSONArray("allowedHosts")),
            manualRequired = o.optBoolean("manualRequired", false),
        )

        fun configToJson(c: WebviewFallbackConfig): JSONObject = JSONObject().apply {
            put("enabled", c.enabled)
            put("login_page_url", c.loginPageUrl)
            put("allowed_hosts", JSONArray(c.allowedHosts))
            put("username_selector", c.usernameSelector)
            put("password_selector", c.passwordSelector)
            put("submit_selector", c.submitSelector)
            put("wait_for_selector", c.waitForSelector)
            put("iframe_selector", c.iframeSelector)
            put("extra_fields", JSONArray().apply {
                c.extraFields.forEach { f ->
                    put(JSONObject().apply {
                        put("selector", f.selector)
                        put("value", f.value)
                        put("event", f.event)
                    })
                }
            })
            put("success", JSONObject().apply {
                put("present", c.success.present)
                put("url_contains", JSONArray(c.success.urlContains))
                put("text_contains", JSONArray(c.success.textContains))
            })
            put("fail", JSONObject().apply {
                put("present", c.fail.present)
                put("text_contains", JSONArray(c.fail.textContains))
                put("selector_exists", c.fail.selectorExists)
            })
            put("timeout_ms", c.timeoutMs)
            put("retry", c.retry)
        }

        fun configFromJson(o: JSONObject): WebviewFallbackConfig = WebviewFallbackConfig(
            enabled = o.optBoolean("enabled", false),
            loginPageUrl = o.optString("login_page_url"),
            allowedHosts = strings(o.optJSONArray("allowed_hosts")),
            usernameSelector = o.optString("username_selector"),
            passwordSelector = o.optString("password_selector"),
            submitSelector = o.optString("submit_selector"),
            waitForSelector = o.optString("wait_for_selector"),
            iframeSelector = o.optString("iframe_selector"),
            extraFields = objects(o.optJSONArray("extra_fields")).map {
                ExtraFieldDef(
                    selector = it.optString("selector"),
                    value = it.optString("value"),
                    event = it.optString("event", "change").ifBlank { "change" },
                )
            },
            success = o.optJSONObject("success")?.let { s ->
                WebviewSuccessRule(
                    present = s.optBoolean("present", false),
                    urlContains = strings(s.optJSONArray("url_contains")),
                    textContains = strings(s.optJSONArray("text_contains")),
                )
            } ?: WebviewSuccessRule(),
            fail = o.optJSONObject("fail")?.let { f ->
                WebviewFailRule(
                    present = f.optBoolean("present", false),
                    textContains = strings(f.optJSONArray("text_contains")),
                    selectorExists = f.optString("selector_exists"),
                )
            } ?: WebviewFailRule(),
            timeoutMs = o.optLong("timeout_ms", 30000L),
            retry = o.optInt("retry", 1),
        )

        private fun strings(a: JSONArray?): List<String> {
            if (a == null) return emptyList()
            return (0 until a.length()).map { a.optString(it) }
        }

        private fun objects(a: JSONArray?): List<JSONObject> {
            if (a == null) return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        }
    }
}

/** :webview 进程通过 Provider 取请求/报结果/写日志；不直接引用 :autologin 的静态对象。 */
object FallbackClient {
    private fun uri(context: Context): Uri =
        Uri.parse("content://${context.packageName}${FallbackProtocol.AUTHORITY_SUFFIX}")

    private fun call(context: Context, method: String, extras: Bundle? = null): Bundle? =
        runCatching { context.contentResolver.call(uri(context), method, null, extras) }.getOrNull()

    fun getRequest(context: Context, requestId: String): FallbackRequest? {
        val b = call(context, FallbackProtocol.METHOD_GET_REQUEST, Bundle().apply {
            putString("requestId", requestId)
        }) ?: return null
        val json = b.getString("json") ?: return null
        return runCatching { FallbackRequest.fromJson(JSONObject(json)) }.getOrNull()
    }

    fun getState(context: Context, requestId: String): String? {
        val b = call(context, FallbackProtocol.METHOD_GET_STATE, Bundle().apply {
            putString("requestId", requestId)
        }) ?: return null
        return b.getString("state")
    }

    fun isCancelled(context: Context, requestId: String): Boolean {
        val b = call(context, FallbackProtocol.METHOD_IS_CANCELLED, Bundle().apply {
            putString("requestId", requestId)
        }) ?: return true
        return b.getBoolean("cancelled", true)
    }

    fun markRunning(context: Context, requestId: String): Boolean {
        val b = call(context, FallbackProtocol.METHOD_MARK_RUNNING, Bundle().apply {
            putString("requestId", requestId)
        }) ?: return false
        return b.getBoolean("ok", false)
    }

    fun reportResult(
        context: Context,
        requestId: String,
        stage: String,
        code: String,
        detail: String = "",
        selectorHit: Boolean = false,
    ) {
        call(context, FallbackProtocol.METHOD_REPORT_RESULT, Bundle().apply {
            putString("requestId", requestId)
            putString("stage", stage)
            putString("code", code)
            putString("detail", detail.take(200))
            putBoolean("selectorHit", selectorHit)
        })
    }

    fun appendLog(context: Context, message: String) {
        call(context, FallbackProtocol.METHOD_APPEND_LOG, Bundle().apply {
            putString("msg", message.take(480))
        })
    }
}
