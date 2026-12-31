package com.luminaauth.ui

import android.content.Context
import android.net.wifi.WifiManager
import com.luminaauth.NetworkChannel
import com.luminaauth.PrefUtils
import com.luminaauth.plugin.AuthMethod
import com.luminaauth.plugin.IspDef
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 一键探测校园网门户：不抓包，只从当前 WiFi 发探测请求，找 302/门户页，
 * 再解析登录表单或已知厂商入口，生成与 HAR 生成器相同的数据模型。
 *
 * 这里只负责“发现 + 解析”；真正的插件 YAML 仍由 har_generator.cpp 生成。
 * 发现阶段只做 GET；登录校验由 PortalLoginValidator 单独执行，不会把密码写进探测日志。
 */
internal object PortalAutoDetector {

    private const val MAX_BYTES = 768 * 1024
    private const val UA =
        "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/153.0.0.0 Mobile Safari/537.36"

    data class Discovery(
        val analysis: HarPluginGenerator.Analysis,
        val ssid: String,
        val portalUrl: String,
        val loginUrl: String,
        val method: String,
        val probeUrl: String,
        val onlineStatus: List<Int>,
        val offlineStatus: List<Int>,
        val notes: List<String> = emptyList(),
        /** 从 SSID / 门户页 / 账号 @后缀 推断出的运营商；为空表示不声明 isps。 */
        val isps: List<IspDef> = emptyList(),
        /** 账号模板是否已经带 @运营商 后缀（如 user_account=,1,${username}@${isp}）。 */
        val ispInUsername: Boolean = false,
        /** 运营商识别来源：SSID / 门户页 / 账号后缀。 */
        val ispSource: String = "",
        /** 生成器启发式给出的认证方式优先级建议（auth.order / manual_required / 不支持标记）。 */
        val authHint: HarPluginGenerator.AuthHint? = null,
    )

    private data class Fetch(
        val url: String,
        val code: Int,
        val body: String,
        val contentType: String,
        val location: String,
    )

    private data class Form(
        val action: String,
        val method: String,
        val inputs: List<RawInput>,
        val pageUrl: String,
    )

    private data class RawInput(
        /** 表单字段 name；没有 name 时回退 id（仅用于选择器/打分，不参与 HTTP 表单编码）。 */
        val name: String,
        val value: String,
        val type: String,
        val hasName: Boolean = true,
        val id: String = "",
    )

    private data class IframeLogin(
        val selector: String,
        val url: String,
        val html: String,
        val form: Form,
    )

    private data class Probe(
        val fetch: Fetch,
        val page: Fetch? = null,
    )

    class DiscoveryException(message: String) : Exception(message)

    // ---------------------------------------------------------------------
    // 入口
    // ---------------------------------------------------------------------

    fun discover(context: Context): Discovery {
        ensureWifi()
        val ssid = currentSsid(context)
        if (ssid.isBlank()) {
            throw DiscoveryException("读不到当前 WiFi 名称：请确认已连接校园 WiFi，并授予定位权限")
        }
        val probes = probeUrls(context)
        var lastError: String? = null
        var firstProbe: Fetch? = null
        var portalPage: Fetch? = null

        for (url in probes) {
            val f = runCatching { get(url, 4500, followRedirects = false) }.getOrElse {
                lastError = it.message ?: it.javaClass.simpleName
                continue
            }
            if (firstProbe == null && f.code in 200..399) firstProbe = f
            if (f.code in 300..399 && f.location.isNotBlank()) {
                val target = resolve(url, f.location)
                val page = runCatching { getFollowing(target, 4500) }.getOrNull()
                if (page != null && (looksLikePortal(page.body, page.contentType) || parseForms(page.body, page.url).any { it.hasPassword() })) {
                    portalPage = page
                    break
                }
                lastError = "门户跳转页没有解析到登录表单"
            } else if (f.code == 200) {
                if (looksLikePortal(f.body, f.contentType) || parseForms(f.body, f.url).any { it.hasPassword() }) {
                    portalPage = f
                    break
                }
                // 有些门户先给一个只含 meta refresh / JS location 的壳页。
                htmlRedirect(f.body, f.url)?.let { nextUrl ->
                    runCatching { getFollowing(nextUrl, 4500) }.getOrNull()?.let { next ->
                        if (next.code == 200 &&
                            (looksLikePortal(next.body, next.contentType) ||
                                parseForms(next.body, next.url).any { it.hasPassword() })
                        ) {
                            portalPage = next
                        }
                    }
                }
                if (portalPage != null) break
                lastError = "200 页面里没有识别到登录表单"
            } else if (f.code == 204) {
                // 已在线，继续试网关页；若所有探测都 204，最后会提示先注销。
                lastError = "当前探测请求返回 204，可能已经在线"
            }
        }

        // 探测域名都被 DNS/网络策略挡掉时，退到网关首页再试一次。
        if (portalPage == null) {
            gatewayUrl(context)?.let { gw ->
                runCatching { getFollowing(gw, 4000) }.getOrNull()?.let { page ->
                    // 网关首页可能是路由器管理页；只有出现密码表单或明确的校园门户特征才认。
                    val campus = parseForms(page.body, page.url).any { it.hasPassword() } ||
                        listOf("eportal", "portal", "校园网", "认证", "drcom", "srun", "深澜")
                            .any { page.body.contains(it, true) }
                    if (page.code == 200 && campus) {
                        portalPage = page
                    }
                }
            }
        }

        val probe = firstProbe
        if (portalPage == null) {
            val why = lastError ?: "没有拿到门户页面"
            throw DiscoveryException("没有自动识别到校园网登录页：$why。请先注销/断开校园网认证，或展开「手动填写登录地址」粘贴登录页面地址")
        }
        return fromPage(
            context = context,
            ssid = ssid,
            page = portalPage,
            probe = probe,
            manual = false,
        )
    }

    /**
     * 手动地址：可以是登录页面地址，也可以是带 ${username}/${password} 的完整 GET 登录接口。
     * 页面地址会自动解析表单；接口地址按 query 参数直接建请求。
     */
    fun fromManualUrl(context: Context, input: String): Discovery {
        ensureWifi()
        val raw = input.trim()
        if (raw.isBlank()) throw DiscoveryException("请先填写登录地址")
        val url = normalizeUrl(raw)
        val ssid = currentSsid(context).ifBlank {
            PrefUtils.getSsidArray(context).firstOrNull()?.trim().orEmpty()
        }

        // 已经是完整接口：query/build 里带占位符，直接建登录请求，不再要求 HTML 表单。
        val directUrl = url
            .replace("\${username}", "%24%7Busername%7D")
            .replace("\${password}", "%24%7Bpassword%7D")
            .replace("\${ip}", "%24%7Bip%7D")
            .replace("\${mac}", "%24%7Bmac%7D")
        val direct = runCatching { buildDirectRequest(directUrl, url) }.getOrNull()
        if (direct != null && direct.bestUsernameKey.isNotBlank() && direct.bestPasswordKey.isNotBlank()) {
            val probe = bestProbe(context) ?: fallbackProbe(context)
            val isp = detectIsps(ssid, url, direct)
            return makeDiscovery(
                ssid, direct, probe, url, listOf("手动接口地址"), manual = true,
                isps = isp.isps, ispInUsername = isp.inUsername, ispSource = isp.source,
                authHintOverride = HarPluginGenerator.AuthHint(
                    order = listOf(AuthMethod.HTTP),
                    note = "手动填写的登录接口：仅 HTTP，不生成 WebView 兜底",
                ),
            )
        }

        // 不要在“看起来像登录接口但字段没识别出来”的 URL 上直接 GET，避免把密码带过去。
        if (Regex("""(?i)[?&](password|passwd|pwd|user_password|user_pwd)=[^&]+""").containsMatchIn(url)) {
            throw DiscoveryException("这条地址带密码参数，但没有识别出账号/密码字段；请检查参数名，或改成登录页面地址")
        }
        val page = runCatching { getFollowing(url, 5000) }.getOrElse {
            throw DiscoveryException("打不开这个地址：${it.message ?: it.javaClass.simpleName}")
        }
        if (page.code !in 200..399 || page.body.isBlank()) {
            throw DiscoveryException("地址返回 HTTP ${page.code}，没有可解析的页面")
        }
        val probe = bestProbe(context)
        return fromPage(context, ssid, page, probe, manual = true)
    }

