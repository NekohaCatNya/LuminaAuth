package com.luminaauth.ui

import android.content.Context
import android.net.wifi.WifiManager
import com.luminaauth.LoginService
import com.luminaauth.NativeBridge
import com.luminaauth.PrefUtils
import com.luminaauth.RootUtils
import com.luminaauth.ShizukuUtils
import com.luminaauth.plugin.IspDef
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Locale

/**
 * 一键解析后的“登录行为校验”：
 *  1. 用 12 位随机账号密码提交一次，确认失败页/错误提示（只试一次，避免连续失败触发锁定）；
 *  2. 门户一旦出现验证码、锁定、频繁尝试等提示，立即停止，不再提交正确密码；
 *  3. 用用户填写的真实账号密码提交一次，并用独立探测请求确认是否真的在线；
 *  4. 从登录响应和登录后页面里补全成功关键字、运营商映射。
 *
 * 密码只在本函数的局部变量和 HTTP 请求体里存在，不写日志、不落盘。
 */
internal object PortalLoginValidator {

    data class Result(
        val wrongTried: Boolean = false,
        val wrongRejected: Boolean = false,
        val wrongMessage: String = "",
        val loginSuccess: Boolean = false,
        val loginMessage: String = "",
        val onlineAfterLogin: Boolean = false,
        val successKeyword: String = "",
        val isps: List<IspDef> = emptyList(),
        val notes: List<String> = emptyList(),
        val fatal: String = "",
    )

    private data class Resp(val code: Int, val body: String, val error: String)

    private val random = SecureRandom()
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private val skipHeaders = setOf(
        "host", "content-length", "connection", "proxy-connection",
        "keep-alive", "transfer-encoding", "upgrade", "http2-settings",
        "te", "trailer", "accept-encoding",
    )
    private val lockWords = listOf(
        "验证码", "captcha", "锁定", "冻结", "频繁", "稍后再试",
        "too many", "locked", "temporarily",
    )
    private val failWords = listOf(
        "\"result\":0", "\"result\": 0", "密码错误", "密码不正确", "用户名或密码",
        "认证失败", "登录失败", "login failed", "invalid password", "auth failed",
    )
    private val successWords = listOf(
        "\"result\":1", "\"result\": 1", "\"success\":true", "\"success\": true",
        "\"online\":true", "\"online\": true", "认证成功", "登录成功", "已经在线",
    )

