package com.luminaauth.ui

import com.luminaauth.NativeBridge
import com.luminaauth.plugin.CheckDef
import com.luminaauth.plugin.IspDef
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.Locale

/**
 * HAR / 小黄鸟原始会话 → 校园网插件生成器。
 *
 * 解析、静态资源判定、登录/检测打分、账号密码识别、模板替换和 YAML 拼装
 * 全部在 C++（app/src/main/cpp/har_generator.cpp）完成；本文件只做 JNI 结果映射
 * 和 UI 需要的数据模型，不再保留生成逻辑。
 */
internal object HarPluginGenerator {

    /** HAR 文件上限：再大基本是带图片的整站导出，手机解析会卡死。 */
    const val MAX_HAR_BYTES = 24 * 1024 * 1024

    // ---------------- 数据模型 ----------------

    /** 原始 key=value 文本对；raw 原样保留编码，value 用于展示和匹配。 */
    data class RawPair(
        val keyRaw: String,
        val valueRaw: String,
        val usernameScore: Int = -1,
        val passwordScore: Int = -1,
    ) {
        val key: String get() = decode(keyRaw)
        val value: String get() = decode(valueRaw)
    }

    enum class BodyKind { NONE, FORM, JSON, RAW }

    data class HarRequest(
        val index: Int,
        val method: String,
        val url: String,
        val scheme: String,
        val host: String,
        val port: Int,
        val authority: String,
        val path: String,
        val query: List<RawPair>,
        val headers: List<Pair<String, String>>,
        val bodyKind: BodyKind,
        val formBody: List<RawPair>,
        val jsonBody: JSONObject?,
        val rawBody: String?,
        val status: Int,
        val responseMime: String,
        val responseText: String?,
        val fields: List<RawPair> = emptyList(),
        val bestUsernameKey: String = "",
        val bestPasswordKey: String = "",
        val loginScore: Int = 0,
        val checkScore: Int = 0,
        val successKeyword: String = "",
        val onlineKeyword: String = "",
        val offlineKeyword: String = "",
        /** 一键探测生成时用 HTTP 状态码判断在线/离线；HAR 导入插件为空。 */
        val onlineStatus: List<Int> = emptyList(),
        val offlineStatus: List<Int> = emptyList(),
        val captchaValue: String = "",
        val loginConcerns: List<String> = emptyList(),
    ) {
        val hostPort: String get() = if (port == if (scheme == "https") 443 else 80) host else "$host:$port"

        val target: String
            get() = buildString {
                append(path)
                if (query.isNotEmpty()) {
                    append('?')
                    append(query.joinToString("&") { "${it.keyRaw}=${it.valueRaw}" })
                }
            }

        /** 供 UI 展示与字段映射使用的参数键（query + body，去重）。 */
        fun fieldPairs(): List<RawPair> = fields

        fun shortLabel(): String {
            val q = if (query.isEmpty()) "" else "?${query.size} 个参数"
            return "$method $host$path$q"
        }
    }

    data class ScoredRequest(val request: HarRequest, val score: Int, val reasons: List<String>)

    data class Analysis(
        val entries: Int,
        val usable: Int,
        val loginCandidates: List<ScoredRequest>,
        val checkCandidates: List<ScoredRequest>,
        val all: List<HarRequest>,
        /** true = 小黄鸟「原始会话」txt，不是标准 HAR。 */
        val rawSession: Boolean = false,
        /** auto=一键探测，manual=手动地址，har/raw=旧导入。 */
        val origin: String = "har",
    )

    class HarException(message: String) : Exception(message)

    // ---------------- JNI 入口 ----------------

    fun analyze(raw: String): Analysis = analyzeNative(raw, rawOnly = false)

    /** 只接受小黄鸟「原始会话」；用于补检测请求时避免把 HAR 当单条会话。 */
    fun analyzeRawSession(raw: String): Analysis = analyzeNative(raw, rawOnly = true)

