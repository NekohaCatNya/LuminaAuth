package com.luminaauth.plugin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import com.luminaauth.NetworkChannel
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * HTTPS 原生回退层。
 *
 * C++ socket HTTP 引擎只负责明文 HTTP；HTTPS 在这里走 Android 的
 * HttpsURLConnection（系统 TLS 栈、证书校验、代理和网络策略都由系统处理）。
 * C++ 通过 JNI 同步调用 [request]，返回格式：
 *
 *   OK\n<httpCode>\n<body>
 *   ERR\n<message>
 *
 * 先按系统默认证书校验请求；如果校园网关使用自签证书导致握手失败，
 * 再仅对本次请求降级为“信任该网关证书”。这不是给公网 API 用的。
 */
object HttpsTransport {
    private const val MAX_BODY_BYTES = 512 * 1024
    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/153.0.0.0 Mobile Safari/537.36"

    @JvmStatic
    fun request(
        method: String,
        url: String,
        body: String?,
        referer: String?,
        headers: String?,
        timeoutMs: Int,
    ): String {
        val timeout = if (timeoutMs > 0) timeoutMs else 8000
        return try {
            execute(method, url, body, referer, headers, timeout, insecure = false)
        } catch (t: Throwable) {
            if (isTlsTrustFailure(t)) {
                try {
                    execute(method, url, body, referer, headers, timeout, insecure = true)
                } catch (t2: Throwable) {
                    errorText(t2)
                }
            } else {
                errorText(t)
            }
        }
    }

    private fun execute(
        method: String,
        url: String,
        body: String?,
        referer: String?,
        headers: String?,
        timeoutMs: Int,
        insecure: Boolean,
    ): String {
        val parsed = URL(url)
        if (!parsed.protocol.equals("https", ignoreCase = true)) {
            return "ERR\nnot_https_url"
        }
        // 优先走 NetworkChannel 当前选中的网络；仅依赖 bindProcessToNetwork
        // 在 bind_process=false 或绑定失败时会回落到系统默认网络，可能走错网卡。
        val connection = (runCatching {
            NetworkChannel.boundNetwork?.openConnection(parsed)
        }.getOrNull() ?: parsed.openConnection()) as? HttpsURLConnection
            ?: return "ERR\nnot_https_url"
        try {
            if (insecure) {
                connection.sslSocketFactory = insecureFactory()
                connection.hostnameVerifier = HostnameVerifier { _, _ -> true }
            }
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.requestMethod = method.uppercase()
            if (!referer.isNullOrBlank()) {
                connection.setRequestProperty("Referer", referer)
            }
            val applied = applyHeaders(connection, headers)
            // 由本层统一读取原始字节并自己解压，避免系统自动 gzip 后
            // 与 C++ 侧的匹配逻辑重复/冲突。
            connection.setRequestProperty("Accept-Encoding", "identity")
            // 不依赖 getRequestProperty：部分 ROM 会在这里返回系统默认 UA，
            // 导致抓包里明确的浏览器 UA 被忽略。
            if ("user-agent" !in applied) {
                connection.setRequestProperty("User-Agent", DEFAULT_USER_AGENT)
            }
            if ("accept" !in applied) {
                connection.setRequestProperty("Accept", "*/*")
            }

            if (connection.requestMethod == "POST") {
                connection.doOutput = true
                if (connection.getRequestProperty("Content-Type").isNullOrBlank()) {
                    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                }
                val bytes = body.orEmpty().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }

            val code = connection.responseCode
            val raw = readLimited(
                if (code >= 400) connection.errorStream else connection.inputStream
            )
            val decoded = decodeContent(raw, connection.contentEncoding)
            val text = decoded.toString(Charsets.UTF_8)
            return "OK\n$code\n$text"
        } finally {
            connection.disconnect()
        }
    }

    private fun applyHeaders(connection: HttpsURLConnection, block: String?): Set<String> {
        val applied = HashSet<String>()
        if (block.isNullOrBlank()) return applied
        for (rawLine in block.lineSequence()) {
            val line = rawLine.trimEnd('\r', '\n')
            if (line.isBlank()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            if (name.isEmpty() || value.isEmpty()) continue
            // HTTP/2 伪头（:authority 等）不是合法 HTTP/1.1 头，设置会抛异常。
            if (name.startsWith(":")) continue
            // 这些由 HttpURLConnection 自己管理，显式设置会抛异常或被忽略。
            if (name.equals("Host", true) ||
                name.equals("Content-Length", true) ||
                name.equals("Connection", true) ||
                name.equals("Transfer-Encoding", true)
            ) continue
            connection.setRequestProperty(name, value)
            applied.add(name.lowercase())
        }
        return applied
    }

    private fun readLimited(input: InputStream?): ByteArray {
        if (input == null) return ByteArray(0)
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_BODY_BYTES) {
                    out.write(buf, 0, n - (total - MAX_BODY_BYTES))
                    break
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun decodeContent(raw: ByteArray, encoding: String?): ByteArray {
        if (raw.isEmpty()) return raw
        return try {
            when (encoding?.lowercase()) {
                "gzip", "x-gzip" -> GZIPInputStream(ByteArrayInputStream(raw)).use { readLimited(it) }
                "deflate" -> InflaterInputStream(ByteArrayInputStream(raw)).use { readLimited(it) }
                else -> raw
            }
        } catch (_: Throwable) {
            raw
        }
    }

    private fun errorText(t: Throwable): String {
        val msg = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
        return "ERR\n$msg"
    }

    private fun isTlsTrustFailure(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            // 只对握手/证书类失败降级重试；读超时等 SSLException 不能重放，
            // 否则一次 POST 登录可能被发出两次。
            if (cur is SSLHandshakeException ||
                cur is SSLPeerUnverifiedException ||
                cur is CertificateException
            ) return true
            cur = cur.cause
        }
        return false
    }

    private fun insecureFactory(): javax.net.ssl.SSLSocketFactory {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        })
        val context = SSLContext.getInstance("TLS")
        context.init(null, trustAll, SecureRandom())
        return context.socketFactory
    }
}