    fun validate(
        context: Context,
        discovery: PortalAutoDetector.Discovery,
        username: String,
        password: String,
        isp: String?,
        ispInUsername: Boolean = false,
    ): Result {
        if (username.isBlank() || password.isBlank()) {
            return Result(fatal = "用户名或密码为空")
        }
        val login = discovery.analysis.loginCandidates.firstOrNull()?.request
            ?: return Result(fatal = "没有解析到登录请求")
        val userKey = HarPluginGenerator.bestUsernameKey(login).orEmpty()
        val passKey = HarPluginGenerator.bestPasswordKey(login).orEmpty()
        if (userKey.isBlank() || passKey.isBlank()) {
            return Result(fatal = "登录请求里没有识别出账号/密码字段")
        }
        // 已经在线时不要再发随机凭据：既可能把现有会话踢掉，也无法验证登录流程。
        if (checkOnline(context, discovery, isp)) {
            return Result(
                loginSuccess = true,
                loginMessage = "校验前已在线，跳过登录提交",
                onlineAfterLogin = true,
                isps = discovery.isps,
                notes = listOf("当前网络已经在线，未提交任何账号密码"),
            )
        }

        val randomUser = random12()
        val randomPass = random12()
        val wrong = send(context, login, userKey, passKey, randomUser, randomPass, isp, ispInUsername)
        if (wrong.error.isNotBlank()) {
            return Result(
                wrongTried = true,
                notes = listOf("随机凭据请求失败：${wrong.error}"),
                loginMessage = "登录校验未完成",
            )
        }
        val wrongRejected = wrong.code !in 200..399 || isFailure(wrong.body)
        val wrongMessage = failureMessage(wrong.body, randomUser, randomPass)
        if (containsAny(wrong.body, lockWords)) {
            return Result(
                wrongTried = true,
                wrongRejected = wrongRejected,
                wrongMessage = wrongMessage,
                fatal = "门户提示验证码/锁定/频繁尝试，已停止，未提交正确密码",
                notes = listOf("随机凭据触发保护提示：$wrongMessage"),
            )
        }
        if (isSuccess(wrong.body, wrong.code)) {
            return Result(
                wrongTried = true,
                wrongRejected = false,
                wrongMessage = wrongMessage,
                fatal = "随机测试账号意外登录成功，已停止校验；请检查门户状态",
                notes = listOf("随机凭据被门户接受，未继续提交正确密码"),
            )
        }

        var correct = send(context, login, userKey, passKey, username, password, isp, ispInUsername)
        val retried = correct.error.contains("timeout", true)
        if (retried) {
            Thread.sleep(650)
            correct = send(context, login, userKey, passKey, username, password, isp, ispInUsername)
        }
        if (correct.error.isNotBlank()) {
            return Result(
                wrongTried = true,
                wrongRejected = wrongRejected,
                wrongMessage = wrongMessage,
                notes = listOf("正确账号请求失败：${correct.error}"),
                loginMessage = "登录校验未完成",
            )
        }

        val online = checkOnline(context, discovery, isp)
        val directSuccess = isSuccess(correct.body, correct.code)
        val loginSuccess = directSuccess || online
        val loginMessage = successMessage(correct.body, username, password)
            .ifBlank { if (online) "登录后探测已在线" else "门户返回未确认成功" }
        val postText = correct.body + "\n" + (if (online) "online" else "")
        val detected = PortalAutoDetector.detectIsps(discovery.ssid, postText, login)
        val merged = if (detected.isps.isNotEmpty()) detected.isps else discovery.isps
        val notes = ArrayList<String>()
        if (retried) notes += "正确账号首次请求超时，已自动重试一次"
        if (wrongRejected) {
            notes += "随机凭据被拒" + if (wrongMessage.isNotBlank()) "：$wrongMessage" else ""
        } else {
            notes += "随机凭据响应不明确，已继续用正确账号校验"
        }
        if (loginSuccess) {
            notes += "正确账号登录成功" + if (online) "，独立探测确认在线" else ""
        } else {
            notes += "正确账号未确认登录成功" + if (loginMessage.isNotBlank()) "：$loginMessage" else ""
        }
        if (detected.isps.isNotEmpty()) {
            notes += "登录响应识别到运营商：${detected.isps.joinToString("/") { it.label }}"
        }
        return Result(
            wrongTried = true,
            wrongRejected = wrongRejected,
            wrongMessage = wrongMessage,
            loginSuccess = loginSuccess,
            loginMessage = loginMessage,
            onlineAfterLogin = online,
            successKeyword = if (loginSuccess) successKeyword(correct.body) else "",
            isps = merged,
            notes = notes,
        )
    }

    private fun checkOnline(
        context: Context,
        discovery: PortalAutoDetector.Discovery,
        isp: String?,
    ): Boolean {
        val check = discovery.analysis.checkCandidates.firstOrNull()?.request ?: return false
        val r = send(context, check, "", "", "", "", isp)
        if (r.error.isNotBlank()) return false
        if (r.code == 204 || r.code in check.onlineStatus) return true
        val bodyLower = r.body.lowercase(Locale.ROOT)
        return check.onlineKeyword.isNotBlank() &&
            bodyLower.contains(check.onlineKeyword.lowercase(Locale.ROOT))
    }

