package com.luminaauth.ui

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 校园网认证会话抓取（内存环形保存，只有用户同意并选择保存位置时才会写出为 HAR 文件）。
 * 写入的文件用于用户手动附加到 GitHub Issue，便于排查插件生成/识别失败。
 */
internal object SessionCapture {
    private const val MAX_ENTRIES = 40
    private const val MAX_BODY_CHARS = 16 * 1024

    private data class Entry(
        val startedAt: String,
        val method: String,
        val url: String,
        val requestHeaders: List<Pair<String, String>>,
        val requestBody: String,
        val status: Int,
        val contentType: String,
        val responseBody: String,
        val error: String,
    )

    private val entries = Collections.synchronizedList(ArrayList<Entry>())
    @Volatile
    private var summary: String = ""
    private val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    fun reset(summary: String) {
        entries.clear()
        this.summary = summary
    }

    fun appendSummary(line: String) {
        if (line.isBlank()) return
        summary = if (summary.isBlank()) line else summary + "\n" + line
    }

    fun hasEntries(): Boolean = entries.isNotEmpty()

    private fun mask(value: String, secrets: List<String>): String {
        var out = value
        for (secret in secrets) {
            if (secret.isBlank()) continue
            out = out.replace(secret, "***")
            val encoded = runCatching { URLEncoder.encode(secret, "UTF-8") }.getOrNull().orEmpty()
            if (encoded.isNotBlank() && encoded != secret) out = out.replace(encoded, "***")
        }
        // 兜底：把常见密码字段（password/passwd/pwd/Passwd 等）的值替换为 ***
        out = out.replace(Regex("(?i)((?:^|[?&{\"\\s])(?:pass(?:word|wd)?|pwd|Passwd)=)([^&\\s\"]+)"), "$1***")
        out = out.replace(Regex("(?i)(\"(?:pass(?:word|wd)?|pwd|Passwd)\"\\s*:\\s*\")([^\"]+)(\")"), "$1***$3")
        return out
    }

    private fun clip(text: String): String =
        if (text.length > MAX_BODY_CHARS) text.substring(0, MAX_BODY_CHARS) + "\n…(truncated)" else text

    fun record(
        method: String,
        url: String,
        requestHeaders: List<Pair<String, String>>,
        requestBody: String,
        status: Int,
        contentType: String,
        responseBody: String,
        error: String = "",
        secrets: List<String> = emptyList(),
    ) {
        val item = Entry(
            startedAt = iso.format(Date()),
            method = method.ifBlank { "GET" },
            url = mask(url, secrets),
            requestHeaders = requestHeaders.map { (k, v) -> k to mask(v, secrets) },
            requestBody = clip(mask(requestBody, secrets)),
            status = status,
            contentType = contentType.orEmpty(),
            responseBody = clip(mask(responseBody.orEmpty(), secrets)),
            error = error,
        )
        synchronized(entries) {
            if (entries.size >= MAX_ENTRIES) entries.removeAt(0)
            entries.add(item)
        }
    }

    /** 导出为 HAR 1.2 JSON，可直接作为文本文件附加到 GitHub Issue。 */
    fun toHar(): String {
        val root = JSONObject()
        val log = JSONObject()
        log.put("version", "1.2")
        log.put(
            "creator",
            JSONObject().put("name", "LuminaAuth").put("version", com.luminaauth.BuildConfig.VERSION_NAME),
        )
        log.put("comment", summary)
        val arr = JSONArray()
        val snapshot = synchronized(entries) { entries.toList() }
        for (e in snapshot) {
            val entry = JSONObject()
            entry.put("startedDateTime", e.startedAt)
            entry.put("time", 0)
            val req = JSONObject()
            req.put("method", e.method)
            req.put("url", e.url)
            req.put("httpVersion", "HTTP/1.1")
            val reqHeaders = JSONArray()
            for ((k, v) in e.requestHeaders) {
                reqHeaders.put(JSONObject().put("name", k).put("value", v))
            }
            reqHeaders.put(JSONObject().put("name", "User-Agent").put("value", "LuminaAuth-SessionCapture"))
            req.put("headers", reqHeaders)
            req.put("queryString", JSONArray())
            req.put("headersSize", -1)
            req.put("bodySize", e.requestBody.length)
            if (e.requestBody.isNotEmpty()) {
                req.put(
                    "postData",
                    JSONObject()
                        .put("mimeType", "application/x-www-form-urlencoded")
                        .put("text", e.requestBody),
                )
            }
            entry.put("request", req)
            val resp = JSONObject()
            resp.put("status", e.status)
            resp.put("statusText", "")
            resp.put("httpVersion", "HTTP/1.1")
            resp.put("headers", JSONArray())
            resp.put("content", JSONObject()
                .put("size", e.responseBody.length)
                .put("mimeType", e.contentType)
                .put("text", e.responseBody))
            resp.put("redirectURL", "")
            resp.put("headersSize", -1)
            resp.put("bodySize", e.responseBody.length)
            entry.put("response", resp)
            entry.put("cache", JSONObject())
            val timings = JSONObject()
                .put("send", 0).put("wait", 0).put("receive", 0)
            entry.put("timings", timings)
            if (e.error.isNotBlank()) entry.put("comment", e.error)
            arr.put(entry)
        }
        log.put("entries", arr)
        root.put("log", log)
        return root.toString(2)
    }
}