    // ---------------------------------------------------------------------
    // 页面 -> 请求
    // ---------------------------------------------------------------------

    private fun fromPage(
        context: Context,
        ssid: String,
        page: Fetch,
        probe: Fetch?,
        manual: Boolean,
    ): Discovery {
        var currentPage = page
        var forms = parseForms(currentPage.body, currentPage.url)
        // 有些门户先返回一个只有 JS/meta 跳转的壳页，再进真正的登录页。
        if (forms.none { it.hasPassword() }) {
            htmlRedirect(currentPage.body, currentPage.url)?.let { nextUrl ->
                runCatching { getFollowing(nextUrl, 5000) }.getOrNull()?.let { next ->
                    if (next.body.isNotBlank()) {
                        currentPage = next
                        forms = parseForms(next.body, next.url)
                    }
                }
            }
        }
        var iframe: IframeLogin? = null
        var form = forms.filter { it.hasPassword() }.maxByOrNull { formScore(it) }
        if (form == null) {
            iframe = findIframeLogin(currentPage)
            if (iframe != null) form = iframe.form
        }
        val iframeHosts = iframe?.let { listOfNotNull(hostOfUrl(it.url)) }.orEmpty()
        val iframeSelector = iframe?.selector.orEmpty()
        if (form == null) {
            val vendorFound = vendorLogin(currentPage, ssid, context, probe, manual)
            if (vendorFound != null) return vendorFound
            // JS/SPA 空容器（如 Vue/React 挂载前只有 <div id="app"></div>）：
            // HTML 里根本没有 <form>，但仍可生成仅 WebView 的插件，由真实浏览器执行 JS 后填表提交。
            if (!SPA_RE.containsMatchIn(currentPage.body)) {
                throw DiscoveryException(
                    "页面里没有找到带密码框的登录表单。这个门户可能是 JS 加密登录；" +
                        "可以展开「手动填写登录地址」粘贴完整登录接口，账号密码用 \${username} / \${password} 占位"
                )
            }
            val spaLogin = buildSpaPlaceholderRequest(currentPage.url)
            if (spaLogin == null) {
                throw DiscoveryException(
                    "页面是 JS/SPA 页面，但登录页地址不是合法的 HTTP(S) 地址，无法生成 WebView 插件"
                )
            }
            val p = pickProbe(probe, context)
            val hint = buildWebviewOnlyHint(
                currentPage, null, currentPage.body, "",
                emptyList(),
                "检测到 JS/SPA 空容器：仅使用 WebView 渲染页面并提交（选择器为通用默认值，可在 YAML 中调整）",
            )
            return makeDiscovery(
                ssid, spaLogin, p, currentPage.url,
                listOf("检测到 JS/SPA 空容器，登录表单由页面脚本异步渲染"),
                manual, pageBody = currentPage.body, authHintOverride = hint,
            )
        }

        val loginForm: Form = form
        val combinedBody = if (iframe != null) currentPage.body + "\n" + iframe.html else currentPage.body
        val notes = ArrayList<String>()
        if (iframe != null) notes += "已识别 iframe 内的登录表单"

        // ePortal/DrCOM 的表单经常是 JS 提交或字段名与真实接口不一致，看到 eportal 特征时优先按厂商接口还原。
        if (loginForm.hasPassword()) {
            vendorLogin(currentPage, ssid, context, probe, manual)?.let { return it }
        }

        val request = runCatching { buildFormRequest(loginForm) }.getOrNull()
        if (request == null ||
            request.bestUsernameKey.isBlank() || request.bestPasswordKey.isBlank()
        ) {
            // 表单无法直接还原为 HTTP 请求（JS 提交、字段无 name/使用 id 等）：
            // 不再直接报错，生成仅 WebView 的占位插件交给真实页面脚本提交。
            vendorLogin(currentPage, ssid, context, probe, manual)?.let { return it }
            val placeholder = runCatching { buildSpaPlaceholderRequest(currentPage.url) }.getOrNull()
                ?: throw DiscoveryException(
                    "找到登录表单，但没法把它还原成 HTTP 请求（可能是 JS 提交或字段名太特殊）；" +
                        "请展开「手动填写登录地址」粘贴完整登录接口"
                )
            val p = pickProbe(probe, context)
            val hint = buildWebviewOnlyHint(
                currentPage, loginForm, combinedBody, iframeSelector, iframeHosts,
                "登录表单无法直接还原为 HTTP 请求（可能是 JS 提交/字段无 name）：仅使用 WebView 渲染并提交",
            )
            return makeDiscovery(
                ssid, placeholder, p, currentPage.url,
                notes + "表单无法直接还原为 HTTP 请求，已生成仅 WebView 插件",
                manual, pageBody = currentPage.body, form = loginForm,
                authHintOverride = hint, iframeSelector = iframeSelector,
                extraBody = iframe?.html.orEmpty(), extraHosts = iframeHosts,
            )
        }
        notes += "已识别 ${loginForm.method} 登录表单"
        if (loginForm.action.isBlank()) notes += "表单没有 action，按当前页面提交"
        if (loginForm.inputs.any { it.type.equals("hidden", true) && it.value.isNotBlank() }) notes += "已保留隐藏参数"
        val p = pickProbe(probe, context)
        val isp = detectIsps(ssid, combinedBody, request)
        return makeDiscovery(
            ssid, request, p, currentPage.url, notes, manual,
            isps = isp.isps, ispInUsername = isp.inUsername, ispSource = isp.source,
            pageBody = currentPage.body, form = loginForm,
            iframeSelector = iframeSelector, extraBody = iframe?.html.orEmpty(), extraHosts = iframeHosts,
        )
    }

    private fun pickProbe(probe: Fetch?, context: Context): Fetch? =
        probe?.takeIf { isPublicProbe(it.url) }
            ?: bestProbe(context)
            ?: fallbackProbe(context)