    private fun send(
        context: Context,
        req: HarPluginGenerator.HarRequest,
        userKey: String,
        passKey: String,
        username: String,
        password: String,
        isp: String?,
        ispInUsername: Boolean = false,
    ): Resp {
        val scheme = req.scheme.ifBlank { "http" }
        val authority = req.authority.ifBlank {
            if (req.port == if (scheme == "https") 443 else 80) req.host
            else "${req.host}:${req.port}"
        }
        val path = req.path.ifBlank { "/" }
        val ip = LoginService.getLocalIPv4(context).orEmpty()
        val mac = currentMac(context)
        val rand = (1000..9999).random().toString()
        val ispValue = isp?.removePrefix("@")?.trim().orEmpty()

        fun expand(value: String): String = value
            .replace("\${username}", username)
            .replace("\${password}", password)
            .replace("\${ip}", ip)
            .replace("\${mac}", mac)
            .replace("\${rand}", rand)
            .replace("\${isp}", ispValue)

        fun pairValue(pair: HarPluginGenerator.RawPair): String {
            if (pair.key.equals(userKey, true)) return accountValue(pair.value, username, ispValue, ispInUsername)
            if (pair.key.equals(passKey, true)) return password
            return expand(pair.value)
        }

        fun replaceJson(value: Any?): Any? = when (value) {
            is JSONObject -> JSONObject().apply {
                value.keys().forEach { key ->
                    val item = value.opt(key)
                    when {
                        key.equals(userKey, true) ->
                            put(key, accountValue(item?.toString().orEmpty(), username, ispValue, ispInUsername))
                        key.equals(passKey, true) -> put(key, password)
                        else -> put(key, replaceJson(item))
                    }
                }
            }
            is JSONArray -> JSONArray().apply {
                for (i in 0 until value.length()) put(replaceJson(value.opt(i)))
            }
            is String -> expand(value)
            else -> value
        }

        val query = req.query.joinToString("&") { pair ->
            val key = pair.keyRaw.ifBlank { pair.key }
            "$key=${encode(pairValue(pair))}"
        }
        val url = buildString {
            append(scheme).append("://").append(authority).append(expand(path))
            if (query.isNotEmpty()) append('?').append(query)
        }

        val body = when (req.bodyKind) {
            HarPluginGenerator.BodyKind.FORM -> req.formBody.joinToString("&") { pair ->
                val key = pair.keyRaw.ifBlank { pair.key }
                "$key=${encode(pairValue(pair))}"
            }
            HarPluginGenerator.BodyKind.JSON ->
                req.jsonBody?.let { replaceJson(it)?.toString().orEmpty() }.orEmpty()
            HarPluginGenerator.BodyKind.RAW -> expand(req.rawBody.orEmpty())
            HarPluginGenerator.BodyKind.NONE -> ""
        }

        val headerLines = ArrayList<String>()
        var hasContentType = false
        req.headers.forEach { (name, value) ->
            if (name.isBlank() || name.startsWith(":")) return@forEach
            if (name.lowercase(Locale.ROOT) in skipHeaders) return@forEach
            if (name.equals("Content-Type", true)) hasContentType = true
            headerLines += "$name: ${expand(value).replace("\r", "").replace("\n", "")}"
        }
        if (req.method.equals("POST", true) && !hasContentType) {
            when (req.bodyKind) {
                HarPluginGenerator.BodyKind.FORM ->
                    headerLines += "Content-Type: application/x-www-form-urlencoded"
                HarPluginGenerator.BodyKind.JSON ->
                    headerLines += "Content-Type: application/json"
                else -> Unit
            }
        }
        headerLines += "Accept-Encoding: identity"

        val secrets = buildList { if (password.isNotBlank()) add(password) }
        val captureContentType = headerLines
            .firstOrNull { it.startsWith("Content-Type", true) }
            ?.substringAfter(":")?.trim().orEmpty()
        val raw = runCatching {
            NativeBridge.nativeHttpRequest(
                req.method.ifBlank { "GET" },
                url,
                body.takeIf { req.method.equals("POST", true) && it.isNotEmpty() },
                null,
                headerLines.joinToString("\n"),
                8000,
            )
        }.getOrElse {
            val err = it.message ?: it.javaClass.simpleName
            SessionCapture.record(
                method = req.method.ifBlank { "GET" },
                url = url,
                requestHeaders = listOf("Content-Type" to captureContentType),
                requestBody = body,
                status = 0,
                contentType = "",
                responseBody = "",
                error = err,
                secrets = secrets,
            )
            return Resp(0, "", err)
        }
        val recordObj = runCatching { JSONObject(raw) }.getOrNull()
        SessionCapture.record(
            method = req.method.ifBlank { "GET" },
            url = url,
            requestHeaders = listOf("Content-Type" to captureContentType),
            requestBody = body,
            status = recordObj?.optInt("code", 0) ?: 0,
            contentType = recordObj?.optString("contentType", "").orEmpty(),
            responseBody = recordObj?.optString("body", "").orEmpty(),
            secrets = secrets,
        )
        val obj = runCatching { JSONObject(raw) }.getOrElse {
            return Resp(0, "", "登录响应不是有效 JSON")
        }
        return Resp(
            code = obj.optInt("code", 0),
            body = obj.optString("body", "").take(512 * 1024),
            error = obj.optString("error", ""),
        )
    }

