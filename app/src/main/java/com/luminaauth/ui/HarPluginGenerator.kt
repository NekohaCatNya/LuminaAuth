package com.luminaauth.ui

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.min

/**
 * HAR → 校园网插件生成器。
 *
 * 只做三件事：
 * 1) 从浏览器/抓包工具导出的 HAR 里挑出「提交登录」那一条请求；
 * 2) 把账号、密码、IP、MAC 这些每次都会变的字段替换成插件模板变量；
 * 3) 按插件 YAML 规范拼出文本，交给 C++ 插件引擎校验后落盘。
 *
 * 请求头按用户要求整段保留，只剔除传输层会自动重写的头
 * （Host / Content-Length / Connection 等），否则会和 native_http 冲突。
 */
internal object HarPluginGenerator {

    /** HAR 文件上限：再大基本是带图片的整站导出，手机解析会卡死。 */
    const val MAX_HAR_BYTES = 24 * 1024 * 1024
    private const val MAX_ENTRIES = 4000
    private const val MAX_RESPONSE_TEXT = 16 * 1024
    private const val MAX_REQUEST_BODY = 1024 * 1024

    // ---------------- 数据模型 ----------------

    /** 原始 key=value 文本对；raw 原样保留编码，value 用于展示和匹配。 */
    data class RawPair(val keyRaw: String, val valueRaw: String) {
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
        fun fieldPairs(): List<RawPair> {
            val out = ArrayList<RawPair>()
            val seen = HashSet<String>()
            (query + formBody).forEach {
                if (seen.add(it.key)) out.add(it)
            }
            jsonBody?.let { obj ->
                obj.keys().forEach { k ->
                    if (seen.add(k)) {
                        out.add(RawPair(k, obj.optString(k, "")))
                    }
                }
            }
            return out
        }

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
    )

    class HarException(message: String) : Exception(message)

    // ---------------- HAR 解析 ----------------

    fun analyze(raw: String): Analysis {
        val root = try {
            JSONObject(raw)
        } catch (t: Throwable) {
            throw HarException("不是合法 JSON，确认导出的是 HAR 文件")
        }
        val log = root.optJSONObject("log") ?: throw HarException("缺少 log 节点，不是 HAR 1.2 文件")
        val entries = log.optJSONArray("entries") ?: throw HarException("HAR 里没有 entries")
        if (entries.length() == 0) throw HarException("HAR 里没有任何请求")

        val requests = ArrayList<HarRequest>()
        val limit = min(entries.length(), MAX_ENTRIES)
        for (i in 0 until limit) {
            val entry = entries.optJSONObject(i) ?: continue
            val req = entry.optJSONObject("request") ?: continue
            val built = parseRequest(i, req, entry.optJSONObject("response")) ?: continue
            requests.add(built)
        }
        if (requests.isEmpty()) throw HarException("没有可用的 HTTP 请求（可能全是静态资源或格式异常）")

        val scored = requests.map {
            val reasons = loginReasons(it)
            ScoredRequest(it, loginScore(it), reasons.map { r -> "${r.first} ${if (r.second > 0) "+" else ""}${r.second}" })
        }
            .filter { it.score >= LOGIN_THRESHOLD }
            .sortedWith(compareByDescending<ScoredRequest> { it.score }.thenBy { it.request.index })

        val checks = requests.map {
            val reasons = checkReasons(it)
            ScoredRequest(it, checkScore(it), reasons.map { r -> "${r.first} ${if (r.second > 0) "+" else ""}${r.second}" })
        }
            .filter { it.score >= CHECK_THRESHOLD }
            .sortedWith(compareByDescending<ScoredRequest> { it.score }.thenBy { it.request.index })

        return Analysis(
            entries = entries.length(),
            usable = requests.size,
            loginCandidates = scored,
            checkCandidates = checks,
            all = requests.filterNot { isStatic(it) },
        )
    }