    private fun analyzeNative(raw: String, rawOnly: Boolean): Analysis {
        if (!NativeBridge.isNativeAvailable()) {
            throw HarException("C++ 解析器未加载")
        }
        val text = NativeBridge.nativeHarAnalyze(raw, rawOnly)
        val obj = try {
            JSONObject(text)
        } catch (t: Throwable) {
            throw HarException("C++ 解析器返回了无效结果")
        }
        if (obj.has("error")) throw HarException(obj.optString("error"))
        return Analysis(
            entries = obj.optInt("entries"),
            usable = obj.optInt("usable"),
            loginCandidates = parseCandidates(obj.optJSONArray("loginCandidates")),
            checkCandidates = parseCandidates(obj.optJSONArray("checkCandidates")),
            all = parseRequests(obj.optJSONArray("all")),
            rawSession = obj.optBoolean("rawSession"),
            origin = if (obj.optBoolean("rawSession")) "raw" else "har",
        )
    }

    private fun parseCandidates(arr: JSONArray?): List<ScoredRequest> {
        if (arr == null) return emptyList()
        val out = ArrayList<ScoredRequest>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val req = o.optJSONObject("request")?.let(::parseRequest) ?: continue
            val reasons = ArrayList<String>()
            o.optJSONArray("reasons")?.let { r ->
                for (j in 0 until r.length()) reasons.add(r.optString(j))
            }
            out.add(ScoredRequest(req, o.optInt("score"), reasons))
        }
        return out
    }

    private fun parseRequests(arr: JSONArray?): List<HarRequest> {
        if (arr == null) return emptyList()
        val out = ArrayList<HarRequest>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { out.add(parseRequest(it)) }
        }
        return out
    }

    private fun parseRequest(o: JSONObject): HarRequest {
        val headers = ArrayList<Pair<String, String>>()
        o.optJSONArray("headers")?.let { arr ->
            for (i in 0 until arr.length()) {
                val pair = arr.optJSONArray(i) ?: continue
                if (pair.length() >= 2) headers.add(pair.optString(0) to pair.optString(1))
            }
        }
        val bodyKind = runCatching {
            BodyKind.valueOf(o.optString("bodyKind").uppercase(Locale.ROOT))
        }.getOrDefault(BodyKind.NONE)
        return HarRequest(
            index = o.optInt("index"),
            method = o.optString("method"),
            url = o.optString("url"),
            scheme = o.optString("scheme"),
            host = o.optString("host"),
            port = o.optInt("port"),
            authority = o.optString("authority"),
            path = o.optString("path"),
            query = parsePairs(o.optJSONArray("query")),
            headers = headers,
            bodyKind = bodyKind,
            formBody = parsePairs(o.optJSONArray("formBody")),
            jsonBody = o.optJSONObject("jsonBody"),
            rawBody = if (o.isNull("rawBody")) null else o.optString("rawBody"),
            status = o.optInt("status"),
            responseMime = o.optString("responseMime"),
            responseText = if (o.isNull("responseText")) null else o.optString("responseText"),
            fields = parsePairs(o.optJSONArray("fields")),
            bestUsernameKey = o.optString("bestUsernameKey"),
            bestPasswordKey = o.optString("bestPasswordKey"),
            loginScore = o.optInt("loginScore"),
            checkScore = o.optInt("checkScore"),
            successKeyword = o.optString("successKeyword"),
            onlineKeyword = o.optString("onlineKeyword"),
            offlineKeyword = o.optString("offlineKeyword"),
            onlineStatus = parseStatuses(o.optJSONArray("onlineStatus")),
            offlineStatus = parseStatuses(o.optJSONArray("offlineStatus")),
            captchaValue = o.optString("captchaValue"),
            loginConcerns = run {
                val list = ArrayList<String>()
                o.optJSONArray("loginConcerns")?.let { a ->
                    for (i in 0 until a.length()) list.add(a.optString(i))
                }
                list
            },
        )
    }

    private fun parseStatuses(arr: JSONArray?): List<Int> {
        if (arr == null) return emptyList()
        val out = ArrayList<Int>(arr.length())
        for (i in 0 until arr.length()) {
            val code = arr.optInt(i, -1)
            if (code in 100..599) out.add(code)
        }
        return out
    }

    private fun parsePairs(arr: JSONArray?): List<RawPair> {
        if (arr == null) return emptyList()
        val out = ArrayList<RawPair>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                RawPair(
                    keyRaw = o.optString("keyRaw"),
                    valueRaw = o.optString("valueRaw"),
                    usernameScore = o.optInt("usernameScore", -1),
                    passwordScore = o.optInt("passwordScore", -1),
                )
            )
        }
        return out
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (t: Throwable) {
        s
    }

    // ---------------- 供 UI 使用的只读派生值 ----------------

    fun loginScore(req: HarRequest): Int = req.loginScore

    fun checkScore(req: HarRequest): Int = req.checkScore

    fun bestUsernameKey(req: HarRequest): String? = req.bestUsernameKey.ifBlank { null }

    fun bestPasswordKey(req: HarRequest): String? = req.bestPasswordKey.ifBlank { null }

    fun captchaValue(req: HarRequest): String? = req.captchaValue.ifBlank { null }

    fun loginConcerns(req: HarRequest, @Suppress("UNUSED_PARAMETER") passKey: String): List<String> =
        req.loginConcerns

    /** 两个请求是否同 host/port/path；同 path 不代表同一次交换。 */
    fun sameEndpoint(a: HarRequest, b: HarRequest): Boolean {
        fun path(p: String): String {
            val v = p.ifBlank { "/" }
            return if (v.length > 1 && v.endsWith('/')) v.trimEnd('/').ifBlank { "/" } else v
        }
        return a.host.equals(b.host, ignoreCase = true) &&
            a.port == b.port &&
            path(a.path) == path(b.path)
    }

    /** 两个请求是否是同一份交换（忽略 index/headers，比较方法、查询串和请求体）。 */
    fun sameExchange(a: HarRequest, b: HarRequest): Boolean {
        if (!sameEndpoint(a, b)) return false
        if (a.method != b.method || a.target != b.target) return false
        if (a.bodyKind != b.bodyKind) return false
        return when (a.bodyKind) {
            BodyKind.NONE -> true
            BodyKind.FORM -> a.formBody.map { it.keyRaw to it.valueRaw } ==
                b.formBody.map { it.keyRaw to it.valueRaw }
            BodyKind.JSON -> a.jsonBody?.toString() == b.jsonBody?.toString()
            BodyKind.RAW -> a.rawBody.orEmpty() == b.rawBody.orEmpty()
        }
    }

    /**
     * 检测请求是否误用了登录请求：
     * 1) 完整请求（方法/路径/查询/体）与登录包相同；2) 携带登录账号/密码字段或模板占位符。
     * 同 path 但 query/method/body 不同的检测请求是允许的；检测请求永远不应该包含 ${username}/${password}。
     */
    fun looksLikeLogin(
        check: HarRequest,
        login: HarRequest,
        userKey: String = "",
        passKey: String = "",
    ): Boolean {
        // 只有“完整交换”相同才是复制登录包；同 path 但 query/method/body
        // 不同的探测请求是合法用法，不能一律按同接口拒绝。
        if (sameExchange(check, login)) return true
        val keys = buildSet {
            listOf(userKey, passKey, login.bestUsernameKey, login.bestPasswordKey)
                .filter { it.isNotBlank() }
                .forEach { add(it.lowercase(Locale.ROOT)) }
        }
        if (check.bestPasswordKey.isNotBlank()) return true
        if (keys.isNotEmpty() && check.fieldPairs().any {
                it.key.lowercase(Locale.ROOT) in keys
            }) return true
        val raw = check.rawBody.orEmpty()
        return raw.contains("\${username}") || raw.contains("\${password}")
    }

    /**
     * 把补录的检测请求并入当前分析结果。index 由调用方保证唯一；
     * 给 100 分让它稳定排到候选第一位。
     */
    fun attachCheck(analysis: Analysis, request: HarRequest): Analysis {
        val scored = ScoredRequest(request, 100, listOf("手动补录 +100"))
        return analysis.copy(
            entries = analysis.entries + 1,
            usable = analysis.usable + 1,
            all = analysis.all + request,
            checkCandidates = (analysis.checkCandidates + scored)
                .sortedWith(compareByDescending<ScoredRequest> { it.score }.thenBy { it.request.index }),
        )
    }

    /** 从当前启用插件复用检测请求（仅同 host 时调用，实际构造在 C++）。 */
    fun checkFromPlugin(check: CheckDef, globalHeaders: Map<String, String>): HarRequest? {
        if (!NativeBridge.isNativeAvailable()) return null
        val checkJson = JSONObject().apply {
            put("url", check.url)
            put("method", check.method)
            put("body", check.body ?: "")
            put("headers", JSONObject().apply {
                check.headers.forEach { (k, v) -> put(k, v) }
            })
        }.toString()
        val globalJson = JSONObject().apply {
            globalHeaders.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) put(k, v) }
        }.toString()
        val text = NativeBridge.nativeHarCheckFromPlugin(checkJson, globalJson)
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (obj.has("error")) return null
        return runCatching { parseRequest(obj) }.getOrNull()
    }

    // ---------------- YAML 生成 ----------------

    data class BuildSpec(
        val pluginId: String,
        val pluginName: String,
        val description: String,
        val ssid: String,
        val login: HarRequest,
        val check: HarRequest,
        val usernameKey: String,
        val passwordKey: String,
        val successKeyword: String,
        val onlineKeyword: String,
        val offlineKeyword: String,
        /** 一键生成/手动映射得到的运营商列表；为空时保持旧插件行为。 */
        val isps: List<IspDef> = emptyList(),
        /** 认证方式优先级（auth.order）；为空时不写 auth 段（旧插件默认 [http]）。 */
        val authOrder: List<String>? = null,
        /** 启发式判定需手动完成验证（验证码/滑块）时写入 auth.manual_required。 */
        val manualRequired: Boolean = false,
        /** 含 webview_* 方式时必须生成的 fallback.webview 配置。 */
        val webview: WebviewGenSpec? = null,
    )

    /** 生成器写出的 fallback.webview 配置（只含静态启发式能确定的部分）。 */
    data class WebviewGenSpec(
        /** 登录表单所在页面地址（不是提交接口地址）；JS 动态渲染/XHR 登录页必须靠它加载页面。 */
        val loginPageUrl: String = "",
        val allowedHosts: List<String> = emptyList(),
        val usernameSelector: String =
            "input[autocomplete='username'], input[name*='user'], input[name*='account'], input[name*='uname'], " +
                "input[type='email'], input[type='tel'], input[type='text'], input:not([type]), " +
                "input[placeholder*='账号'], input[placeholder*='用户'], input[placeholder*='学号'], input[placeholder*='手机']",
        val passwordSelector: String = "input[type='password'], input[autocomplete='current-password'], input[name*='pass'], input[name*='pwd']",
        val submitSelector: String = "button[type='submit'], input[type='submit']",
        val waitForSelector: String = "",
        val iframeSelector: String = "",
        val failTexts: List<String> = listOf("密码错误", "账号或密码错误", "验证码错误", "账号已被锁定"),
        val captchaSelector: String = ".captcha, .slider-verify, .geetest_panel, .geetest_holder, .nc_wrapper, .nc-container",
        val timeoutMs: Int = 30000,
        val retry: Int = 1,
    )

    /** 生成器启发式结果：给 UI 显示并决定默认写出的 auth.order。 */
    data class AuthHint(
        val order: List<String>? = null,
        val manualRequired: Boolean = false,
        val unsupported: Boolean = false,
        val note: String = "",
        val webview: WebviewGenSpec? = null,
    )

    /** 账号模板是否要追加 @运营商 后缀；只在用户明确开启或抓到账号本身带后缀时使用。 */
    private val KNOWN_ISP_SUFFIXES = setOf(
        "telecom", "mobile", "unicom", "cmcc", "ctcc", "cucc",
        "dx", "lt", "yd", "edu", "cernet", "after", "before", "staff", "student",
    )

    fun withIspSuffix(login: HarRequest, userKey: String, enabled: Boolean): HarRequest {
        if (!enabled || userKey.isBlank()) return login
        fun rewrite(pair: RawPair): RawPair {
            if (!pair.key.equals(userKey, true)) return pair
            val decoded = pair.value
            val suffix = decoded.substringAfterLast('@', "")
            // 已经是 ${isp} 模板，或账号本来就带 @ 后缀，交给 C++ 侧保留/归一化。
            if (decoded.contains("@${'$'}{isp}") ||
                suffix.lowercase(Locale.ROOT) in KNOWN_ISP_SUFFIXES ||
                decoded.contains('@')
            ) return pair
            // %40%24%7Bisp%7D -> @${isp}，保持 query 原始编码不被二次改写。
            return pair.copy(valueRaw = pair.valueRaw + "%40%24%7Bisp%7D")
        }
        return login.copy(
            query = login.query.map(::rewrite),
            formBody = login.formBody.map(::rewrite),
            fields = login.fields.map(::rewrite),
        )
    }

    fun buildYaml(spec: BuildSpec): String {
        if (!NativeBridge.isNativeAvailable()) throw HarException("C++ 生成器未加载")
        val obj = JSONObject().apply {
            put("pluginId", spec.pluginId)
            put("pluginName", spec.pluginName)
            put("description", spec.description)
            put("ssid", spec.ssid)
            put("login", requestToJson(spec.login))
            put("check", requestToJson(spec.check))
            put("usernameKey", spec.usernameKey)
            put("passwordKey", spec.passwordKey)
            put("successKeyword", spec.successKeyword)
            put("onlineKeyword", spec.onlineKeyword)
            put("offlineKeyword", spec.offlineKeyword)
        }
        val text = NativeBridge.nativeHarBuildYaml(obj.toString())
        val result = runCatching { JSONObject(text) }.getOrNull()
            ?: throw HarException("C++ 生成器返回了无效结果")
        if (result.has("error")) throw HarException(result.optString("error"))
        return injectIsps(injectAuth(result.optString("yaml"), spec), spec.isps)
    }

    /**
     * 在 check: 之前插入 auth / fallback 段。
     * - 只写 auth.order 非空的情况；旧插件默认 [http] 的语义由 C++ 引擎兜底。
     * - order 含 webview_* 时同步写出 fallback.webview.enabled: true + 选择器与 fail 规则。
     * - 不写空 success 规则：让 runner 注入提交后稍等交给服务侧 check 复核，避免永远匹配不到超时。
     */
    private fun injectAuth(yaml: String, spec: BuildSpec): String {
        val order = spec.authOrder?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct().orEmpty()
        if (order.isEmpty()) return yaml
        val marker = "\ncheck:\n"
        val at = yaml.indexOf(marker)
        if (at < 0) return yaml
        val hasWebview = order.any { it == "webview_headless" || it == "webview_activity" }
        // 多方式尝试链：任意一环提交后服务侧校验不通过，都继续尝试后面的方式（例如 HTTP → WebView）。
        val continueOnVerifyFailed = order.size > 1
        // 多方式固定尝试链不记住上次成功方式，避免下次被提到前面破坏生成时的尝试顺序。
        val rememberLastSuccess = order.size <= 1
        val block = buildString {
            append("auth:\n")
            append("  order: [").append(order.joinToString(", ")).append("]\n")
            append("  continue_on_verify_failed: ").append(if (continueOnVerifyFailed) "true" else "false").append('\n')
            append("  remember_last_success: ").append(if (rememberLastSuccess) "true" else "false").append('\n')
            if (spec.manualRequired) append("  manual_required: true\n")
            append("  timeouts_ms:\n")
            append("    http: 10000\n")
            append("    webview_headless: 15000\n")
            append("    webview_activity: 30000\n")
            if (hasWebview) {
                val w = spec.webview ?: WebviewGenSpec()
                append("fallback:\n")
                append("  webview:\n")
                append("    enabled: true\n")
                if (w.loginPageUrl.isNotBlank()) {
                    append("    login_page_url: ").append(yamlQuote(w.loginPageUrl)).append('\n')
                }
                append("    allowed_hosts: [")
                append(w.allowedHosts.distinct().joinToString(", ") { yamlQuote(it) })
                append("]\n")
                append("    username_selector: ").append(yamlQuote(w.usernameSelector)).append('\n')
                append("    password_selector: ").append(yamlQuote(w.passwordSelector)).append('\n')
                append("    submit_selector: ").append(yamlQuote(w.submitSelector)).append('\n')
                if (w.waitForSelector.isNotBlank()) {
                    append("    wait_for_selector: ").append(yamlQuote(w.waitForSelector)).append('\n')
                }
                if (w.iframeSelector.isNotBlank()) {
                    append("    iframe_selector: ").append(yamlQuote(w.iframeSelector)).append('\n')
                }
                append("    extra_fields: []\n")
                append("    fail:\n")
                append("      text_contains: [")
                append(w.failTexts.joinToString(", ") { yamlQuote(it) })
                append("]\n")
                append("      selector_exists: ").append(yamlQuote(w.captchaSelector)).append('\n')
                append("    timeout_ms: ").append(w.timeoutMs.coerceIn(3000, 300000)).append('\n')
                append("    retry: ").append(w.retry.coerceIn(0, 5)).append('\n')
            }
        }
        return yaml.substring(0, at + 1) + block + yaml.substring(at + 1)
    }

    private fun injectIsps(yaml: String, isps: List<IspDef>): String {
        if (isps.isEmpty()) return yaml
        val marker = "\ncheck:\n"
        val at = yaml.indexOf(marker)
        if (at < 0) return yaml
        val block = buildString {
            append("isps:\n")
            isps.forEachIndexed { index, isp ->
                append("  - id: ").append(yamlQuote(isp.id)).append('\n')
                append("    name: ").append(yamlQuote(isp.label)).append('\n')
                if (isp.default || index == 0) append("    default: true\n")
            }
        }
        return yaml.substring(0, at + 1) + block + yaml.substring(at + 1)
    }

    private fun yamlQuote(value: String): String =
        "\"" + value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", " ").replace("\n", " ").replace("\t", " ")
            .trim() + "\""

    private fun requestToJson(r: HarRequest): JSONObject = JSONObject().apply {
        put("index", r.index)
        put("method", r.method)
        put("url", r.url)
        put("scheme", r.scheme)
        put("host", r.host)
        put("port", r.port)
        put("authority", r.authority)
        put("path", r.path)
        put("query", pairsToJson(r.query))
        put("headers", JSONArray().apply {
            r.headers.forEach { (k, v) -> put(JSONArray().put(k).put(v)) }
        })
        put("bodyKind", r.bodyKind.name)
        put("formBody", pairsToJson(r.formBody))
        put("jsonBody", r.jsonBody ?: JSONObject.NULL)
        put("rawBody", r.rawBody ?: "")
        put("status", r.status)
        put("responseMime", r.responseMime)
        put("responseText", r.responseText ?: JSONObject.NULL)
        put("onlineStatus", JSONArray().apply { r.onlineStatus.forEach { put(it) } })
        put("offlineStatus", JSONArray().apply { r.offlineStatus.forEach { put(it) } })
    }

    private fun pairsToJson(pairs: List<RawPair>): JSONArray = JSONArray().apply {
        pairs.forEach { p ->
            put(JSONObject().apply {
                put("keyRaw", p.keyRaw)
                put("valueRaw", p.valueRaw)
            })
        }
    }

    /** 生成安全的插件 id / 文件名（纯 ASCII，带时间戳）。 */
    fun newId(prefix: String = "har"): String {
        val ts = java.text.SimpleDateFormat("MMddHHmmss", Locale.US).format(java.util.Date())
        return "$prefix-$ts"
    }
}