    private fun currentMac(context: Context): String {
        fun normalize(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val hex = raw.lowercase(Locale.ROOT).replace(":", "").replace("-", "").trim()
            if (hex.length != 12 || hex.all { it == '0' }) return null
            if (!hex.all { it in "0123456789abcdef" }) return null
            return hex
        }
        if (PrefUtils.isEnhancedModeEnabled(context)) {
            runCatching {
                if (RootUtils.isRootAvailable()) {
                    normalize(RootUtils.exec("cat /sys/class/net/wlan0/address")
                        ?.lineSequence()?.firstOrNull())?.let { return it }
                }
            }
            runCatching {
                if (ShizukuUtils.isReady()) {
                    normalize(ShizukuUtils.exec("cat /sys/class/net/wlan0/address")
                        ?.lineSequence()?.firstOrNull())?.let { return it }
                }
            }
        }
        val raw = runCatching {
            (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.connectionInfo?.macAddress
        }.getOrNull()
        return normalize(raw) ?: "000000000000"
    }

    private val knownSuffixes = setOf(
        "telecom", "mobile", "unicom", "cmcc", "ctcc", "cucc",
        "dx", "lt", "yd", "edu", "cernet", "after", "before", "staff", "student",
    )

    /** 与 C++ usernameTemplate 对齐：保留 ,1, 前缀和账号原有 @运营商后缀。 */
    private fun accountValue(
        template: String,
        username: String,
        isp: String,
        forceIsp: Boolean,
    ): String {
        val prefix = runCatching {
            val parts = template.split(',')
            if (parts.size >= 2 && parts.last().length >= 2 &&
                parts.dropLast(1).all { it.length <= 3 }
            ) {
                template.substring(0, template.lastIndexOf(',') + 1)
            } else ""
        }.getOrDefault("")
        val at = template.lastIndexOf('@')
        val suffix = if (at >= 0 && at < template.lastIndex) {
            val raw = template.substring(at + 1).trim().lowercase(Locale.ROOT)
            when {
                raw == "\${isp}" || raw in knownSuffixes ->
                    if (isp.isNotBlank()) "@$isp" else template.substring(at)
                else -> template.substring(at)
            }
        } else if (forceIsp && isp.isNotBlank()) {
            "@$isp"
        } else ""
        val cleanUser = if (suffix.isNotEmpty() && username.contains('@')) {
            username.substringBefore('@')
        } else username
        return prefix + cleanUser + suffix
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun random12(): String = buildString(12) {
        repeat(12) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    private fun decode(value: String): String = runCatching {
        URLDecoder.decode(value, "UTF-8")
    }.getOrDefault(value)

    private fun isSuccess(body: String, code: Int): Boolean =
        code in 200..399 && containsAny(body, successWords)

    private fun isFailure(body: String): Boolean = containsAny(body, failWords)

    private fun containsAny(body: String, words: List<String>): Boolean {
        if (body.isBlank()) return false
        val lower = body.lowercase(Locale.ROOT)
        return words.any { lower.contains(it.lowercase(Locale.ROOT)) }
    }

    private fun successKeyword(body: String): String {
        if (body.contains("\"result\":1") || body.contains("\"result\": 1")) return "\"result\":1"
        for (word in listOf("认证成功", "登录成功", "已经在线", "welcome")) {
            if (body.contains(word, true)) return word
        }
        return ""
    }

    private fun failureMessage(body: String, username: String, password: String): String {
        val msg = jsonMessage(body)
            ?: body.replace(Regex("(?is)<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(180)
        return redact(msg, username, password)
    }

    private fun successMessage(body: String, username: String, password: String): String {
        val msg = jsonMessage(body)
            ?: body.replace(Regex("(?is)<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(180)
        return redact(msg, username, password)
    }

    private fun jsonMessage(body: String): String? {
        val m = Regex("(?is)\"(?:msg|message|error|info)\"\\s*:\\s*\"([^\"]*)\"").find(body)
            ?: return null
        return decode(m.groupValues[1]).replace(Regex("\\s+"), " ").trim().take(180)
    }

    private fun redact(text: String, username: String, password: String): String {
        var out = text
        if (username.isNotBlank()) {
            out = out.replace(username, "***")
            out = out.replace(encode(username), "***")
        }
        if (password.isNotBlank()) {
            out = out.replace(password, "***")
            out = out.replace(encode(password), "***")
        }
        return out.take(180)
    }
}