    private fun parseRequest(index: Int, req: JSONObject, resp: JSONObject?): HarRequest? {
        val urlRaw = req.optString("url").trim()
        if (urlRaw.isEmpty()) return null
        val uri = try {
            URI(urlRaw)
        } catch (t: Throwable) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host ?: return null
        if (host.isEmpty() || host.contains(':')) return null // 引擎的白名单/URL 解析不支持 IPv6 字面量
        val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val queryRaw = uri.rawQuery.orEmpty()

        val method = req.optString("method", "GET").uppercase(Locale.ROOT)
        if (method != "GET" && method != "POST") return null

        val headers = ArrayList<Pair<String, String>>()
        var hostHeader = ""
        req.optJSONArray("headers")?.let { arr ->
            for (i in 0 until arr.length()) {
                val h = arr.optJSONObject(i) ?: continue
                val n = h.optString("name").trim()
                val v = h.optString("value").replace("\r", "").replace("\n", "")
                if (n.equals("Host", true) && v.isNotEmpty()) hostHeader = v
                if (n.isNotEmpty() && v.isNotEmpty()) headers.add(n to v)
            }
        }

        val post = req.optJSONObject("postData")
        val mime = post?.optString("mimeType").orEmpty().lowercase(Locale.ROOT)
        val text = (post?.opt("text") as? String)?.takeIf { it.isNotBlank() }
        val params = ArrayList<RawPair>()
        post?.optJSONArray("params")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                val k = p.optString("name")
                if (k.isEmpty()) continue
                params.add(RawPair(k, p.optString("value")))
            }
        }

        val bodyKind: BodyKind
        val form: List<RawPair>
        val json: JSONObject?
        when {
            method != "POST" || (text == null && params.isEmpty()) -> {
                bodyKind = BodyKind.NONE; form = emptyList(); json = null
            }
            mime.contains("multipart") -> {
                // multipart 的字段散落在 boundary 里，逐段替换容易破坏长度和边界；
                // 先按原始请求体保留，保存前会检测到“密码仍在原文里”并拦下。
                bodyKind = BodyKind.RAW; form = emptyList(); json = null
            }
            mime.contains("json") -> {
                bodyKind = BodyKind.JSON; form = emptyList()
                json = text?.let { runCatching { JSONObject(it) }.getOrNull() }
                    ?: params.takeIf { it.isNotEmpty() }?.let { list ->
                        JSONObject().also { o -> list.forEach { p -> o.put(p.key, p.value) } }
                    }
                if (json == null) return buildRequest(
                    index, method, urlRaw, scheme, host, port, path, queryRaw, hostHeader,
                    headers, BodyKind.RAW, emptyList(), null, text, resp,
                )
            }
            mime.contains("x-www-form-urlencoded") ||
                (mime.isEmpty() && text != null && text.contains('=') && text.contains('&') &&
                    !text.trimStart().startsWith("{") && !text.trimStart().startsWith("<")) -> {
                bodyKind = BodyKind.FORM
                form = when {
                    text != null -> parsePairs(text)
                    else -> params
                }
                json = null
            }
            params.isNotEmpty() -> {
                bodyKind = BodyKind.FORM; form = params; json = null
            }
            else -> {
                bodyKind = BodyKind.RAW; form = emptyList(); json = null
            }
        }
        return buildRequest(
            index, method, urlRaw, scheme, host, port, path, queryRaw, hostHeader,
            headers, bodyKind, form, json, text, resp,
        )
    }

    private fun buildRequest(
        index: Int, method: String, url: String, scheme: String, host: String, port: Int,
        path: String, queryRaw: String, hostHeader: String,
        headers: List<Pair<String, String>>,
        bodyKind: BodyKind, form: List<RawPair>, json: JSONObject?, rawBody: String?,
        resp: JSONObject?,
    ): HarRequest {
        val authority = hostHeader.ifBlank {
            if (port == if (scheme == "https") 443 else 80) host else "$host:$port"
        }
        val status = resp?.optInt("status", 0) ?: 0
        val content = resp?.optJSONObject("content")
        val mime = content?.optString("mimeType").orEmpty()
        val encoding = content?.optString("encoding").orEmpty()
        // 图片/字体/音视频的 base64 不解码、不保留：几千条记录时这是最主要的内存炸弹
        val textual = (mime.isNotEmpty() && (
            mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") ||
                mime.contains("javascript") || mime.contains("x-www-form-urlencoded")
            )) || (mime.isEmpty() && !encoding.equals("base64", true))
        var respText = if (textual) (content?.opt("text") as? String)?.takeIf { it.isNotBlank() } else null
        val encodedText = respText
        if (encodedText != null && content?.optString("encoding") == "base64") {
            respText = runCatching {
                String(android.util.Base64.decode(encodedText, android.util.Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull()
        }
        return HarRequest(
            index = index,
            method = method,
            url = url,
            scheme = scheme,
            host = host,
            port = port,
            authority = authority,
            path = path,
            query = if (queryRaw.isBlank()) emptyList() else parsePairs(queryRaw),
            headers = headers,
            bodyKind = bodyKind,
            formBody = form,
            jsonBody = json,
            rawBody = rawBody?.take(MAX_REQUEST_BODY)?.replace("\r\n", "\n")?.replace("\r", "\n"),
            status = status,
            responseMime = mime,
            responseText = respText?.take(MAX_RESPONSE_TEXT),
        )
    }

    private fun parsePairs(text: String): List<RawPair> {
        if (text.isBlank()) return emptyList()
        return text.split('&').mapNotNull { part ->
            if (part.isEmpty()) return@mapNotNull null
            val eq = part.indexOf('=')
            if (eq < 0) RawPair(part, "") else RawPair(part.substring(0, eq), part.substring(eq + 1))
        }
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (t: Throwable) {
        s
    }

    // ---------------- 打分 ----------------

    private const val LOGIN_THRESHOLD = 50
    private const val CHECK_THRESHOLD = 35

    private val STATIC_EXT = Regex(
        "\\.(png|jpe?g|gif|webp|bmp|svg|ico|css|js|mjs|woff2?|ttf|otf|eot|mp4|mp3|m4a|webm|map)(\\?|$)",
        RegexOption.IGNORE_CASE,
    )
    private val LOGIN_HINT = Regex("login|logon|auth|portal|eportal|signin|sign_in|connect|drcom|srun", RegexOption.IGNORE_CASE)
    private val CHECK_HINT = Regex("chkstatus|check|online|status|heartbeat|keepalive|keep_alive|probe|detect|dr1002", RegexOption.IGNORE_CASE)

    private fun isStatic(req: HarRequest): Boolean =
        STATIC_EXT.containsMatchIn(req.url) || req.responseMime.startsWith("image/") ||
            req.responseMime.startsWith("font/") || req.responseMime.startsWith("text/css") ||
            req.responseMime.contains("javascript")

    fun loginScore(req: HarRequest): Int = loginReasons(req).sumOf { it.second }

    fun checkScore(req: HarRequest): Int = checkReasons(req).sumOf { it.second }

    fun usernameScore(key: String): Int {
        val n = normalize(key)
        if (n.contains("pass") || n.contains("pwd")) return -1
        return when {
            n == "username" || n == "user" || n == "userid" || n == "useraccount" ||
                n == "account" || n == "loginname" || n == "uid" -> 100
            n.contains("username") -> 95
            n.contains("useraccount") || n.contains("account") -> 90
            n.contains("userid") -> 85
            n == "studentid" || n == "studentno" || n == "stuno" -> 70
            n.contains("login") -> 60
            n.contains("user") -> 55
            n.contains("student") -> 50
            n == "name" -> 30
            else -> -1
        }
    }

    fun passwordScore(key: String): Int {
        val n = normalize(key)
        if (n.contains("bypass") || n.contains("passport")) return -1
        return when {
            n.contains("password") -> 100
            n.contains("passwd") -> 95
            n.contains("pwd") -> 90
            n == "pass" -> 85
            n.contains("pass") -> 70
            else -> -1
        }
    }

    private fun normalize(key: String): String =
        key.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    fun bestUsernameKey(req: HarRequest): String? =
        req.fieldPairs().map { it.key to usernameScore(it.key) }
            .filter { it.second >= 40 }
            .maxByOrNull { it.second }?.first

    fun bestPasswordKey(req: HarRequest): String? =
        req.fieldPairs().map { it.key to passwordScore(it.key) }
            .filter { it.second >= 40 }
            .maxByOrNull { it.second }?.first

    private fun loginReasons(req: HarRequest): List<Pair<String, Int>> {
        if (isStatic(req)) return listOf("静态资源" to -200)
        val out = ArrayList<Pair<String, Int>>()
        val user = bestUsernameKey(req)
        val pass = bestPasswordKey(req)
        if (pass != null) out.add("疑似密码字段 $pass" to 45)
        if (user != null) out.add("疑似账号字段 $user" to 30)
        if (user != null && pass != null) out.add("账号+密码同请求" to 12)
        if (req.method == "POST") out.add("POST 提交" to 15)
        if (req.bodyKind == BodyKind.FORM) out.add("表单请求体" to 8)
        if (req.bodyKind == BodyKind.JSON) out.add("JSON 请求体" to 6)
        if (LOGIN_HINT.containsMatchIn(req.url)) out.add("URL 含登录关键字" to 15)
        if (req.url.contains("logout", true)) out.add("登出请求" to -60)
        if (req.query.isEmpty() && req.bodyKind == BodyKind.NONE) out.add("没有任何参数" to -30)
        if (req.responseMime.contains("json")) out.add("响应是 JSON" to 5)
        if (req.status in 200..399) out.add("请求成功" to 3)
        return out
    }

    private fun checkReasons(req: HarRequest): List<Pair<String, Int>> {
        if (isStatic(req)) return listOf("静态资源" to -200)
        val out = ArrayList<Pair<String, Int>>()
        val pass = bestPasswordKey(req)
        if (req.method != "GET" && !(req.method == "POST" && pass == null)) {
            out.add("提交型请求，不像状态检测" to -80)
        }
        if (CHECK_HINT.containsMatchIn(req.url)) out.add("URL 含检测关键字" to 30)
        val body = req.responseText.orEmpty()
        if (body.contains("\"result\"") || body.contains("\"online\"") ||
            body.contains("\"status\"") || body.contains("dr1002")
        ) out.add("响应含状态字段" to 20)
        if (req.query.size <= 6) out.add("参数较少" to 8)
        if (req.bodyKind == BodyKind.NONE) out.add("无请求体" to 5)
        if (req.status in 200..399) out.add("响应正常" to 5)
        if (req.method == "POST") out.add("POST 探测" to 5)
        if (req.url.contains("login", true) || req.url.contains("logout", true)) out.add("登录类地址" to -20)
        return out
    }

    // ---------------- 模板替换 ----------------

    private fun isIpKey(key: String): Boolean {
        val n = normalize(key)
        if (n.contains("ipv6") || n.contains("acip") || n.contains("gateway") ||
            n.contains("server") || n.contains("dns") || n.contains("v6")
        ) return false
        return n == "ip" || n == "userip" || n == "clientip" || n == "loginip" ||
            n == "localip" || n == "wlanuserip" ||
            (n.contains("ip") && (n.contains("user") || n.contains("client")))
    }

    private fun isMacKey(key: String): Boolean {
        val n = normalize(key)
        if (n.contains("acmac") || n.contains("gateway") || n.contains("server")) return false
        return n == "mac" || n == "usermac" || n == "clientmac" || n == "wlanusermac" ||
            (n.contains("mac") && (n.contains("user") || n.contains("client")))
    }

    fun replaceValue(key: String, userKey: String, passKey: String): String? = when {
        key.equals(userKey, ignoreCase = true) -> "\${username}"
        key.equals(passKey, ignoreCase = true) -> "\${password}"
        isIpKey(key) -> "\${ip}"
        isMacKey(key) -> "\${mac}"
        else -> null
    }

    /**
     * Dr.COM 一类门户把账号拼成 `%2C1%2C20230001`（,1,账号）。
     * 直接整体替换会丢掉前缀标志位，服务器会拒登，所以保留最后一个逗号之前的部分。
     * 只在前面的段都是很短的标志位时才这么做，普通账号不会误伤。
     */
    private fun usernameAffix(value: String): String? {
        if (!value.contains(',')) return null
        val parts = value.split(',')
        if (parts.size < 2) return null
        val tail = parts.last()
        if (tail.length < 2) return null
        if (parts.dropLast(1).any { it.length > 3 }) return null
        return value.substring(0, value.lastIndexOf(',') + 1)
    }

    private fun usernameTemplate(p: RawPair): String {
        val affix = usernameAffix(p.value) ?: return "\${username}"
        // 前缀在原文里可能是 %2C，按原文最后一个逗号切，编码保持原样
        val m = Regex("(?i)%2c|,").findAll(p.valueRaw).lastOrNull() ?: return "\${username}"
        return p.valueRaw.substring(0, m.range.last + 1) + "\${username}"
    }

    /**
     * ePortal 这类门户把真正的参数再塞进 queryString=wlanuserip%3D...%26mac%3D...。
     * 只替换外层键会把抓包时的 IP/MAC 写死，所以把内层 query 解出来重建，
     * 再整体 URL 编码，最后把 ${username} 这类占位符还原成字面量供引擎展开。
     */
    private fun nestedTemplate(p: RawPair, userKey: String, passKey: String): String? {
        if (p.value.length < 8 || !p.value.contains('&') || !p.value.contains('=')) return null
        val inner = parsePairs(p.value)
        if (inner.size < 2) return null
        val hasTemplate = inner.any {
            it.key.equals(userKey, true) || it.key.equals(passKey, true) ||
                isIpKey(it.key) || isMacKey(it.key)
        }
        if (!hasTemplate) return null
        val rebuilt = inner.joinToString("&") { item ->
            val repl = when {
                item.key.equals(userKey, true) -> usernameTemplate(item)
                item.key.equals(passKey, true) -> "\${password}"
                isIpKey(item.key) -> "\${ip}"
                isMacKey(item.key) -> "\${mac}"
                else -> null
            }
            "${item.keyRaw}=${repl ?: item.valueRaw}"
        }
        return try {
            URLEncoder.encode(rebuilt, "UTF-8")
                .replace("%24%7Busername%7D", "\${username}")
                .replace("%24%7Bpassword%7D", "\${password}")
                .replace("%24%7Bip%7D", "\${ip}")
                .replace("%24%7Bmac%7D", "\${mac}")
        } catch (t: Throwable) {
            null
        }
    }

    private fun rebuildPairs(pairs: List<RawPair>, userKey: String, passKey: String): String =
        pairs.joinToString("&") { p ->
            val replaced = when {
                p.key.equals(userKey, ignoreCase = true) -> usernameTemplate(p)
                p.key.equals(passKey, ignoreCase = true) -> "\${password}"
                isIpKey(p.key) -> "\${ip}"
                isMacKey(p.key) -> "\${mac}"
                else -> nestedTemplate(p, userKey, passKey)
            }
            if (replaced != null) "${p.keyRaw}=$replaced" else "${p.keyRaw}=${p.valueRaw}"
        }

    /** 请求头里可能嵌着抓包时的 IP/MAC（典型是 Referer），一并模板化。 */
    private fun templateHeaderValue(value: String, req: HarRequest): String {
        var out = value
        val refs = ArrayList<RawPair>()
        refs.addAll(req.query)
        refs.addAll(req.formBody)
        req.query.forEach { p -> refs.addAll(parsePairs(p.value)) }
        req.formBody.forEach { p -> refs.addAll(parsePairs(p.value)) }
        refs.forEach { p ->
            val ph = when {
                isIpKey(p.key) -> "\${ip}"
                isMacKey(p.key) -> "\${mac}"
                else -> null
            } ?: return@forEach
            if (p.value.length >= 6) out = out.replace(p.value, ph)
        }
        // 检测请求本身可能没有 IP 参数（只有 Referer 里带），用键名兜底
        out = HEADER_ADDR_KEY.replace(out) { m ->
            val key = m.groupValues[1]
            val ph = if (key.contains("mac", true)) "\${mac}" else "\${ip}"
            "$key=$ph"
        }
        return out
    }

    private val HEADER_ADDR_KEY = Regex(
        "(?i)(?<![A-Za-z_])((?:wlan_?)?user_?ip|(?:wlan_?)?client_?ip|login_?ip|(?:wlan_?)?user_?mac|(?:wlan_?)?client_?mac|mac)=([^&;\\s]+)",
    )

    private fun replaceJson(obj: JSONObject, userKey: String, passKey: String): JSONObject {
        val out = JSONObject()
        obj.keys().forEach { k ->
            val v = obj.opt(k)
            out.put(
                k,
                when (v) {
                    is JSONObject -> replaceJson(v, userKey, passKey)
                    is JSONArray -> JSONArray().also { arr ->
                        for (i in 0 until v.length()) {
                            val item = v.opt(i)
                            arr.put(if (item is JSONObject) replaceJson(item, userKey, passKey) else item)
                        }
                    }
                    is String -> when {
                        k.equals(userKey, ignoreCase = true) ->
                            (usernameAffix(v) ?: "") + "\${username}"
                        k.equals(passKey, ignoreCase = true) -> "\${password}"
                        else -> replaceValue(k, userKey, passKey) ?: v
                    }
                    else -> replaceValue(k, userKey, passKey) ?: v
                },
            )
        }
        return out
    }

    private fun bodyText(req: HarRequest, userKey: String, passKey: String): String = when (req.bodyKind) {
        BodyKind.FORM -> rebuildPairs(req.formBody, userKey, passKey)
        BodyKind.JSON -> req.jsonBody?.let { replaceJson(it, userKey, passKey).toString() }
            ?: req.rawBody.orEmpty()
        BodyKind.RAW -> req.rawBody.orEmpty()
        BodyKind.NONE -> ""
    }

    private fun filteredHeaders(req: HarRequest): List<Pair<String, String>> {
        val skip = setOf(
            "host", "content-length", "connection", "proxy-connection", "keep-alive",
            "transfer-encoding", "upgrade", "http2-settings", "te", "trailer",
            // 浏览器会带 br/zstd，引擎只会解 gzip/deflate；协商头统一重写，避免响应解不开
            "accept-encoding",
        )
        val seen = HashSet<String>()
        val out = ArrayList<Pair<String, String>>()
        req.headers.forEach { (name, value) ->
            if (name.startsWith(":")) return@forEach
            val lower = name.lowercase(Locale.ROOT)
            if (lower in skip) return@forEach
            val clean = templateHeaderValue(value.replace("\r", "").replace("\n", "").trim(), req)
            if (clean.isEmpty()) return@forEach
            if (!seen.add(lower)) {
                // 同名头（HTTP/2 拆分的 Cookie 等）合并而不是丢弃，保证用户要求“头完整带进去”
                val idx = out.indexOfFirst { it.first.equals(name, true) }
                if (idx >= 0) {
                    val sep = if (lower == "cookie") "; " else ", "
                    out[idx] = out[idx].first to (out[idx].second + sep + clean)
                }
                return@forEach
            }
            out.add(name to clean)
        }
        return out
    }

    /** 生成 YAML 里的原始 HTTP 请求块。 */
    fun rawRequest(req: HarRequest, userKey: String, passKey: String): String {
        val sb = StringBuilder()
        val query = rebuildPairs(req.query, userKey, passKey)
        sb.append(req.method).append(' ').append(req.path)
        if (query.isNotEmpty()) sb.append('?').append(query)
        sb.append(" HTTP/1.1\n")
        sb.append("Host: ").append(req.authority).append('\n')
        val hs = filteredHeaders(req).toMutableList()
        hs.add("Accept-Encoding" to "gzip, deflate")
        // 少数 fetch/XHR 的 HAR 不记录 Content-Type，补上标准值，否则服务端可能直接拒收
        if (req.method == "POST" && hs.none { it.first.equals("Content-Type", true) }) {
            when (req.bodyKind) {
                BodyKind.FORM -> hs.add("Content-Type" to "application/x-www-form-urlencoded")
                BodyKind.JSON -> hs.add("Content-Type" to "application/json")
                else -> {}
            }
        }
        hs.forEach { (k, v) -> sb.append(k).append(": ").append(v).append('\n') }
        if (req.method == "POST") {
            val body = bodyText(req, userKey, passKey)
            if (body.isNotEmpty()) sb.append('\n').append(body)
        }
        return sb.toString().trimEnd('\n')
    }

    // ---------------- 关键词推断 ----------------

    private data class Marker(val key: String, val raw: String, val value: String)

    private val MARKER_REGEX = Regex(
        "\"([A-Za-z_][A-Za-z0-9_]*)\"\\s*:\\s*\"?(1|0|true|false|success|fail|ok|error|online|offline)(?![A-Za-z0-9])\"?",
        RegexOption.IGNORE_CASE,
    )

    private fun findMarker(body: String?): Marker? {
        if (body.isNullOrBlank()) return null
        // 优先 result/online/success，避免把 {"status":0,"result":1} 里的 status 当在线状态
        val priority = listOf("online" to 10, "result" to 9, "success" to 8, "logged" to 7, "state" to 5, "status" to 3)
        var best: Marker? = null
        var bestScore = 0
        MARKER_REGEX.findAll(body).forEach { match ->
            val key = match.groupValues[1]
            val score = priority.filter { key.contains(it.first, true) }.maxOfOrNull { it.second } ?: 0
            if (score > bestScore) {
                best = Marker(key, match.value, match.groupValues[2])
                bestScore = score
            }
        }
        return best
    }

    private fun flip(marker: Marker): String {
        val v = marker.value
        val flipped = when (v.lowercase(Locale.ROOT)) {
            "1" -> "0"
            "0" -> "1"
            "true" -> "false"
            "false" -> "true"
            "success" -> "fail"
            "fail" -> "success"
            "ok" -> "error"
            "error" -> "ok"
            "online" -> "offline"
            "offline" -> "online"
            else -> v
        }
        val end = if (marker.raw.endsWith("\"")) marker.raw.length - 1 else marker.raw.length
        val start = end - v.length
        return marker.raw.replaceRange(start, end, flipped)
    }

    private fun isTruthy(value: String): Boolean {
        val v = value.lowercase(Locale.ROOT)
        return v == "1" || v == "true" || v == "success" || v == "ok" || v == "online"
    }

    /** 从检测响应推断在线 / 离线关键字。 */
    fun detectOnlineOffline(body: String?): Pair<String, String> {
        val marker = findMarker(body)
        if (marker != null) {
            return if (isTruthy(marker.value)) marker.raw to flip(marker) else flip(marker) to marker.raw
        }
        val text = body.orEmpty()
        val online = when {
            text.contains("已经在线") -> "已经在线"
            text.contains("已登录") -> "已登录"
            text.contains("\"online\":true") -> "\"online\":true"
            else -> ""
        }
        val offline = when {
            text.contains("未登录") -> "未登录"
            text.contains("离线") -> "离线"
            text.contains("\"online\":false") -> "\"online\":false"
            else -> ""
        }
        return online to offline
    }

    /** 非空验证码字段：这种请求没法自动重放，必须拦下。 */
    fun captchaValue(req: HarRequest): String? = req.fieldPairs().firstOrNull {
        Regex("captcha|validcode|verifycode|checkcode|vcode", RegexOption.IGNORE_CASE)
            .containsMatchIn(it.key) && it.value.isNotBlank()
    }?.value

    /** 生成前给用户看的人话风险提示（不阻断保存，除非调用方自己拦）。 */
    fun loginConcerns(req: HarRequest, passKey: String): List<String> {
        val out = ArrayList<String>()
        if (req.method == "GET" && passKey.isNotBlank()) {
            out.add("这是 GET 登录，密码会明文出现在 URL 里")
        }
        val pairs = req.fieldPairs()
        val risky = pairs.filter { it.value.isNotBlank() }.map { it.key }.filter {
            Regex("token|csrf|nonce|captcha|verify", RegexOption.IGNORE_CASE).containsMatchIn(it)
        }
        if (risky.isNotEmpty()) {
            out.add("请求带 ${risky.take(3).joinToString("/")} 等一次性参数，过期后要重新抓包")
        }
        if (req.headers.any { it.first.equals("Authorization", true) && it.second.startsWith("Basic ", true) }) {
            out.add("请求头带 Basic Authorization，插件只能重放抓包账号，换人需要重新生成")
        }
        val signHeaders = req.headers.map { it.first }.filter {
            Regex("(^|[-_])(sign|signature|digest)$|content-md5|x-ca-", RegexOption.IGNORE_CASE).containsMatchIn(it)
        }
        if (signHeaders.isNotEmpty()) {
            out.add("请求头带 ${signHeaders.take(2).joinToString("/")} 签名，密码替换后签名可能对不上")
        }
        val pw = pairs.firstOrNull { it.key.equals(passKey, true) }?.value.orEmpty()
        if (pw.length >= 32 && pw.matches(Regex("^[A-Za-z0-9+/=]+$"))) {
            out.add("密码疑似 JS 加密后的密文，换设备或换密码后可能失败")
        }
        return out
    }

    /** 从登录响应推断成功关键字；返回空表示不写 success_when。 */
    fun detectSuccess(body: String?): String {
        val marker = findMarker(body)
        // 只有响应明确是“成功值”时才写 success_when；
        // 否则把失败响应当成功模板，会把每次失败都判成成功。
        if (marker != null) return if (isTruthy(marker.value)) marker.raw else ""
        val text = body.orEmpty()
        return when {
            text.contains("登录成功") -> "登录成功"
            text.contains("认证成功") -> "认证成功"
            text.contains("\"success\":true") -> "\"success\":true"
            else -> ""
        }
    }

    // ---------------- YAML 拼装 ----------------

    private fun q(s: String): String = "\"" + s
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\r", "")
        .replace("\n", "\\n")
        .replace("\t", "\\t") + "\""

    private fun block(text: String, indent: String): String =
        text.split('\n').joinToString("\n") { if (it.isEmpty()) "" else indent + it }

    private fun hostEntries(reqs: List<HarRequest>): List<String> =
        reqs.map { it.hostPort.lowercase(Locale.ROOT) }.distinct()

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
    )

    fun buildYaml(spec: BuildSpec): String {
        val sb = StringBuilder()
        sb.append("id: ").append(q(spec.pluginId)).append('\n')
        sb.append("name: ").append(q(spec.pluginName)).append('\n')
        sb.append("version: 1\n")
        sb.append("description: ").append(q(spec.description)).append('\n')

        sb.append("network:\n")
        sb.append("  ssid:\n")
        spec.ssid.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach {
            sb.append("    - ").append(q(it)).append('\n')
        }
        sb.append("  bind_process: true\n")
        sb.append("  promote_network: true\n")
        sb.append("  auth_over_wifi: true\n")

        sb.append("sandbox:\n")
        sb.append("  hosts:\n")
        hostEntries(listOf(spec.login, spec.check)).forEach { sb.append("    - ").append(q(it)).append('\n') }

        sb.append("fields:\n")
        sb.append("  - id: username\n")
        sb.append("    name: ").append(q("用户名")).append('\n')
        sb.append("    type: text\n")
        sb.append("    required: true\n")
        sb.append("  - id: password\n")
        sb.append("    name: ").append(q("密码")).append('\n')
        sb.append("    type: password\n")
        sb.append("    required: true\n")

        sb.append("check:\n")
        sb.append("  request: |\n")
        sb.append(block(rawRequest(spec.check, spec.usernameKey, spec.passwordKey), "    ")).append('\n')
        if (spec.onlineKeyword.isNotBlank()) {
            sb.append("  online_when:\n")
            sb.append("    contains: ").append(q(spec.onlineKeyword)).append('\n')
        }
        if (spec.offlineKeyword.isNotBlank()) {
            sb.append("  offline_when:\n")
            sb.append("    contains: ").append(q(spec.offlineKeyword)).append('\n')
        }

        sb.append("login:\n")
        sb.append("  steps:\n")
        sb.append("    - name: auth\n")
        sb.append("      request: |\n")
        sb.append(block(rawRequest(spec.login, spec.usernameKey, spec.passwordKey), "        ")).append('\n')
        if (spec.successKeyword.isNotBlank()) {
            sb.append("      success_when:\n")
            sb.append("        contains: ").append(q(spec.successKeyword)).append('\n')
        }
        return sb.toString()
    }

    /** 生成安全的插件 id / 文件名（纯 ASCII，带时间戳）。 */
    fun newId(): String {
        val ts = java.text.SimpleDateFormat("MMddHHmmss", Locale.US).format(java.util.Date())
        return "har-$ts"
    }
}