    private fun hostOfUrl(url: String): String? =
        runCatching { URI(url).host }.getOrNull()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }

    private fun buildWebviewOnlyHint(
        page: Fetch,
        form: Form?,
        body: String,
        iframeSelector: String,
        extraHosts: List<String>,
        note: String,
    ): HarPluginGenerator.AuthHint {
        val baseUrl = form?.pageUrl?.takeIf { it.isNotBlank() } ?: page.url
        val actionHost = form?.action?.takeIf { it.isNotBlank() }
            ?.let { runCatching { resolve(baseUrl, it) }.getOrNull() }
            ?.let { hostOfUrl(it) }
        val hosts = (listOfNotNull(hostOfUrl(page.url), actionHost) + extraHosts)
            .distinct()
        val webview = HarPluginGenerator.WebviewGenSpec(
            loginPageUrl = page.url,
            allowedHosts = hosts,
            usernameSelector = form?.let { pickUsernameSelector(it) }.orEmpty().ifBlank { DEFAULT_USER_SELECTOR },
            passwordSelector = form?.let { pickPasswordSelector(it) }.orEmpty().ifBlank { DEFAULT_PASSWORD_SELECTOR },
            submitSelector = "button[type='submit'], input[type='submit']",
            iframeSelector = iframeSelector,
        )
        val captcha = form?.inputs?.any { isCaptchaField(it.name) } == true ||
            CAPTCHA_RE.containsMatchIn(body)
        return if (captcha) {
            HarPluginGenerator.AuthHint(
                order = listOf(AuthMethod.WEBVIEW_ACTIVITY),
                manualRequired = true,
                note = "检测到验证码/滑块：仅前台 WebView，手动完成验证",
                webview = webview,
            )
        } else {
            HarPluginGenerator.AuthHint(
                order = listOf(AuthMethod.WEBVIEW_HEADLESS, AuthMethod.WEBVIEW_ACTIVITY),
                note = note,
                webview = webview,
            )
        }
    }

    private fun findIframeLogin(page: Fetch): IframeLogin? {
        val html = page.body.take(512 * 1024)
        val re = Regex("""(?is)<iframe\b([^>]*)>""")
        var tried = 0
        for (m in re.findAll(html)) {
            if (tried >= 4) break
            val a = attrs(m.groupValues[1])
            val rawAttr = a["src"].orEmpty().ifBlank { a["data-src"].orEmpty() }.trim()
            if (rawAttr.isBlank() || rawAttr.startsWith("javascript:", true) ||
                rawAttr.startsWith("about:", true) || rawAttr.startsWith("data:", true)
            ) continue
            tried++
            val decoded = htmlDecode(rawAttr)
            val abs = runCatching { resolve(page.url, decoded) }.getOrNull() ?: continue
            val fetched = runCatching { getFollowing(abs, 5000) }.getOrNull() ?: continue
            if (fetched.body.isBlank()) continue
            val fform = parseForms(fetched.body, fetched.url)
                .filter { it.hasPassword() }
                .maxByOrNull { formScore(it) }
            val isLoginLike = Regex("""(?i)(login|auth|sso|cas|passport|oauth|signin|认证|登录)""").containsMatchIn(decoded)
            val chosen = fform ?: if (SPA_RE.containsMatchIn(fetched.body) && isLoginLike) {
                // 跨域/同源 iframe 本身也是 SPA 壳页：仍然生成 iframe WebView 方案，
                // 注入阶段会读取 iframe.src 后改为顶层加载其真实登录页。
                Form(action = "", method = "GET", inputs = emptyList(), pageUrl = fetched.url)
            } else null
            if (chosen == null) continue
            val attrName = if (a["src"].orEmpty().isNotBlank()) "src" else "data-src"
            val selector = "iframe[$attrName=${cssAttrQuote(decoded)}]"
            return IframeLogin(selector, fetched.url, fetched.body, chosen)
        }
        return null
    }

    private fun cssAttrQuote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun makeDiscovery(
        ssid: String,
        login: HarPluginGenerator.HarRequest,
        probe: Fetch?,
        portalUrl: String,
        notes: List<String>,
        manual: Boolean = false,
        isps: List<IspDef> = emptyList(),
        ispInUsername: Boolean = false,
        ispSource: String = "",
        pageBody: String = "",
        form: Form? = null,
        vendor: Boolean = false,
        authHintOverride: HarPluginGenerator.AuthHint? = null,
        iframeSelector: String = "",
        extraBody: String = "",
        extraHosts: List<String> = emptyList(),
    ): Discovery {
        if (probe == null) {
            throw DiscoveryException("没有拿到可用于在线判定的探测请求；请保持未认证状态后重试")
        }
        val check = buildCheckRequest(probe)
        val onlineStatus = listOf(204)
        // 离线时不同网关可能 200 / 302 / 307 都出现；统一收进来，避免只认探测那一次的状态码。
        val offlineStatus = (listOf(200, 301, 302, 303, 307, 308) +
            listOf(probe.code).filter { it in 100..599 && it != 204 }).distinct()
        if (onlineStatus.any { it in offlineStatus }) {
            throw DiscoveryException("探测状态码冲突，无法判断在线/离线")
        }
        val loginScored = HarPluginGenerator.ScoredRequest(login, 100, listOf(if (manual) "手动地址" else "一键探测"))
        val checkScored = HarPluginGenerator.ScoredRequest(check, 100, listOf("HTTP 状态码探测"))
        val analysis = HarPluginGenerator.Analysis(
            entries = 2,
            usable = 2,
            loginCandidates = listOf(loginScored),
            checkCandidates = listOf(checkScored),
            all = listOf(login, check),
            rawSession = false,
            origin = if (manual) "manual" else "auto",
        )
        return Discovery(
            analysis = analysis,
            ssid = ssid,
            portalUrl = portalUrl,
            loginUrl = login.url,
            method = login.method,
            probeUrl = probe.url,
            onlineStatus = onlineStatus,
            offlineStatus = offlineStatus,
            notes = notes + if (probe.code == 0) listOf("探测请求没有拿到真实响应，在线判定可能不准") else emptyList(),
            isps = isps,
            ispInUsername = ispInUsername,
            ispSource = ispSource,
            authHint = authHintOverride ?: classifyAuthHint(
                if (extraBody.isNotBlank()) pageBody + "\n" + extraBody else pageBody,
                form, login.url, portalUrl, vendor, iframeSelector, extraHosts,
            ),
        )
    }

    // ---------------------------------------------------------------------
    // 插件生成器启发式：只基于已 GET 到的页面 HTML / 表单做静态判断，不启动 WebView
    // ---------------------------------------------------------------------

    private fun classifyAuthHint(
        pageBody: String,
        form: Form?,
        loginUrl: String,
        portalUrl: String,
        vendor: Boolean,
        iframeSelector: String = "",
        extraHosts: List<String> = emptyList(),
    ): HarPluginGenerator.AuthHint {
        val host = runCatching { URI(loginUrl).host }.getOrNull().orEmpty().lowercase(Locale.ROOT)
        val pageHost = runCatching { URI(portalUrl).host }.getOrNull().orEmpty().lowercase(Locale.ROOT)
        val allowedHosts = (listOf(host, pageHost) + extraHosts).filter { it.isNotBlank() }.distinct()
        val usernameSel = form?.let { pickUsernameSelector(it) }.orEmpty().ifBlank { DEFAULT_USER_SELECTOR }
        val passwordSel = form?.let { pickPasswordSelector(it) }.orEmpty().ifBlank { DEFAULT_PASSWORD_SELECTOR }
        val webview = HarPluginGenerator.WebviewGenSpec(
            loginPageUrl = portalUrl,
            allowedHosts = allowedHosts,
            usernameSelector = usernameSel,
            passwordSelector = passwordSel,
            submitSelector = "button[type='submit'], input[type='submit']",
            iframeSelector = iframeSelector,
        )
        // 1) 验证码 / 滑块：仍先尝试已解析出的 POST/GET 请求，失败后转前台 WebView 手动完成验证
        val captcha = CAPTCHA_RE.containsMatchIn(pageBody) || form?.inputs?.any { isCaptchaField(it.name) } == true
        if (captcha) {
            val order = if (form != null) {
                listOf(AuthMethod.HTTP, AuthMethod.WEBVIEW_ACTIVITY)
            } else {
                listOf(AuthMethod.WEBVIEW_ACTIVITY)
            }
            return HarPluginGenerator.AuthHint(
                order = order,
                manualRequired = true,
                note = if (form != null) {
                    "检测到验证码/滑块：先尝试 HTTP，失败后转前台 WebView 手动完成验证"
                } else {
                    "检测到验证码/滑块：仅前台 WebView，手动完成验证"
                },
                webview = webview,
            )
        }
        // 2) 已还原的厂商接口（ePortal/DrCOM）：HTTP 端点可信，平台表单 JS 只做兜底
        if (vendor) {
            return HarPluginGenerator.AuthHint(
                order = listOf(AuthMethod.HTTP, AuthMethod.WEBVIEW_HEADLESS, AuthMethod.WEBVIEW_ACTIVITY),
                note = "已还原厂商登录接口：HTTP 优先，WebView 兜底",
                webview = webview,
            )
        }
        if (form == null) {
            // 3) 探测不到可解析表单 / 依赖外部 App：不生成 auth.order，标 unsupported
            return HarPluginGenerator.AuthHint(
                order = null,
                unsupported = true,
                note = "未探测到可自动解析的登录表单：不生成 auth.order（unsupported）",
                webview = webview,
            )
        }
        val jsToken = JS_TOKEN_RE.containsMatchIn(pageBody)
        val spa = SPA_RE.containsMatchIn(pageBody)
        val jsAction = form.action.startsWith("javascript", true) || FORM_ONSUBMIT_RE.containsMatchIn(pageBody)
        val emptyHiddenToken = form.inputs.any {
            it.type.equals("hidden", true) && it.value.isBlank() &&
                HIDDEN_TOKEN_NAME_RE.containsMatchIn(it.name)
        }
        val hasPasswordInput = form.inputs.any { it.type.equals("password", true) }
        val jsHeavy = jsToken || spa || jsAction || emptyHiddenToken || !hasPasswordInput
        // 4) 只要表单能还原成 POST/GET 请求，就统一先尝试 HTTP；依赖 JS token / 加密 / JS 提交时失败再转 WebView
        return if (jsHeavy) {
            HarPluginGenerator.AuthHint(
                order = listOf(AuthMethod.HTTP, AuthMethod.WEBVIEW_HEADLESS, AuthMethod.WEBVIEW_ACTIVITY),
                note = "登录依赖 JS 计算：先尝试 POST/GET 的 HTTP 请求，失败后转 WebView 兜底",
                webview = webview,
            )
        } else {
            HarPluginGenerator.AuthHint(
                order = listOf(AuthMethod.HTTP, AuthMethod.WEBVIEW_HEADLESS, AuthMethod.WEBVIEW_ACTIVITY),
                note = "表单可直接解析：先尝试 POST/GET 的 HTTP 请求，失败后转 WebView 兜底",
                webview = webview,
            )
        }
    }

    private fun cssNameSelector(name: String): String? {
        val n = name.trim()
        if (n.isEmpty()) return null
        val escaped = n.replace("\\", "\\\\").replace("'", "\\'")
        return "input[name='$escaped']"
    }

    private fun inputSelectorOf(input: RawInput): String? {
        if (input.hasName && input.name.isNotBlank()) return cssNameSelector(input.name)
        if (input.id.isNotBlank()) return "input[id=${cssAttrQuote(input.id)}]"
        return null
    }

    private fun pickUsernameSelector(form: Form): String {
        val skip = setOf("hidden", "password", "submit", "button", "checkbox", "radio", "file", "image", "reset")
        val candidates = form.inputs.filter {
            it.type.lowercase(Locale.ROOT) !in skip &&
                (it.hasName && it.name.isNotBlank() || it.id.isNotBlank())
        }
        val preferred = candidates.firstOrNull { USER_NAME_RE.containsMatchIn(it.name) }
            ?: candidates.firstOrNull { it.type.lowercase(Locale.ROOT) in setOf("text", "tel", "email", "number", "") }
        return preferred?.let { inputSelectorOf(it) } ?: DEFAULT_USER_SELECTOR
    }

    private fun pickPasswordSelector(form: Form): String {
        val pass = form.inputs.firstOrNull { it.type.equals("password", true) }
        return pass?.let { inputSelectorOf(it) } ?: DEFAULT_PASSWORD_SELECTOR
    }

    private fun isCaptchaField(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        return n.contains("captcha") || n.contains("verifycode") || n.contains("vcode") ||
            n.contains("checkcode") || n.contains("validatecode") || n.contains("authcode") ||
            n.contains("securitycode") || n.contains("验证码")
    }

    private const val DEFAULT_USER_SELECTOR =
        "input[autocomplete='username'], input[name*='user'], input[name*='account'], input[name*='uname'], " +
            "input[type='email'], input[type='tel'], input[type='text'], input:not([type]), " +
            "input[placeholder*='账号'], input[placeholder*='用户'], input[placeholder*='学号'], input[placeholder*='手机']"
    private const val DEFAULT_PASSWORD_SELECTOR =
        "input[type='password'], input[autocomplete='current-password'], input[name*='pass'], input[name*='pwd']"

    // 仅匹配真正像验证码控件/字段的标记，避免整页 JS 源码里出现 captcha 字样就误判。
    private val CAPTCHA_RE = Regex("""(?i)<[^>]+(?:class|id|name|src|placeholder|alt|data-[a-z-]+)\s*=\s*["'][^"']*(?:captcha|geetest|nc_wrapper|nc-container|slider-verify|verify[-_]?code|vcode|checkcode|validcode|验证码|滑块|yidun|hcaptcha|turnstile|recaptcha)[^"']*["'][^>]*>""")
    private val JS_TOKEN_RE = Regex("""(?i)(jsencrypt|encrypt\s*\(|encryptpassword|publickey|setpublickey|sm2|sm4|crypto-js|cryptojs|md5\s*\(|sha1\s*\(|sha256\s*\(|eval\(function|\bsign\s*\()""")
    private val SPA_RE = Regex("""(?i)(<div[^>]+id=["'](?:app|root|__next|__nuxt)["'][^>]*>|<app-root\b|<[^>]+data-v-app\b|__next_data__|__nuxt__|data-reactroot|data-v-[0-9a-f]{6,}|<script[^>]+type=["']module["']|new\s+Vue\s*\(|createApp\s*\(|ReactDOM\.|hydrateRoot\s*\(|ng-version\s*=)""")
    private val FORM_ONSUBMIT_RE = Regex("""(?i)<form[^>]+onsubmit\s*=""")
    private val HIDDEN_TOKEN_NAME_RE = Regex("""(?i)(token|csrf|nonce|sign|salt|public.?key|rand|timestamp)""")
    private val USER_NAME_RE = Regex("""(?i)(user|account|login|uname|name|uid|student|sno|xh|jobnum|id)""")

    /**
     * SPA 空容器专用的登录占位请求：仅用于满足插件 schema 的 login.steps 非空要求，
     * 实际认证走 WebView（auth.order 不含 http），不会真的把账号密码 POST 到页面地址。
     */
    private fun buildSpaPlaceholderRequest(pageUrl: String): HarPluginGenerator.HarRequest? {
        val clean = pageUrl.substringBefore('#')
        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
        if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return null
        if (uri.host.isNullOrBlank()) return null
        val pairs = listOf(
            HarPluginGenerator.RawPair("username", "", usernameScore = 98, passwordScore = 0),
            HarPluginGenerator.RawPair("password", "", usernameScore = 0, passwordScore = 98),
        )
        return HarPluginGenerator.HarRequest(
            index = 0,
            method = "POST",
            url = clean,
            scheme = uri.scheme.orEmpty().lowercase(Locale.ROOT),
            host = uri.host.orEmpty(),
            port = effectivePort(uri),
            authority = authorityOf(uri),
            path = uri.rawPath.ifBlank { "/" },
            query = parseQuery(uri.rawQuery.orEmpty()),
            headers = listOf(
                "Referer" to clean.substringBefore('?'),
                "Origin" to originOf(clean),
                "Accept" to "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8",
                "Content-Type" to "application/x-www-form-urlencoded",
            ),
            bodyKind = HarPluginGenerator.BodyKind.FORM,
            formBody = pairs,
            jsonBody = null,
            rawBody = null,
            status = 0,
            responseMime = "",
            responseText = null,
            fields = pairs + parseQuery(uri.rawQuery.orEmpty()),
            bestUsernameKey = "username",
            bestPasswordKey = "password",
            loginScore = 100,
            checkScore = 0,
            successKeyword = "",
            onlineKeyword = "",
            offlineKeyword = "",
        )
    }

    private fun buildFormRequest(form: Form): HarPluginGenerator.HarRequest {
        val rawAction = form.action.trim()
        // JS 提交表单（action="javascript:..." / "#"）按当前页面地址建 HTTP 兜底请求；
        // 实际提交由 WebView 兜底执行，页面地址由 fallback.webview.login_page_url 显式指定。
        val action = if (rawAction.isEmpty() || rawAction.startsWith("#") ||
            rawAction.startsWith("javascript", ignoreCase = true)
        ) {
            form.pageUrl
        } else {
            resolve(form.pageUrl, rawAction)
        }
        val uri = runCatching { URI(action) }.getOrElse { throw DiscoveryException("登录表单 action 不是合法 URL") }
        if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) {
            throw DiscoveryException("登录表单 action 不是 HTTP(S) 地址，可能是 JavaScript 提交")
        }
        if (uri.host.isNullOrBlank()) throw DiscoveryException("登录表单 action 没有有效主机名")
        val actionQuery = parseQuery(uri.rawQuery.orEmpty())
        val pairs = ArrayList<HarPluginGenerator.RawPair>()
        val query = ArrayList<HarPluginGenerator.RawPair>()
        val body = ArrayList<HarPluginGenerator.RawPair>()

        if (form.method.equals("POST", true)) {
            query.addAll(actionQuery)
            form.inputs.forEach { input ->
                if (!input.hasName || input.name.isBlank()) return@forEach
                body.add(scoredPair(input.name, encodeQueryValue(input.value), input.type))
            }
            pairs.addAll(query)
            pairs.addAll(body)
        } else {
            query.addAll(actionQuery)
            form.inputs.forEach { input ->
                if (!input.hasName || input.name.isBlank()) return@forEach
                query.add(scoredPair(input.name, encodeQueryValue(input.value), input.type))
            }
            pairs.addAll(query)
        }

        // POST 时账号/密码通常只在表单体里；优先从真正提交的字段里选，避免被 action query 里的同名参数带偏。
        val submitted = if (form.method.equals("POST", true)) body else query.filter { it.value.isNotBlank() }
        val user = submitted.maxByOrNull { it.usernameScore }?.takeIf { it.usernameScore >= 55 }?.key
            ?: pairs.maxByOrNull { it.usernameScore }?.takeIf { it.usernameScore >= 55 }?.key.orEmpty()
        val pass = submitted.maxByOrNull { it.passwordScore }?.takeIf { it.passwordScore >= 60 }?.key
            ?: pairs.maxByOrNull { it.passwordScore }?.takeIf { it.passwordScore >= 60 }?.key.orEmpty()
        val headers = ArrayList<Pair<String, String>>()
        headers += "Referer" to form.pageUrl.substringBefore('?')
        headers += "Origin" to originOf(form.pageUrl)
        headers += "Accept" to "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8"
        if (form.method.equals("POST", true)) {
            headers += "Content-Type" to "application/x-www-form-urlencoded"
        }
        val url = action.substringBefore('#')
        return HarPluginGenerator.HarRequest(
            index = 0,
            method = if (form.method.equals("POST", true)) "POST" else "GET",
            url = url,
            scheme = uri.scheme.orEmpty().lowercase(Locale.ROOT),
            host = uri.host.orEmpty(),
            port = effectivePort(uri),
            authority = authorityOf(uri),
            path = uri.rawPath.ifBlank { "/" },
            query = query,
            headers = headers,
            bodyKind = if (body.isEmpty()) HarPluginGenerator.BodyKind.NONE else HarPluginGenerator.BodyKind.FORM,
            formBody = body,
            jsonBody = null,
            rawBody = null,
            status = 0,
            responseMime = "",
            responseText = null,
            fields = pairs,
            bestUsernameKey = user,
            bestPasswordKey = pass,
            loginScore = 100,
            checkScore = 0,
            successKeyword = "",
            onlineKeyword = "",
            offlineKeyword = "",
            captchaValue = form.inputs.firstOrNull {
                it.hasName && !it.type.equals("hidden", true) && isCaptchaField(it.name)
            }?.name.orEmpty(),
        )
    }

    /**
     * 已知厂商兜底：只处理能从页面/JS 中明确看到 eportal 登录入口的情况。
     * 密码加密的 Srun/华为等不硬猜，交给手动接口。
     */
    private fun vendorLogin(page: Fetch, ssid: String, context: Context, knownProbe: Fetch?, manual: Boolean): Discovery? {
        val bodyLower = page.body.lowercase(Locale.ROOT)
        val isEportal = bodyLower.contains("eportal") || page.url.contains("eportal", true)
        if (!isEportal) return null
        val endpoint = findEndpoint(page.body, page.url, listOf("/eportal/portal/login"))
            ?: fallbackEportalEndpoint(page.url)
            ?: return null
        val uri = runCatching { URI(endpoint) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        val path = uri.rawPath.ifBlank { "/eportal/portal/login" }
        if (!path.contains("/eportal/portal/login", true)) return null

        val existing = parseQuery(uri.rawQuery.orEmpty()).associateBy { it.key.lowercase(Locale.ROOT) }
        val pageQuery = runCatching { parseQuery(URI(page.url).rawQuery.orEmpty()).associateBy { it.key.lowercase(Locale.ROOT) } }
            .getOrDefault(emptyMap())
        fun pick(vararg keys: String): String {
            for (key in keys) {
                existing[key]?.value?.takeIf { it.isNotBlank() }?.let { return it }
                pageQuery[key]?.value?.takeIf { it.isNotBlank() }?.let { return it }
                findQueryValue(page.body, key)?.takeIf { it.isNotBlank() }?.let { return it }
            }
            return ""
        }
        // 不同 DrCOM 版本有的用 wlan_ac_ip，有的在门户 URL 里写 wlanacip。
        val acIp = pick("wlan_ac_ip", "wlanacip")
        val acName = pick("wlan_ac_name", "wlanacname")
        val query = mutableListOf(
            HarPluginGenerator.RawPair("callback", "dr1003"),
            HarPluginGenerator.RawPair("login_method", "1"),
            HarPluginGenerator.RawPair("user_account", ",1,\${username}", usernameScore = 100, passwordScore = 0),
            HarPluginGenerator.RawPair("user_password", "\${password}", usernameScore = 0, passwordScore = 100),
            HarPluginGenerator.RawPair("wlan_user_ip", "\${ip}"),
            HarPluginGenerator.RawPair("wlan_user_ipv6", ""),
            HarPluginGenerator.RawPair("wlan_user_mac", "\${mac}"),
            HarPluginGenerator.RawPair("wlan_ac_ip", acIp),
            HarPluginGenerator.RawPair("wlan_ac_name", acName),
            HarPluginGenerator.RawPair("jsVersion", "4.1.3"),
            HarPluginGenerator.RawPair("terminal_type", "2"),
            HarPluginGenerator.RawPair("lang", "zh-cn"),
            HarPluginGenerator.RawPair("v", "7921"),
            HarPluginGenerator.RawPair("lang", "zh"),
        )
        // 只保留页面里出现的非敏感同名字段；绝不能把页面 URL 里的旧账号密码覆盖回模板。
        val neverCopy = setOf("user_account", "user_password", "wlan_user_ip", "wlan_user_mac")
        existing.forEach { (k, v) ->
            if (k in neverCopy) return@forEach
            val idx = query.indexOfFirst { it.key.equals(k, true) }
            if (idx >= 0 && v.value.isNotBlank() && !v.value.startsWith("\${")) query[idx] = v
        }
        val scheme = uri.scheme.orEmpty().lowercase(Locale.ROOT).ifBlank { "http" }
        val port = effectivePort(uri)
        val authority = authorityOf(uri)
        val url = URI(scheme, authority, path, null, null).toASCIIString()
        // 检测请求必须用公网 204 探测，不能拿登录接口当在线检测，否则在线时也可能被判离线。
        val probe = knownProbe?.takeIf { isPublicProbe(it.url) }
            ?: bestProbe(context)
            ?: fallbackProbe(context)
            ?: return null
        val request = HarPluginGenerator.HarRequest(
            index = 0,
            method = "GET",
            url = url,
            scheme = scheme,
            host = host,
            port = port,
            authority = authority,
            path = path,
            query = query,
            headers = listOf(
                "Referer" to (originOf(page.url) + "/"),
                "Accept" to "*/*",
                "Accept-Language" to "zh-CN,zh;q=0.9",
                "User-Agent" to UA,
            ),
            bodyKind = HarPluginGenerator.BodyKind.NONE,
            formBody = emptyList(),
            jsonBody = null,
            rawBody = null,
            status = 0,
            responseMime = "",
            responseText = null,
            fields = query,
            bestUsernameKey = "user_account",
            bestPasswordKey = "user_password",
            loginScore = 100,
            checkScore = 0,
            successKeyword = "\"result\":1",
            onlineKeyword = "",
            offlineKeyword = "",
            captchaValue = "",
        )
        val isp = detectIsps(ssid, page.body, request)
        val discovery = makeDiscovery(
            ssid = ssid,
            login = request,
            probe = probe,
            portalUrl = page.url,
            notes = buildList {
                add("识别为 ePortal/DrCOM，使用 /eportal/portal/login")
                if (acIp.isBlank()) add("页面里没找到 wlan_ac_ip，登录可能被网关拒绝，可在 YAML 里补上")
            },
            manual = manual,
            isps = isp.isps,
            ispInUsername = isp.inUsername,
            ispSource = isp.source,
            pageBody = page.body,
            vendor = true,
        )
        return discovery
    }

    /**
     * 页面没写登录接口时按 DrCOM 常见部署猜一个：认证页常开在 1333，真正登录接口在同主机 801。
     * 只作为兜底，页面里能找到绝对地址时永远优先用页面里的。
     */
    private fun fallbackEportalEndpoint(pageUrl: String): String? {
        val u = runCatching { URI(pageUrl) }.getOrNull() ?: return null
        val host = u.host ?: return null
        val scheme = u.scheme?.lowercase(Locale.ROOT)?.takeIf { it == "http" || it == "https" } ?: "http"
        val port = u.port
        val candidates = ArrayList<String>()
        // 153 这类 DrCOM：页面在 1333，登录接口在 801；其他端口优先同端口。
        if (port == 1333 || port == 1334) {
            candidates += "$scheme://$host:801/eportal/portal/login"
        }
        candidates += "$scheme://$host/eportal/portal/login"
        if (port != 801) candidates += "$scheme://$host:801/eportal/portal/login"
        candidates += "$scheme://$host:8080/eportal/portal/login"
        return candidates.distinct().firstOrNull()
    }

    private fun buildDirectRequest(url: String, pageUrl: String): HarPluginGenerator.HarRequest? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        // 保留抓包 URL 里的原始编码，避免二次编码/解码改变密码或 token。
        val query = parseQuery(uri.rawQuery.orEmpty()).map { p ->
            val scored = scoredPair(p.key, p.value)
            HarPluginGenerator.RawPair(p.keyRaw, p.valueRaw, scored.usernameScore, scored.passwordScore)
        }
        val pairs = query
        val user = pairs.maxByOrNull { it.usernameScore }?.takeIf { it.usernameScore >= 55 }?.key.orEmpty()
        val pass = pairs.maxByOrNull { it.passwordScore }?.takeIf { it.passwordScore >= 60 }?.key.orEmpty()
        // 手动地址既支持带占位符的接口，也支持直接粘贴一条完整登录 URL；
        // 只要 query 里能明确识别出账号/密码字段，就按登录接口处理。
        if (user.isBlank() || pass.isBlank()) return null
        return HarPluginGenerator.HarRequest(
            index = 0,
            method = "GET",
            url = url,
            scheme = uri.scheme.orEmpty().lowercase(Locale.ROOT),
            host = uri.host.orEmpty(),
            port = effectivePort(uri),
            authority = authorityOf(uri),
            path = uri.rawPath.ifBlank { "/" },
            query = query,
            headers = listOf("Referer" to pageUrl.substringBefore('?'), "Accept" to "*/*", "User-Agent" to UA),
            bodyKind = HarPluginGenerator.BodyKind.NONE,
            formBody = emptyList(),
            jsonBody = null,
            rawBody = null,
            status = 0,
            responseMime = "",
            responseText = null,
            fields = pairs,
            bestUsernameKey = user,
            bestPasswordKey = pass,
            loginScore = 100,
            checkScore = 0,
            successKeyword = "",
            onlineKeyword = "",
            offlineKeyword = "",
            captchaValue = query.firstOrNull {
                it.key.contains("captcha", true) || it.key.contains("verify", true)
            }?.takeIf { it.value.isNotBlank() }?.key.orEmpty(),
        )
    }

    // ---------------------------------------------------------------------
    // 探测请求 / 网络
    // ---------------------------------------------------------------------

    private fun buildCheckRequest(probe: Fetch): HarPluginGenerator.HarRequest {
        val uri = URI(probe.url)
        return HarPluginGenerator.HarRequest(
            index = 1,
            method = "GET",
            url = probe.url,
            scheme = uri.scheme.orEmpty().lowercase(Locale.ROOT),
            host = uri.host.orEmpty(),
            port = effectivePort(uri),
            authority = authorityOf(uri),
            path = uri.rawPath.ifBlank { "/" },
            query = parseQuery(uri.rawQuery.orEmpty()),
            headers = listOf(
                "Accept" to "*/*",
                "User-Agent" to UA,
                "Cache-Control" to "no-cache",
            ),
            bodyKind = HarPluginGenerator.BodyKind.NONE,
            formBody = emptyList(),
            jsonBody = null,
            rawBody = null,
            status = probe.code,
            responseMime = probe.contentType,
            responseText = "",
            fields = emptyList(),
            bestUsernameKey = "",
            bestPasswordKey = "",
            loginScore = 0,
            checkScore = 100,
            successKeyword = "",
            onlineKeyword = "",
            offlineKeyword = "",
            onlineStatus = listOf(204),
            offlineStatus = (listOf(200, 301, 302, 303, 307, 308) +
                listOf(probe.code).filter { it in 100..599 && it != 204 }).distinct(),
            captchaValue = "",
        )
    }

    private fun isPublicProbe(url: String): Boolean =
        url.contains("connect.rom.miui.com/generate_204") ||
            url.contains("www.baidu.com/generate_204") ||
            url.contains("connectivitycheck.gstatic.com/generate_204")

    private fun fallbackProbe(context: Context): Fetch? {
        val url = probeUrls(context, includeGateway = false).firstOrNull() ?: return null
        return Fetch(url, 0, "", "", "")
    }

    private fun bestProbe(context: Context): Fetch? {
        // 只拿公网 generate_204 做在线判定；网关首页在线时不一定返回 204。
        for (url in probeUrls(context, includeGateway = false)) {
            val f = runCatching { get(url, 3500, followRedirects = false) }.getOrNull() ?: continue
            if (f.code in 200..399) return f
        }
        return null
    }

    private fun probeUrls(context: Context, includeGateway: Boolean = true): List<String> {
        val out = LinkedHashSet<String>()
        out += "http://connect.rom.miui.com/generate_204"
        // gstatic 的 generate_204 比百度稳定，百度在部分网络会 302 到 https。
        out += "http://connectivitycheck.gstatic.com/generate_204"
        out += "http://www.baidu.com/generate_204"
        if (includeGateway) gatewayUrl(context)?.let { out += it }
        return out.toList()
    }

    private fun probeUrlsForHost(host: String, port: Int): List<String> {
        val list = ArrayList<String>()
        list += "http://connect.rom.miui.com/generate_204"
        list += "http://www.baidu.com/generate_204"
        val defaultPort = if (port == 80 || port == 443) "" else ":$port"
        list += "http://$host$defaultPort/"
        return list
    }

    /** 门户一定在 WiFi 内网，探测前临时把通道绑到 WiFi，避免默认网络落在蜂窝。 */
    private fun ensureWifi() {
        runCatching { NetworkChannel.applyChannel(NetworkChannel.WIFI) }
    }

    private fun currentSsid(context: Context): String =
        runCatching { com.luminaauth.WifiSsidReader.currentSsid(context).orEmpty() }.getOrDefault("")

    private fun gatewayUrl(context: Context): String? {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val ip = runCatching { wifi?.dhcpInfo?.gateway }.getOrNull() ?: 0
        if (ip == 0) return null
        val host = "${ip and 0xff}.${(ip shr 8) and 0xff}.${(ip shr 16) and 0xff}.${(ip shr 24) and 0xff}"
        return "http://$host/"
    }

    private fun getFollowing(start: String, timeoutMs: Int): Fetch {
        var current = start
        var last: Fetch? = null
        repeat(5) {
            val f = get(current, timeoutMs, followRedirects = false)
            last = f
            if (f.code !in 300..399 || f.location.isBlank()) return f
            current = resolve(current, f.location)
        }
        return last ?: throw DiscoveryException("跳转次数过多")
    }

    private fun get(url: String, timeoutMs: Int, followRedirects: Boolean): Fetch {
        val parsed = URL(url)
        val conn = (runCatching { NetworkChannel.boundNetwork?.openConnection(parsed) }.getOrNull()
            ?: parsed.openConnection()) as? HttpURLConnection
            ?: throw DiscoveryException("不是 HTTP 地址")
        return try {
            conn.instanceFollowRedirects = followRedirects
            conn.useCaches = false
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setRequestProperty("Connection", "close")
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val raw = readLimited(stream)
            val encoding = conn.contentEncoding
            val body = decode(raw, encoding).toString(Charsets.UTF_8)
            SessionCapture.record(
                method = "GET",
                url = conn.url.toString(),
                requestHeaders = listOf("User-Agent" to UA, "Accept" to "*/*"),
                requestBody = "",
                status = code,
                contentType = conn.contentType.orEmpty(),
                responseBody = body,
            )
            Fetch(
                url = conn.url.toString(),
                code = code,
                body = body,
                contentType = conn.contentType.orEmpty(),
                location = conn.getHeaderField("Location").orEmpty(),
            )
        } catch (t: Throwable) {
            // 校园网关自签证书：仅探测页面时信任一次，不用于登录认证。
            if (isTlsTrustFailure(t)) getInsecure(parsed, timeoutMs) else throw t
        } finally {
            conn.disconnect()
        }
    }

    private fun isTlsTrustFailure(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is SSLHandshakeException || cur is SSLPeerUnverifiedException ||
                cur is CertificateException
            ) return true
            if (cur is SSLException) {
                val m = cur.message.orEmpty().lowercase(Locale.ROOT)
                if (m.contains("trust") || m.contains("certificate") || m.contains("certpath")) return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun getInsecure(parsed: URL, timeoutMs: Int): Fetch {
        val conn = (runCatching { NetworkChannel.boundNetwork?.openConnection(parsed) }.getOrNull()
            ?: parsed.openConnection()) as? HttpsURLConnection
            ?: throw DiscoveryException("不是 HTTPS 地址")
        return try {
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            })
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, trustAll, SecureRandom())
            conn.sslSocketFactory = ctx.socketFactory
            conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("Accept-Encoding", "identity")
            val code = conn.responseCode
            val raw = readLimited(if (code >= 400) conn.errorStream else conn.inputStream)
            val insecureBody = decode(raw, conn.contentEncoding).toString(Charsets.UTF_8)
            SessionCapture.record(
                method = "GET",
                url = conn.url.toString(),
                requestHeaders = listOf("User-Agent" to UA, "Accept" to "*/*"),
                requestBody = "",
                status = code,
                contentType = conn.contentType.orEmpty(),
                responseBody = insecureBody,
            )
            Fetch(
                url = conn.url.toString(),
                code = code,
                body = insecureBody,
                contentType = conn.contentType.orEmpty(),
                location = conn.getHeaderField("Location").orEmpty(),
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun readLimited(input: java.io.InputStream?): ByteArray {
        if (input == null) return ByteArray(0)
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_BYTES) {
                    out.write(buf, 0, n - (total - MAX_BYTES))
                    break
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun decode(raw: ByteArray, encoding: String?): ByteArray {
        if (raw.isEmpty()) return raw
        return try {
            when (encoding?.lowercase(Locale.ROOT)) {
                "gzip", "x-gzip" -> GZIPInputStream(raw.inputStream()).use { readLimited(it) }
                "deflate" -> InflaterInputStream(raw.inputStream()).use { readLimited(it) }
                else -> raw
            }
        } catch (_: Throwable) {
            raw
        }
    }

    // ---------------------------------------------------------------------
    // HTML / URL 解析
    // ---------------------------------------------------------------------

    private fun looksLikePortal(body: String, contentType: String): Boolean {
        if (body.isBlank()) return false
        val head = body.take(8192).lowercase(Locale.ROOT)
        return head.contains("<form") || head.contains("password") ||
            head.contains("login") || head.contains("portal") ||
            head.contains("认证") || head.contains("登录")
    }

    private fun parseForms(html: String, pageUrl: String): List<Form> {
        if (html.isBlank()) return emptyList()
        // 门户页前面可能塞了几百 KB 的 JS；表单通常在头部，限制扫描长度避免正则回溯拖慢探测。
        val source = html.take(512 * 1024)
        val out = ArrayList<Form>()
        fun addForm(attrText: String, inner: String) {
            val formAttrs = attrs(attrText)
            val inputs = ArrayList<RawInput>()
            Regex("""(?is)<(input|button)\b([^>]*)>""").findAll(inner).forEach { im ->
                val a = attrs(im.groupValues[2])
                val rawName = htmlDecode(a["name"].orEmpty()).trim()
                val rawId = htmlDecode(a["id"].orEmpty()).trim()
                val ident = rawName.ifBlank { rawId }
                val type = a["type"].orEmpty().ifBlank {
                    if (im.groupValues[1].equals("button", true)) "submit" else "text"
                }
                // 现代 SPA/React 常只写 id 或只有 type=password 而不写 name：
                // 仍纳入表单模型以便生成 WebView 选择器；无 name 字段不会被拼进 HTTP 表单。
                if (ident.isBlank() && !type.equals("password", true)) return@forEach
                inputs += RawInput(
                    name = ident,
                    value = htmlDecode(a["value"].orEmpty()),
                    type = type,
                    hasName = rawName.isNotBlank(),
                    id = rawId,
                )
            }
            val action = htmlDecode(formAttrs["action"].orEmpty()).trim()
            val method = formAttrs["method"].orEmpty().trim().ifBlank { "GET" }.uppercase(Locale.ROOT)
            out += Form(action, method, inputs, pageUrl)
        }

        val formRe = Regex("""(?is)<form\b([^>]*)>(.*?)</form>""")
        for (m in formRe.findAll(source)) addForm(m.groupValues[1], m.groupValues[2])
        if (out.isEmpty()) {
            // 少数校园网关的 HTML 不闭合 form，按到页面末尾兜底解析一次。
            Regex("""(?is)<form\b([^>]*)>(.*)""").find(source)?.let { m ->
                addForm(m.groupValues[1], m.groupValues[2])
            }
        }
        return out
    }

    private fun Form.hasPassword(): Boolean =
        inputs.any { it.type.equals("password", true) } ||
            inputs.any { it.name.contains("pass", true) || it.name.contains("pwd", true) }

    private fun formScore(form: Form): Int {
        var score = 0
        if (form.inputs.any { it.type.equals("password", true) }) score += 100
        if (form.inputs.any { it.name.contains("user", true) || it.name.contains("account", true) }) score += 35
        if (form.method == "POST") score += 10
        if (form.action.contains("login", true) || form.action.contains("auth", true)) score += 20
        if (form.inputs.any { it.name.contains("captcha", true) || it.name.contains("verify", true) }) score -= 30
        return score
    }

    private fun attrs(s: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val re = Regex("""([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
        for (m in re.findAll(s)) {
            val v = m.groupValues[2].ifBlank { m.groupValues[3].ifBlank { m.groupValues[4] } }
            out[m.groupValues[1].lowercase(Locale.ROOT)] = v
        }
        return out
    }

    private fun htmlRedirect(html: String, base: String): String? {
        if (html.isBlank()) return null
        val patterns = listOf(
            Regex("""(?is)<meta[^>]+http-equiv\s*=\s*["']?refresh["']?[^>]+content\s*=\s*["'][^"']*url\s*=\s*([^"'\s;]+)"""),
            Regex("""(?is)(?:window\.)?location(?:\.href)?\s*=\s*["']([^"']+)["']"""),
            Regex("""(?is)location\.replace\s*\(\s*["']([^"']+)["']\s*\)"""),
        )
        for (re in patterns) {
            val target = re.find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (target.isNotBlank() && !target.startsWith("javascript:", true)) {
                return runCatching { resolve(base, target) }.getOrNull()
            }
        }
        return null
    }

    private fun findEndpoint(html: String, base: String, needles: List<String>): String? {
        val absolute = Regex("""(?is)(?:https?:)?//[^"'\s<>]+""").findAll(html)
            .map { htmlDecode(it.value).trimEnd(';', ',', ')', ']') }
            .toList()
        for (u in absolute) {
            if (needles.none { u.contains(it, true) }) continue
            return runCatching { resolve(base, u) }.getOrNull()
        }
        // 有些页面把入口写成相对路径："/eportal/portal/login?..."
        val relative = Regex("""(?is)["'](/[^"'\s<>]*(?:eportal|portal/login)[^"'\s<>]*)["']""").findAll(html)
            .map { htmlDecode(it.groupValues[1]) }
            .toList()
        for (u in relative) {
            if (needles.none { u.contains(it, true) }) continue
            return runCatching { resolve(base, u) }.getOrNull()
        }
        return null
    }

    private fun findQueryValue(html: String, key: String): String? {
        val strict = Regex("""(?:[?&]|["'])$key=([^&"'\s<>]+)""", RegexOption.IGNORE_CASE)
        strict.find(html)?.groupValues?.getOrNull(1)?.let { return htmlDecode(it).trimEnd(';', ',', ')', ']') }
        // JS 里常见写法：var wlan_ac_ip = "218.89.190.11";
        val loose = Regex("""(?i)$key["']?\s*[:=]\s*["']?([^&"'\s<>]+)""")
        return loose.find(html)?.groupValues?.getOrNull(1)?.let { htmlDecode(it).trimEnd(';', ',', ')', ']') }
    }

    private fun htmlDecode(s: String): String {
        if (s.isEmpty()) return s
        var out = s
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
        val re = Regex("""&#(x?[0-9a-fA-F]+);""")
        out = re.replace(out) { m ->
            val raw = m.groupValues[1]
            val code = if (raw.startsWith("x", true)) raw.substring(1).toIntOrNull(16)
            else raw.toIntOrNull()
            code?.takeIf { it in 0..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value
        }
        return out
    }

    private fun resolve(base: String, ref: String): String {
        if (ref.isBlank()) return base
        return runCatching { URI(base).resolve(ref).toASCIIString() }.getOrElse { ref }
    }


    // ---------------------------------------------------------------------
    // 运营商识别
    // ---------------------------------------------------------------------

    internal data class IspDetection(
        val isps: List<IspDef> = emptyList(),
        val inUsername: Boolean = false,
        val source: String = "",
    )

    private data class IspRule(val id: String, val label: String, val markers: List<String>)

    private val ISP_RULES = listOf(
        IspRule(
            "telecom", "中国电信",
            listOf("chinanet", "中国电信", "电信宽带", "@telecom", "@dx", "telecom"),
        ),
        IspRule(
            "mobile", "中国移动",
            listOf("cmcc", "中国移动", "移动宽带", "@cmcc", "@mobile", "@yd"),
        ),
        IspRule(
            "unicom", "中国联通",
            listOf("unicom", "中国联通", "联通宽带", "@unicom", "@lt"),
        ),
        IspRule(
            "edu", "教育网",
            listOf("cernet", "教育网", "@edu", "@cernet"),
        ),
        IspRule(
            "after", "教职工",
            listOf("教职工", "教师认证", "@after", "@staff"),
        ),
        IspRule(
            "before", "学生",
            listOf("学生认证", "@before", "@student"),
        ),
    )

    private val ISP_ALIASES = mapOf(
        "telecom" to "telecom", "dx" to "telecom", "ctcc" to "telecom",
        "mobile" to "mobile", "cmcc" to "mobile", "yd" to "mobile",
        "unicom" to "unicom", "cucc" to "unicom", "lt" to "unicom",
        "edu" to "edu", "cernet" to "edu",
        "after" to "after", "staff" to "after",
        "before" to "before", "student" to "before",
    )

    internal fun detectIsps(
        ssid: String,
        pageText: String,
        login: HarPluginGenerator.HarRequest?,
    ): IspDetection {
        val text = (ssid + "\n" + pageText.take(512 * 1024)).lowercase(Locale.ROOT)
        val found = LinkedHashMap<String, IspRule>()
        val userSuffix = login?.let { suffixOfUsername(it) }
        val suffixRule = userSuffix?.let { ISP_ALIASES[it] }?.let { id -> ISP_RULES.firstOrNull { it.id == id } }
        val hasIspTemplate = login?.let { req ->
            val key = req.bestUsernameKey.ifBlank { HarPluginGenerator.bestUsernameKey(req) }
            req.fieldPairs().any { it.key.equals(key, true) && it.value.contains("@${'$'}{isp}") }
        } == true
        if (suffixRule != null) found[suffixRule.id] = suffixRule
        for (rule in ISP_RULES) {
            if (rule.markers.any { text.contains(it.lowercase(Locale.ROOT)) }) {
                found.putIfAbsent(rule.id, rule)
            }
        }
        if (found.isEmpty()) return IspDetection()
        val ordered = if (suffixRule != null) {
            listOf(suffixRule) + found.values.filter { it.id != suffixRule.id }
        } else {
            // SSID 是最稳定的提示：ChinaNet / CMCC / ChinaUnicom 优先作为默认。
            val ssidOrder = when {
                ssid.contains("chinanet", true) -> "telecom"
                ssid.contains("cmcc", true) -> "mobile"
                ssid.contains("unicom", true) -> "unicom"
                else -> ""
            }
            val preferred = found[ssidOrder]
            if (preferred != null) listOf(preferred) + found.values.filter { it.id != preferred.id }
            else found.values.toList()
        }
        val isps = ordered.mapIndexed { index, rule ->
            IspDef(id = rule.id, label = rule.label, default = index == 0)
        }
        val source = when {
            suffixRule != null -> "账号后缀"
            ssid.isNotBlank() && ISP_RULES.any { rule -> rule.markers.any { ssid.contains(it, true) } } -> "SSID"
            else -> "门户页"
        }
        return IspDetection(
            isps = isps,
            inUsername = suffixRule != null || hasIspTemplate,
            source = source,
        )
    }

    private fun suffixOfUsername(login: HarPluginGenerator.HarRequest): String? {
        val key = login.bestUsernameKey.orEmpty().ifBlank { HarPluginGenerator.bestUsernameKey(login).orEmpty() }
        if (key.isBlank()) return null
        val value = login.fieldPairs().firstOrNull { it.key.equals(key, true) }?.value ?: return null
        val at = value.lastIndexOf('@')
        if (at <= 0 || at == value.lastIndex) return null
        val suffix = value.substring(at + 1).trim().lowercase(Locale.ROOT)
        if (suffix.isEmpty() || suffix.any { it.isWhitespace() || it == '&' || it == '=' }) return null
        return suffix
    }

    private fun normalizeUrl(raw: String): String {
        val v = raw.trim()
        if (v.startsWith("//")) return "http:$v"
        if (!v.contains("://")) return "http://$v"
        return v
    }

    private fun originOf(url: String): String = runCatching {
        val u = URI(url)
        "${u.scheme}://${u.rawAuthority}"
    }.getOrDefault("")

    private fun authorityOf(uri: URI): String =
        uri.rawAuthority ?: uri.host.orEmpty() + if (effectivePort(uri) == defaultPort(uri)) "" else ":${effectivePort(uri)}"

    private fun effectivePort(uri: URI): Int =
        if (uri.port >= 0) uri.port else defaultPort(uri)

    private fun defaultPort(uri: URI): Int =
        if (uri.scheme.equals("https", true)) 443 else 80

    private fun parseQuery(raw: String): List<HarPluginGenerator.RawPair> {
        if (raw.isBlank()) return emptyList()
        return raw.split('&').mapNotNull { part ->
            if (part.isBlank()) return@mapNotNull null
            val i = part.indexOf('=')
            val k = if (i < 0) part else part.substring(0, i)
            val v = if (i < 0) "" else part.substring(i + 1)
            HarPluginGenerator.RawPair(k, v)
        }
    }

    /** 表单值按 application/x-www-form-urlencoded 编码；空值保持空。 */
    private fun encodeQueryValue(value: String): String {
        if (value.isEmpty()) return value
        return java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private fun scoredPair(name: String, value: String, type: String = ""): HarPluginGenerator.RawPair {
        var us = -1
        var ps = -1
        val n = name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
        // 提交按钮/重置按钮不是账号密码字段，避免 name=login 的按钮被误当成账号。
        if (type.lowercase(Locale.ROOT) in setOf("submit", "button", "reset", "image")) {
            return HarPluginGenerator.RawPair(name, value, -1, -1)
        }
        if (n in setOf("username", "user", "account", "userid", "useraccount", "loginname", "login", "name", "studentid", "xh", "yhm")) us = 100
        else if (n.contains("user") || n.contains("account") || n.contains("login") || n.contains("student")) us = 80
        else if (n.contains("name")) us = 60
        if (n in setOf("password", "passwd", "pwd", "pass", "userpassword", "userpwd")) ps = 100
        else if (n.contains("pass") || n.contains("pwd")) ps = 80
        if (n.contains("captcha") || n.contains("verify")) { us = minOf(us, 10); ps = minOf(ps, 10) }
        return HarPluginGenerator.RawPair(name, value, us, ps)
    }
}
