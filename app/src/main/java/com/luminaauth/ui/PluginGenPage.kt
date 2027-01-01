package com.luminaauth.ui

import android.content.Intent
import android.net.Uri
import com.luminaauth.bridge.SessionBridge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminaauth.LogBuffer
import com.luminaauth.oobe.OobePluginGenScaffold
import com.luminaauth.PrefUtils
import com.luminaauth.plugin.IspDef
import com.luminaauth.plugin.PluginManager
import com.luminaauth.ui.glass.CollapsingPage
import com.luminaauth.ui.glass.GlassAlertDialog
import com.luminaauth.ui.glass.PreferenceSwitch
import com.luminaauth.ui.glass.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.luminaauth.theme.MiSansFontFamily

/** 页面内的 Miuix 对话框状态。 */
private sealed interface GenDialog {
    data class Message(
        val title: String,
        val summary: String,
        /** 失败类弹窗显示「在 GitHub 提交 Issues」入口。 */
        val issueReport: Boolean = false,
    ) : GenDialog
    data class Pick(val forCheck: Boolean, val showAll: Boolean) : GenDialog
    /** 一键解析前填写账号密码；密码只留在本次校验的内存里。 */
    data object Credentials : GenDialog
    /** 提交 Issues 前确认是否同意抓取校园网认证会话。 */
    data object ConfirmSession : GenDialog
    /** 会话已保存到用户选择的位置，提示附到 Issue。 */
    data object SessionSaved : GenDialog
}

private const val ISSUE_URL = "https://github.com/NekohaCatNya/LuminaAuth/issues/new"

@Composable
internal fun PluginGenPage(
    onPluginSaved: () -> Unit,
    /** 非空时标题栏左侧显示返回按钮（OOBE 第三页用；主界面 tab 不传） */
    onBack: (() -> Unit)? = null,
    /** 非空时在页面底部固定显示一组按钮（OOBE 的「跳过 / 继续」）；主界面由底部 Dock 承担，不传 */
    bottomBar: (@Composable () -> Unit)? = null,
    /** OOBE 第三页：复用插件生成全部逻辑，但换成「基础设置」页头（齿轮 Lottie + 折叠标题 + 顶部模糊） */
    oobeBasicSettings: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MiuixTheme.colorScheme

    // 解析结果和表单放在页面外的会话对象里：翻到日志/设置再回来不会丢，
    // 同时不用把 4 个页面全保活（日志页一直在后台重组会很费电）。
    var analysis by GenSession.analysis
    var fileName by GenSession.fileName
    var pluginId by GenSession.pluginId
    var loginIndex by GenSession.loginIndex
    var checkIndex by GenSession.checkIndex
    var userKey by GenSession.userKey
    var passKey by GenSession.passKey
    var successKeyword by GenSession.successKeyword
    var onlineKeyword by GenSession.onlineKeyword
    var offlineKeyword by GenSession.offlineKeyword
    var ssid by GenSession.ssid
    var pluginName by GenSession.pluginName
    var manualUrl by GenSession.manualUrl
    var probeSummary by GenSession.probeSummary
    var statusCheckEnabled by GenSession.statusCheckEnabled
    var ispChoices by GenSession.ispChoices
    var ispInUsername by GenSession.ispInUsername
    var validationSummary by GenSession.validationSummary
    var authHint by GenSession.authHint
    var priorityMode by GenSession.priorityMode
    var ispIdDraft by remember { mutableStateOf("") }
    var ispNameDraft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // 备用入口默认收起，点「展开」后再出现 URL 输入框。
    var manualExpanded by remember(analysis == null) { mutableStateOf(false) }
    // 「优先方式」「手动填写登录地址」默认展开，开始一键探测处理时才向上收起来
    var generatorOptionsVisible by remember { mutableStateOf(true) }
    // 处理完成、关闭结果弹窗后结果区向下展开
    var resultExpanded by remember { mutableStateOf(analysis != null) }
    var dialog by remember { mutableStateOf<GenDialog?>(null) }
    // 关闭时 dialog 先变 null，再用上一份内容播滑出，避免滑出过程中变成空白框
    var lastDialog by remember { mutableStateOf<GenDialog?>(null) }
    LaunchedEffect(dialog) { if (dialog != null) lastDialog = dialog }
    LaunchedEffect(analysis, dialog) {
        if (analysis == null) {
            resultExpanded = false
        } else if (dialog == null) {
            resultExpanded = true
        }
    }

    fun closeDialog() {
        if (dialog is GenDialog.Credentials) generatorOptionsVisible = true
        dialog = null
    }

    // 导入已有的 *.plugin.yaml 认证插件：校验通过后加密落盘并设为当前插件，与一键生成二选一即可。
    val importPluginLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val rawYaml = context.contentResolver.openInputStream(uri)?.use { input ->
                        input.readBytes().toString(Charsets.UTF_8)
                    } ?: error("无法读取所选插件文件")
                    if (rawYaml.isBlank()) error("插件文件内容为空")
                    val plugin = PluginManager.importYaml(context, rawYaml)
                    PluginManager.setActive(context, plugin.id)
                    PluginManager.reload(context)
                    plugin
                }
            }
            busy = false
            result.onSuccess { plugin ->
                dialog = GenDialog.Message(
                    "插件已导入",
                    "「${plugin.name}」已保存并设为当前插件。回到主页确认 SSID 后即可自动认证。",
                )
                onPluginSaved()
            }.onFailure { error ->
                dialog = GenDialog.Message(
                    "导入失败",
                    error.message ?: error.javaClass.simpleName,
                )
            }
        }
    }

    fun openIssuePage() {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(ISSUE_URL))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun sessionFileName(): String =
        "luminaauth-auth-session-" +
            java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) +
            ".json"

    // 用户同意后让他自己选保存位置，会话只写本地，不自动上传。
    val sessionExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val result = runCatching {
                val out = context.contentResolver.openOutputStream(uri)
                    ?: error("无法打开所选位置")
                // 本进程抓到的优先；没有就问服务进程（自动认证失败留下的那份）
                val har = SessionBridge.har(context) ?: error("没有可保存的会话")
                out.use { it.write(har.toByteArray(Charsets.UTF_8)) }
            }
            if (result.isSuccess) {
                // 已落盘就不再在内存里留一份：常驻服务进程不该长期持有 HAR 副本
                runCatching { SessionBridge.reset(context) }
            }
            dialog = if (result.isSuccess) {
                GenDialog.SessionSaved
            } else {
                GenDialog.Message(
                    "会话保存失败",
                    result.exceptionOrNull()?.message ?: "未知错误",
                    issueReport = true,
                )
            }
        }
    }

    val login = analysis?.all?.firstOrNull { it.index == loginIndex }
    val loginForBuild = login?.let {
        HarPluginGenerator.withIspSuffix(it, userKey, ispInUsername && ispChoices.isNotEmpty())
    }
    val check = analysis?.all?.firstOrNull { it.index == checkIndex }
    val effectiveCheck = check?.let {
        if (statusCheckEnabled) it else it.copy(onlineStatus = emptyList(), offlineStatus = emptyList())
    }

    fun applyAutoSelection(result: HarPluginGenerator.Analysis) {
        val bestLogin = result.loginCandidates.firstOrNull()?.request
        loginIndex = bestLogin?.index ?: -1
        userKey = bestLogin?.let { HarPluginGenerator.bestUsernameKey(it) }.orEmpty()
        passKey = bestLogin?.let { HarPluginGenerator.bestPasswordKey(it) }.orEmpty()
        successKeyword = bestLogin?.successKeyword.orEmpty()

        val bestCheck = result.checkCandidates.firstOrNull {
            it.request.index != loginIndex &&
                (bestLogin == null || !HarPluginGenerator.looksLikeLogin(it.request, bestLogin))
        }?.request
        checkIndex = bestCheck?.index ?: -1
        onlineKeyword = bestCheck?.onlineKeyword.orEmpty()
        offlineKeyword = bestCheck?.offlineKeyword.orEmpty()
        statusCheckEnabled = bestCheck?.onlineStatus?.isNotEmpty() == true

        if (ssid.isBlank()) {
            ssid = PrefUtils.getSsidArray(context).firstOrNull()?.trim().orEmpty()
        }
        pluginName = if (ssid.isBlank()) "校园网自动插件" else "$ssid 自动插件"
        pluginId = HarPluginGenerator.newId(if (result.origin == "manual") "manual" else "auto")
        if (bestLogin != null && bestLogin.method == "GET" &&
            bestLogin.bestPasswordKey.isNotBlank()
        ) {
            dialog = GenDialog.Message(
                "GET 登录会暴露密码",
                "这条登录把密码放在 URL 查询串里，代理日志、浏览器历史都会留下明文。确认学校系统确实如此再继续。",
            )
        }
    }

    fun mergeIsps(
        auto: List<IspDef>,
        manual: List<IspDef>,
    ): List<IspDef> {
        val merged = LinkedHashMap<String, IspDef>()
        auto.forEach { merged[it.id.lowercase()] = it }
        manual.forEach { merged.putIfAbsent(it.id.lowercase(), it) }
        val list = merged.values.toList()
        if (list.isEmpty()) return list
        val firstDefault = list.firstOrNull { it.default } ?: list.first()
        return list.map { it.copy(default = it.id == firstDefault.id) }
    }

    fun applyDiscovery(result: PortalAutoDetector.Discovery, source: String) {
        val wasSuffix = ispInUsername
        ssid = result.ssid.ifBlank { ssid }
        fileName = source
        analysis = result.analysis
        ispChoices = mergeIsps(result.isps, ispChoices)
        ispInUsername = result.ispInUsername || (wasSuffix && ispChoices.isNotEmpty())
        validationSummary = ""
        authHint = result.authHint
        priorityMode = "heuristic"
        applyAutoSelection(result.analysis)
        probeSummary = buildString {
            append("门户：").append(safeEndpoint(result.portalUrl))
            append("\n登录：").append(result.method).append(' ').append(safeEndpoint(result.loginUrl))
            append("\n探测：").append(result.probeUrl)
            append("\n在线 ").append(result.onlineStatus.joinToString("/"))
            append(" · 离线 ").append(result.offlineStatus.joinToString("/"))
            if (result.isps.isNotEmpty()) {
                append("\n运营商：").append(result.isps.joinToString("/") { it.label })
                append("（").append(result.ispSource.ifBlank { "自动识别" }).append("）")
            }
            if (result.ispInUsername) append("\n账号模板：带 @运营商 后缀")
            val hint = result.authHint
            if (hint?.note?.isNotBlank() == true) append("\n优先方式建议：").append(hint.note)
            if (hint?.order?.isNotEmpty() == true) {
                append("\n建议 order：").append(hint.order.joinToString(" → ") { com.luminaauth.plugin.AuthMethod.label(it) })
            }
            if (result.notes.isNotEmpty()) append("\n").append(result.notes.joinToString("；"))
        }
        LogBuffer.add("PLUGIN", "portal detect source=$source login=${result.method} ${safeEndpoint(result.loginUrl)}")
    }

    fun runAutoDetect(loginUser: String, loginPass: String) {
        if (busy) return
        val priorIsps = ispChoices
        val priorSuffix = ispInUsername
        SessionCapture.reset("LuminaAuth 插件生成会话\n模式=一键探测\nSSID=$ssid\n")
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val discovery = PortalAutoDetector.discover(context)
                    val ispId = discovery.isps.firstOrNull()?.id
                        ?: priorIsps.firstOrNull()?.id
                    val validation = runCatching {
                        PortalLoginValidator.validate(
                            context = context,
                            discovery = discovery,
                            username = loginUser,
                            password = loginPass,
                            isp = ispId,
                            ispInUsername = discovery.ispInUsername ||
                                (priorSuffix && ispId != null),
                        )
                    }.getOrNull()
                    discovery to validation
                }
            }
            busy = false
            result.onSuccess { (d, v) ->
                applyDiscovery(d, "一键探测")
                SessionCapture.appendSummary(probeSummary)
                if (v != null) {
                    if (v.isps.isNotEmpty()) ispChoices = mergeIsps(v.isps, ispChoices)
                    if (v.successKeyword.isNotBlank()) successKeyword = v.successKeyword
                    validationSummary = if (v.notes.isNotEmpty()) {
                        v.notes.joinToString("\n") { "• $it" }
                    } else buildString {
                        if (v.wrongMessage.isNotBlank()) append("随机凭据：").append(v.wrongMessage)
                        if (v.loginMessage.isNotBlank()) {
                            if (isNotEmpty()) append("\n")
                            append("正确账号：").append(v.loginMessage)
                        }
                    }
                } else {
                    validationSummary = "登录校验未执行或异常；可先保存，再回到主页测试"
                }
                if (validationSummary.isNotBlank()) {
                    probeSummary = probeSummary.trimEnd() + "\n校验：" +
                        validationSummary.replace("\n", "；")
                }
                val passwordWarning = (dialog as? GenDialog.Message)
                    ?.takeIf { it.title.contains("GET 登录") }?.summary
                val title = when {
                    v == null -> "识别完成，登录未校验"
                    v.fatal.isNotBlank() -> "识别完成，校验已停止"
                    v.loginSuccess -> "识别并校验完成"
                    else -> "识别完成，登录未通过"
                }
                if (validationSummary.isNotBlank()) {
                    SessionCapture.appendSummary("校验：$validationSummary")
                }
                dialog = GenDialog.Message(
                    title,
                    buildString {
                        if (!passwordWarning.isNullOrBlank()) append(passwordWarning).append("\n\n")
                        append(probeSummary)
                        if (v?.fatal?.isNotBlank() == true) {
                            append("\n\n").append(v.fatal)
                        }
                        append("\n\n生成前请核对字段映射；密码不会保存。")
                    },
                )
            }.onFailure {
                generatorOptionsVisible = true
                SessionCapture.appendSummary("失败：没有自动识别到登录页\n${it.message ?: it.javaClass.simpleName}")
                dialog = GenDialog.Message(
                    "没有自动识别到登录页",
                    (it.message ?: it.javaClass.simpleName) +
                        "\n\n请确认连着校园 WiFi、当前未认证；也可以展开下面「手动填写登录地址」粘贴登录页面地址。",
                )
            }
        }
    }

    fun runManualDetect() {
        val raw = manualUrl.trim()
        if (raw.isBlank()) {
            dialog = GenDialog.Message("缺少地址", "先填写登录页面地址，或带 ${'$'}{username} / ${'$'}{password} 占位的完整 GET 登录接口。")
            return
        }
        if (busy) return
        SessionCapture.reset("LuminaAuth 插件生成会话\n模式=手动地址\n地址=$raw\nSSID=$ssid\n")
        resultExpanded = false
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { PortalAutoDetector.fromManualUrl(context, raw) }
            }
            busy = false
            result.onSuccess { d ->
                applyDiscovery(d, "手动地址")
                SessionCapture.appendSummary(probeSummary)
                val passwordWarning = (dialog as? GenDialog.Message)
                    ?.takeIf { it.title.contains("GET 登录") }?.summary
                if (d.analysis.checkCandidates.isEmpty()) {
                    dialog = GenDialog.Message("已解析登录", "但没有拿到检测请求；请在下面手动填写在线/离线关键字，或先保持未认证后重新探测。")
                } else {
                    dialog = GenDialog.Message(
                        "地址解析完成",
                        buildString {
                            if (!passwordWarning.isNullOrBlank()) append(passwordWarning).append("\n\n")
                            append("已按手动地址生成登录请求，请核对字段映射。\n\n")
                            append(probeSummary)
                        },
                    )
                }
            }.onFailure {
                SessionCapture.appendSummary("失败：地址解析失败\n${it.message ?: it.javaClass.simpleName}")
                dialog = GenDialog.Message(
                    "地址解析失败",
                    (it.message ?: it.javaClass.simpleName) +
                        "\n\n如果这是 POST 登录接口，建议直接填登录页面地址让程序解析表单。",
                    issueReport = true,
                )
            }
        }
    }

    fun save() {
        if (busy) return
        val a = analysis
        val l = loginForBuild
        val c = effectiveCheck
        when {
            a == null -> { dialog = GenDialog.Message("还没有识别", "先点「一键探测并生成」，或在下面手动填写登录地址。"); return }
            l == null -> { dialog = GenDialog.Message("缺少登录请求", "在「登录配置」里选择真正提交账号密码的那一条。"); return }
            c == null -> { dialog = GenDialog.Message("缺少检测请求", "需要一个用于判断在线状态的 GET/POST 请求。"); return }
            ssid.isBlank() -> { dialog = GenDialog.Message("缺少 SSID", "填写这个校园网的 WiFi 名称，多个用逗号分隔。"); return }
            userKey.isBlank() || passKey.isBlank() -> { dialog = GenDialog.Message("字段没对上", "在「登录配置」的字段映射里指定哪个参数是账号、哪个是密码。"); return }
            userKey.equals(passKey, true) -> { dialog = GenDialog.Message("字段冲突", "账号和密码不能是同一个参数。"); return }
            l.fieldPairs().none { it.key.equals(userKey, true) } ->
                { dialog = GenDialog.Message("账号字段不存在", "选中的登录请求里没有「$userKey」这个参数，重新在「登录配置」的字段映射里点一下。"); return }
            l.fieldPairs().none { it.key.equals(passKey, true) } ->
                { dialog = GenDialog.Message("密码字段不存在", "选中的登录请求里没有「$passKey」这个参数，重新在「登录配置」的字段映射里点一下。"); return }
            onlineKeyword.isBlank() && c.onlineStatus.isEmpty() ->
                { dialog = GenDialog.Message("缺少在线判定", "检测响应里没找到在线标志，也没有 HTTP 状态码判定。填一个在线关键字，或重新探测。"); return }
            offlineKeyword.isBlank() && c.offlineStatus.isEmpty() ->
                { dialog = GenDialog.Message("缺少离线判定", "检测响应里没找到离线标志，也没有 HTTP 状态码判定。填一个离线关键字，或重新探测。"); return }
            l.index == c.index -> { dialog = GenDialog.Message("请求冲突", "登录请求和检测请求不能是同一条。"); return }
            HarPluginGenerator.looksLikeLogin(c, l, userKey, passKey) -> {
                dialog = GenDialog.Message(
                    "检测请求复制了登录包",
                    "检测请求不能和方法/路径/查询/请求体都相同的登录包混淆，也不能携带账号密码参数。请换一条独立的检测/心跳请求，否则插件会反复提交登录。",
                )
                return
            }
        }
        val saveOrder = resolveAuthOrder(priorityMode, authHint)
        val captcha = l.captchaValue.ifBlank { null }
        if (captcha != null &&
            saveOrder?.contains(com.luminaauth.plugin.AuthMethod.WEBVIEW_ACTIVITY) != true
        ) {
            dialog = GenDialog.Message(
                "这条登录带验证码",
                "请求里有非空的验证码参数「${captcha.take(12)}」，当前尝试链不会进入前台 WebView。请把优先方式切换为自动、HTTP 优先或仅 WebView，让前台页面由你手动完成验证码。",
            )
            return
        }
        // multipart / 无法解析的请求体没法安全替换账号密码，宁可拦下也不要把抓包值写死进插件
        if (l.bodyKind == HarPluginGenerator.BodyKind.RAW) {
            val raw = l.rawBody.orEmpty()
            val u = l.fieldPairs().firstOrNull { it.key.equals(userKey, true) }?.value.orEmpty()
            val p = l.fieldPairs().firstOrNull { it.key.equals(passKey, true) }?.value.orEmpty()
            if ((u.length >= 3 && raw.contains(u)) || (p.length >= 3 && raw.contains(p))) {
                dialog = GenDialog.Message(
                    "请求体不好替换",
                    "这条登录的请求体是 multipart 或非标准格式，账号密码会以抓包时的原值写进插件，别人用不了。换一条表单或 JSON 提交的登录请求再生成。",
                )
                return
            }
        }

        if (ispChoices.isEmpty() &&
            l.fieldPairs().any { it.value.contains("\${isp}") }
        ) {
            dialog = GenDialog.Message(
                "缺少运营商映射",
                "登录模板里用了 \${isp}，但还没有运营商映射。先在「运营商映射」里添加一个并设为默认，再保存。",
            )
            return
        }
        val warnings = HarPluginGenerator.loginConcerns(l, passKey)
        SessionCapture.appendSummary(
            "保存插件：id=$pluginId ssid=$ssid login=${l.method} ${l.host}${l.path} check=${c.method} ${c.host}${c.path} " +
                "userKey=$userKey passKey=$passKey isps=${ispChoices.joinToString("/") { it.id }}"
        )
        busy = true
        val saveManualRequired = authHint?.manualRequired == true || captcha != null
        val saveWebview = resolveWebviewSpec(saveOrder, authHint, l)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val existing = PluginManager.list(context).map { it.id }.toSet()
                    var id = pluginId
                    if (id.isBlank() || id in existing) {
                        id = HarPluginGenerator.newId(if (a.origin == "manual") "manual" else "auto")
                    }
                    var suffix = 2
                    while (id in existing) {
                        id = HarPluginGenerator.newId(if (a.origin == "manual") "manual" else "auto") + "-" + suffix
                        suffix++
                    }
                    val yaml = HarPluginGenerator.buildYaml(
                        HarPluginGenerator.BuildSpec(
                            pluginId = id,
                            pluginName = pluginName.ifBlank { "校园网自动插件" },
                            description = when (analysis?.origin) {
                                "auto" -> "一键探测自动生成"
                                "manual" -> "手动地址生成"
                                else -> "由导入会话自动生成"
                            },
                            ssid = ssid,
                            login = l,
                            check = c,
                            usernameKey = userKey,
                            passwordKey = passKey,
                            successKeyword = successKeyword,
                            onlineKeyword = onlineKeyword,
                            offlineKeyword = offlineKeyword,
                            isps = ispChoices,
                            authOrder = saveOrder,
                            manualRequired = saveManualRequired,
                            webview = saveWebview,
                        )
                    )
                    val plugin = PluginManager.saveGenerated(context, "$id.plugin.yaml", yaml)
                    PluginManager.setActive(context, plugin.id)
                    plugin to id
                }
            }
            busy = false
            result.onSuccess { (plugin, savedId) ->
                pluginId = savedId
                val extra = if (warnings.isEmpty()) "" else "\n\n注意：" + warnings.joinToString("；") + "。"
                dialog = GenDialog.Message(
                    "已生成插件",
                    "「${plugin.name}」已保存并设为当前插件。回到主页确认 SSID 后即可自动认证。$extra",
                )
                onPluginSaved()
            }.onFailure {
                val msg = it.message ?: it.javaClass.simpleName
                SessionCapture.appendSummary("保存失败：$msg")
                dialog = GenDialog.Message("保存失败", msg, issueReport = true)
            }
        }
    }

    val pageOverlay: @Composable () -> Unit = {
            // OOBE 第三页：底部固定「跳过 / 继续」按钮，压在列表之上；对话框在它之后绘制，保证弹窗盖住按钮
            if (bottomBar != null) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    bottomBar()
                }
            }
            val current = dialog
            val render = current ?: lastDialog
            GlassAlertDialog(
                show = current != null,
                slideDownOnDismiss = true,
                title = when (render) {
                    is GenDialog.Message -> render.title
                    is GenDialog.Pick -> if (render.forCheck) "选择检测请求" else "选择登录请求"
                    is GenDialog.Credentials -> "填写登录账号"
                    is GenDialog.ConfirmSession -> "抓取校园网认证会话？"
                    is GenDialog.SessionSaved -> "认证会话已保存"
                    null -> ""
                },
                summary = when (render) {
                    is GenDialog.Message -> render.summary
                    is GenDialog.Pick -> "分数只作参考，点一条即选中"
                    is GenDialog.Credentials ->
                        "会先用一次 12 位随机凭据确认失败页，再用真实账号提交校验；密码不会保存。"
                    is GenDialog.ConfirmSession ->
                        "提交 Issue 前会抓取本次校园网认证会话（包含门户地址、探测/登录请求与响应内容，密码字段会自动隐藏）。" +
                            "会话文件只会保存到你选择的位置，不会自动上传。是否同意抓取并保存？"
                    is GenDialog.SessionSaved ->
                        "会话文件已保存到你所选位置。请前往 GitHub 新建 Issue 描述问题，并把这份认证会话文件作为附件上传。"
                    null -> ""
                },
                onDismissRequest = { closeDialog() },
            ) {
                when (render) {
                    is GenDialog.Message -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (render.issueReport) {
                                TextButton(
                                    text = "在 GitHub 提交 Issues",
                                    onClick = { dialog = GenDialog.ConfirmSession },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            TextButton("知道了", onClick = { closeDialog() }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    is GenDialog.ConfirmSession -> {
                        TextButton(
                            text = "同意并保存",
                            onClick = {
                                dialog = null
                                sessionExportLauncher.launch(sessionFileName())
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    is GenDialog.SessionSaved -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                text = "前往 GitHub 提交 Issue",
                                onClick = {
                                    dialog = null
                                    openIssuePage()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextButton("知道了", onClick = { closeDialog() }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    is GenDialog.Credentials -> {
                        CredentialPrompt(
                            initialUser = PrefUtils.loadConfig(context)?.getOrNull(0).orEmpty(),
                            onCancel = { closeDialog() },
                            onStart = { user, pass ->
                                generatorOptionsVisible = false
                                resultExpanded = false
                                dialog = null
                                runAutoDetect(user.trim(), pass)
                            },
                        )
                    }
                    is GenDialog.Pick -> {
                        // 只在弹窗参数或会话变化时重排；LazyColumn 只组合可见行。
                        val analysisToken = analysis?.let { System.identityHashCode(it) } ?: 0
                        val source = remember(analysisToken, render.forCheck, render.showAll) {
                            val raw = if (render.forCheck) {
                                if (render.showAll) analysis?.all.orEmpty()
                                else analysis?.checkCandidates?.map { it.request }.orEmpty()
                            } else {
                                if (render.showAll) analysis?.all.orEmpty()
                                else analysis?.loginCandidates?.map { it.request }.orEmpty()
                            }
                            // “全部请求”按相关度排，避免真正的登录请求排在 80 条之后根本翻不到
                            if (render.showAll) {
                                raw.sortedByDescending {
                                    if (render.forCheck) HarPluginGenerator.checkScore(it)
                                    else HarPluginGenerator.loginScore(it)
                                }
                            } else raw
                        }.take(80)
                        val pickListState = rememberLazyListState()
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 340.dp),
                        ) {
                        LazyColumn(
                            state = pickListState,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            items(source) { req ->
                                val selected = if (render.forCheck) {
                                    req.index == checkIndex
                                } else {
                                    req.index == loginIndex
                                }
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (selected) scheme.primary.copy(alpha = 0.08f)
                                            else Color.Transparent,
                                        )
                                        .clickable {
                                            if (render.forCheck) {
                                                checkIndex = req.index
                                                onlineKeyword = req.onlineKeyword
                                                offlineKeyword = req.offlineKeyword
                                                statusCheckEnabled = req.onlineStatus.isNotEmpty()
                                            } else {
                                                loginIndex = req.index
                                                userKey = HarPluginGenerator.bestUsernameKey(req).orEmpty()
                                                passKey = HarPluginGenerator.bestPasswordKey(req).orEmpty()
                                                successKeyword = req.successKeyword
                                            }
                                            dialog = if (!render.forCheck && req.method == "GET" &&
                                                req.bestPasswordKey.isNotBlank()
                                            ) {
                                                GenDialog.Message(
                                                    "GET 登录会暴露密码",
                                                    "这条登录把密码放在 URL 查询串里，代理日志、浏览器历史都会留下明文。确认学校系统确实如此再继续。",
                                                )
                                            } else null
                                        }
                                        .padding(vertical = 10.dp, horizontal = 4.dp),
                                ) {
                                    Text(
                                        "${req.method} ${req.host}${req.path}",
                                        fontSize = 12.sp,
                                        color = if (selected) scheme.primary else scheme.onSurface,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "相关度 ${if (render.forCheck) HarPluginGenerator.checkScore(req) else HarPluginGenerator.loginScore(req)} · ${req.query.size} 参数 · 状态 ${req.status} · ${req.responseMime.ifBlank { "无响应类型" }}",
                                        fontSize = 10.sp,
                                        color = scheme.onSurfaceContainerVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (source.isEmpty()) {
                                item {
                                    Text(
                                        "这里没有可选项，试试「显示全部请求」。",
                                        fontSize = 12.sp,
                                        color = scheme.onSurfaceContainerVariant,
                                    )
                                }
                            }
                        }
                        VerticalScrollBar(
                            adapter = rememberScrollBarAdapter(pickListState),
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight(),
                        )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TextButton(
                                if (render.showAll) "只看推荐" else "显示全部请求",
                                onClick = {
                                    dialog = GenDialog.Pick(
                                        forCheck = render.forCheck,
                                        showAll = !render.showAll,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                            TextButton("取消", onClick = { dialog = null }, modifier = Modifier.weight(1f))
                        }
                    }
                    null -> {}
                }
            }
    }
    val importCardContent: @Composable () -> Unit = {
        SectionTitle("导入插件")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                Text(
                    "选择已有的 *.plugin.yaml 认证插件文件导入，导入后直接设为当前插件，无需重新探测。",
                    fontSize = 12.sp,
                    color = scheme.onSurfaceContainerVariant,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        importPluginLauncher.launch(
                            arrayOf("text/plain", "text/yaml", "application/x-yaml", "text/*", "*/*")
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text("导入插件", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }

    val oneKeyBody: @Composable () -> Unit = {
        Text(
            "保持连接校园 WiFi，不需要抓包。程序会探测门户跳转、解析登录表单，自动生成登录请求和在线检测。",
            fontSize = 12.sp,
            color = scheme.onSurfaceContainerVariant,
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = { dialog = GenDialog.Credentials },
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            Text("一键探测并生成", fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        if (busy) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InfiniteProgressIndicator(Modifier.size(16.dp), color = scheme.primary)
                Spacer(Modifier.size(8.dp))
                Text("正在处理…", fontSize = 12.sp, color = scheme.onSurfaceContainerVariant)
            }
        }
        if (probeSummary.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            SectionDivider()
            Spacer(Modifier.height(10.dp))
            Text(
                probeSummary,
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = scheme.onSurfaceContainerVariant,
            )
        }
    }

    val priorityBody: @Composable () -> Unit = {
        Text(
            "认证时按顺序尝试：优先 POST/GET 的 HTTP 直连，失败后自动回退后台/前台 WebView。默认自动按此顺序生成。",
            fontSize = 12.sp,
            color = scheme.onSurfaceContainerVariant,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PriorityChip("自动", priorityMode == "heuristic") { priorityMode = "heuristic" }
            PriorityChip("HTTP 优先", priorityMode == "http") { priorityMode = "http" }
            PriorityChip("WebView 优先", priorityMode == "webview") { priorityMode = "webview" }
            PriorityChip("仅 WebView", priorityMode == "webview_only") { priorityMode = "webview_only" }
        }
        Spacer(Modifier.height(8.dp))
        val order = resolveAuthOrder(priorityMode, authHint)
        val desc = when {
            order == null -> "未探测到可自动解析的表单：不生成 auth.order（不可自动识别的门户标记为 unsupported）"
            else -> "将写入 order：" + order.joinToString(" → ") { com.luminaauth.plugin.AuthMethod.label(it) }
        }
        Text(desc, fontSize = 10.sp, color = scheme.onSurfaceContainerVariant)
        if (priorityMode == "heuristic" && authHint?.note?.isNotBlank() == true) {
            Spacer(Modifier.height(3.dp))
            Text(authHint?.note.orEmpty(), fontSize = 10.sp, color = scheme.onSurfaceContainerVariant)
        }
    }

    val manualBody: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (manualExpanded) "填写登录页或完整 GET 登录接口" else "备用方式：登录页解析 / 手动接口",
                    fontSize = 12.sp,
                    color = scheme.onSurface,
                )
                AnimatedVisibility(
                    visible = !manualExpanded,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Text(
                        "已经自动识别时可以不用填。",
                        fontSize = 10.sp,
                        color = scheme.onSurfaceContainerVariant,
                    )
                }
            }
            Spacer(Modifier.size(8.dp))
            SmallAction(
                if (manualExpanded) "收起" else "展开",
                onClick = { manualExpanded = !manualExpanded },
            )
        }
        AnimatedVisibility(
            visible = manualExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column {
                Spacer(Modifier.height(10.dp))
                SectionDivider()
                Spacer(Modifier.height(10.dp))
                Text(
                    "填登录页面地址会自动解析表单；也可以粘贴一条完整 GET 登录接口，账号密码可以保留抓包原值，也可以换成 \${username} / \${password} 占位。",
                    fontSize = 12.sp,
                    color = scheme.onSurfaceContainerVariant,
                )
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = manualUrl,
                    onValueChange = { manualUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = "登录页面或登录接口 URL",
                )
                Spacer(Modifier.height(8.dp))
                TextButton(
                    "解析这个地址",
                    onClick = { runManualDetect() },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                )
            }
        }
    }

    val pageContent: LazyListScope.() -> Unit = {
        // OOBE 保留导入插件入口；主界面「生成」页不显示导入（导入在高级设置里）
        if (oobeBasicSettings) {
            item(key = "oobe_import") { importCardContent() }
        }
        // 一键生成 / 优先方式 / 手动填写登录地址合并为同一张卡片；
        // 开始处理后才把优先方式与手动地址收起，结果区仍按原来的独立卡片从上往下展开
        item(key = "generator_merged") {
            SectionTitle("一键生成")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                    oneKeyBody()
                    AnimatedVisibility(
                        visible = generatorOptionsVisible,
                        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
                    ) {
                        Column {
                            Spacer(Modifier.height(14.dp))
                            SectionDivider()
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "优先方式",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                            )
                            Spacer(Modifier.height(8.dp))
                            priorityBody()
                            Spacer(Modifier.height(14.dp))
                            SectionDivider()
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "手动填写登录地址",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                            )
                            Spacer(Modifier.height(8.dp))
                            manualBody()
                        }
                    }
                }
            }
        }

        if (analysis != null) {
            item {
                ResultReveal(resultExpanded) {
                SectionTitle("登录配置")
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        RequestSummary(
                            method = login?.method,
                            endpoint = login?.let { it.host + it.path },
                            index = login?.index ?: -1,
                            actionLabel = if (login == null) "选择" else "更换",
                            onAction = { dialog = GenDialog.Pick(forCheck = false, showAll = false) },
                        )
                        val fields = login?.fieldPairs().orEmpty()
                            .sortedByDescending {
                                maxOf(it.usernameScore, it.passwordScore)
                            }
                        when {
                            login == null -> {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "还没有选择登录请求；点右侧「选择」从识别结果里挑一条真正提交账号密码的请求。",
                                    fontSize = 11.sp,
                                    color = scheme.onSurfaceContainerVariant,
                                )
                            }
                            fields.isEmpty() -> {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "这条请求没有可映射的参数，换一条带账号密码的请求。",
                                    fontSize = 11.sp,
                                    color = scheme.onSurfaceContainerVariant,
                                )
                            }
                            else -> {
                                Spacer(Modifier.height(12.dp))
                                SectionDivider()
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "字段映射",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSurface,
                                )
                                Spacer(Modifier.height(4.dp))
                                fields.take(14).forEach { f ->
                                    FieldMappingRow(
                                        key = f.key,
                                        displayValue = if (f.passwordScore >= 40) "••••••"
                                        else f.value.take(28).ifBlank { "（空）" },
                                        userSelected = userKey.equals(f.key, true),
                                        passSelected = passKey.equals(f.key, true),
                                        onUser = { userKey = f.key },
                                        onPass = { passKey = f.key },
                                    )
                                }
                            }
                        }
                    }
                }
                }
            }

            item {
                ResultReveal(resultExpanded) {
                SectionTitle("检测配置")
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        RequestSummary(
                            method = check?.method,
                            endpoint = check?.let { it.host + it.path },
                            index = check?.index ?: -1,
                            actionLabel = if (check == null) "选择" else "更换",
                            onAction = { dialog = GenDialog.Pick(forCheck = true, showAll = false) },
                        )
                        if (check == null) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "缺少检测请求，插件无法判断在线状态；请选择一条独立的 GET/心跳请求。",
                                fontSize = 11.sp,
                                color = scheme.onSurfaceContainerVariant,
                            )
                        } else {
                            if (check.onlineStatus.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "状态码判定",
                                            fontSize = 11.sp,
                                            color = scheme.onSurface,
                                        )
                                        Text(
                                            "在线 ${check.onlineStatus.joinToString("/")} · 离线 ${check.offlineStatus.joinToString("/")}",
                                            fontSize = 10.sp,
                                            color = scheme.onSurfaceContainerVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    SmallAction(
                                        if (statusCheckEnabled) "改关键字" else "恢复状态码",
                                        onClick = { statusCheckEnabled = !statusCheckEnabled },
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            SectionDivider()
                            Spacer(Modifier.height(10.dp))
                            TextField(
                                value = onlineKeyword,
                                onValueChange = { onlineKeyword = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = if (statusCheckEnabled && check.onlineStatus.isNotEmpty()) {
                                    "在线判定包含（状态码检测时可空）"
                                } else {
                                    "在线判定包含（当前必填）"
                                },
                            )
                            Spacer(Modifier.height(8.dp))
                            TextField(
                                value = offlineKeyword,
                                onValueChange = { offlineKeyword = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = if (statusCheckEnabled && check.offlineStatus.isNotEmpty()) {
                                    "离线判定包含（状态码检测时可空）"
                                } else {
                                    "离线判定包含（当前必填）"
                                },
                            )
                        }
                    }
                }
                }
            }

            item {
                ResultReveal(resultExpanded) {
                SectionTitle("插件信息")
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        TextField(
                            value = ssid,
                            onValueChange = { ssid = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "校园网 SSID",
                        )
                        Spacer(Modifier.height(10.dp))
                        TextField(
                            value = pluginName,
                            onValueChange = { pluginName = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "插件名称",
                        )
                        Spacer(Modifier.height(10.dp))
                        TextField(
                            value = successKeyword,
                            onValueChange = { successKeyword = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "登录成功包含（可空）",
                        )
                    }
                }
                }
            }

            item {
                ResultReveal(resultExpanded) {
                SectionTitle("运营商映射")
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        Text(
                            "自动识别到的运营商可在这里增删；账号需要 @后缀 时打开下面开关，插件会生成 ${'$'}{isp} 模板并在主页显示运营商栏。",
                            fontSize = 12.sp,
                            color = scheme.onSurfaceContainerVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        if (ispChoices.isEmpty()) {
                            Text(
                                "未识别到运营商。可手动添加，例如 telecom / 中国电信。",
                                fontSize = 11.sp,
                                color = scheme.onSurfaceContainerVariant,
                            )
                        } else {
                            ispChoices.forEachIndexed { index, item ->
                                if (index > 0) {
                                    Spacer(Modifier.height(5.dp))
                                    SectionDivider()
                                }
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            item.label,
                                            fontSize = 13.sp,
                                            color = scheme.onSurface,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "@${item.id}",
                                            fontSize = 10.sp,
                                            color = scheme.onSurfaceContainerVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (item.default) {
                                        Text(
                                            "默认",
                                            fontSize = 10.sp,
                                            color = scheme.primary,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(scheme.primary.copy(alpha = 0.10f))
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    } else {
                                        SmallAction(
                                            "设为默认",
                                            onClick = {
                                                ispChoices = ispChoices.mapIndexed { i, e ->
                                                    e.copy(default = i == index)
                                                }
                                            },
                                        )
                                    }
                                    Spacer(Modifier.size(6.dp))
                                    SmallAction(
                                        "删除",
                                        destructive = true,
                                        onClick = {
                                            val left = ispChoices.filterIndexed { i, _ -> i != index }
                                            ispChoices = if (left.isEmpty()) left
                                            else if (left.none { it.default }) {
                                                listOf(left.first().copy(default = true)) + left.drop(1)
                                            } else left
                                            if (ispChoices.isEmpty()) ispInUsername = false
                                        },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        SectionDivider()
                        Spacer(Modifier.height(10.dp))
                        Text("手动添加 / 更新", fontSize = 11.sp, color = scheme.onSurfaceContainerVariant)
                        Spacer(Modifier.height(8.dp))
                        Text("后缀", fontSize = 11.sp, color = scheme.onSurface)
                        Spacer(Modifier.height(4.dp))
                        TextField(
                            value = ispIdDraft,
                            onValueChange = { ispIdDraft = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "如 telecom",
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("显示名", fontSize = 11.sp, color = scheme.onSurface)
                        Spacer(Modifier.height(4.dp))
                        TextField(
                            value = ispNameDraft,
                            onValueChange = { ispNameDraft = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "如 中国电信",
                        )
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            "添加 / 更新映射",
                            onClick = {
                                val id = ispIdDraft.trim().removePrefix("@").lowercase()
                                    .replace(Regex("[^a-z0-9_-]"), "")
                                if (id.isNotBlank()) {
                                    val name = ispNameDraft.trim().ifBlank { id }
                                    val list = ispChoices.toMutableList()
                                    val at = list.indexOfFirst { it.id.equals(id, true) }
                                    val entry = IspDef(
                                        id, name,
                                        default = if (at >= 0) list[at].default else list.isEmpty(),
                                    )
                                    if (at >= 0) list[at] = entry else list += entry
                                    if (list.none { it.default }) {
                                        list[0] = list[0].copy(default = true)
                                    }
                                    ispChoices = list
                                    ispIdDraft = ""
                                    ispNameDraft = ""
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        SectionDivider()
                        PreferenceSwitch(
                            title = "账号带 @运营商 后缀",
                            summary = "例如 user_account=,1,${'$'}{username}@${'$'}{isp}；没抓到 @后缀 时默认关闭，避免改坏账号",
                            icon = null,
                            checked = ispInUsername,
                            enabled = ispChoices.isNotEmpty(),
                            onCheckedChange = { ispInUsername = it },
                        )
                    }
                }
                }
            }

            item {
                ResultReveal(resultExpanded) {
                SectionTitle("YAML 预览")
                YamlPreviewCard()
                }
            }

            item {
                ResultReveal(resultExpanded) {
                Button(
                    onClick = { save() },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text("生成并保存插件", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                }
            }
        }

        // 有底部固定按钮栏时多留一段，保证「生成并保存插件」能完整滚到按钮上方
        item { Spacer(Modifier.height(if (bottomBar != null) 190.dp else 120.dp)) }
    }

    if (oobeBasicSettings) {
        OobePluginGenScaffold(
            onBack = onBack,
            overlay = pageOverlay,
            content = pageContent,
        )
    } else {
        CollapsingPage(
            title = "插件生成",
            onBack = onBack,
            overlay = pageOverlay,
            content = pageContent,
        )
    }
}


@Composable
private fun SectionDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
    )
}

/** 结果区出现时由顶部向下展开，避免识别完成后内容突然整块跳出。 */
@Composable
private fun ResultReveal(
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
    ) {
        content()
    }
}

/** 生成器界面「优先方式」→ auth.order；null 表示不写 auth 段（旧插件默认 [http]）。 */
private fun resolveAuthOrder(priorityMode: String, hint: HarPluginGenerator.AuthHint?): List<String>? =
    when (priorityMode) {
        "http" -> listOf(
            com.luminaauth.plugin.AuthMethod.HTTP,
            com.luminaauth.plugin.AuthMethod.WEBVIEW_HEADLESS,
            com.luminaauth.plugin.AuthMethod.WEBVIEW_ACTIVITY,
        )
        "webview" -> listOf(
            com.luminaauth.plugin.AuthMethod.WEBVIEW_HEADLESS,
            com.luminaauth.plugin.AuthMethod.HTTP,
            com.luminaauth.plugin.AuthMethod.WEBVIEW_ACTIVITY,
        )
        "webview_only" -> listOf(
            com.luminaauth.plugin.AuthMethod.WEBVIEW_HEADLESS,
            com.luminaauth.plugin.AuthMethod.WEBVIEW_ACTIVITY,
        )
        else -> hint?.order
    }

private fun resolveWebviewSpec(
    order: List<String>?,
    hint: HarPluginGenerator.AuthHint?,
    login: HarPluginGenerator.HarRequest?,
): HarPluginGenerator.WebviewGenSpec? {
    if (order == null || order.none { com.luminaauth.plugin.AuthMethod.isWebview(it) }) return null
    val base = hint?.webview
    val host = login?.host.orEmpty().lowercase()
    return HarPluginGenerator.WebviewGenSpec(
        loginPageUrl = base?.loginPageUrl.orEmpty(),
        allowedHosts = base?.allowedHosts?.ifEmpty { null } ?: listOfNotNull(host.ifEmpty { null }),
        usernameSelector = base?.usernameSelector
            ?: "input[autocomplete='username'], input[name*='user'], input[name*='account'], input[name*='uname'], input[type='email'], input[type='tel'], input[type='text'], input:not([type]), input[placeholder*='账号'], input[placeholder*='用户'], input[placeholder*='学号'], input[placeholder*='手机']",
        passwordSelector = base?.passwordSelector
            ?: "input[type='password'], input[autocomplete='current-password'], input[name*='pass'], input[name*='pwd']",
        submitSelector = base?.submitSelector ?: "button[type='submit'], input[type='submit']",
        waitForSelector = base?.waitForSelector.orEmpty(),
        iframeSelector = base?.iframeSelector.orEmpty(),
        failTexts = base?.failTexts ?: listOf("密码错误", "账号或密码错误", "验证码错误", "账号已被锁定"),
        captchaSelector = base?.captchaSelector
            ?: ".captcha, .slider-verify, .geetest_panel, .geetest_holder, .nc_wrapper, .nc-container",
        timeoutMs = base?.timeoutMs ?: 30000,
        retry = base?.retry ?: 1,
    )
}

@Composable
private fun PriorityChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(scheme.primary.copy(alpha = if (selected) 0.22f else 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 10.sp,
            color = if (selected) scheme.primary else scheme.onSurfaceContainerVariant,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun SmallAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
) {
    val scheme = MiuixTheme.colorScheme
    val accent = if (destructive) Color(0xFFEF4444) else scheme.primary
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(accent.copy(alpha = 0.10f))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 10.sp, color = accent, maxLines = 1)
    }
}

/** 登录/检测请求摘要：方法徽标 + endpoint，右侧只保留一个紧凑动作。 */
@Composable
private fun RequestSummary(
    method: String?,
    endpoint: String?,
    index: Int,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            if (method.isNullOrBlank() || endpoint.isNullOrBlank()) {
                Text(
                    "还没有选择请求",
                    fontSize = 13.sp,
                    color = scheme.onSurfaceContainerVariant,
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        method,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(scheme.primary.copy(alpha = 0.12f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        "#${if (index >= 0) index else "?"}",
                        fontSize = 10.sp,
                        color = scheme.onSurfaceContainerVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    endpoint,
                    fontSize = 12.sp,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.size(8.dp))
        SmallAction(actionLabel, onClick = onAction)
    }
}

@Composable
private fun FieldMappingRow(
    key: String,
    displayValue: String,
    userSelected: Boolean,
    passSelected: Boolean,
    onUser: () -> Unit,
    onPass: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                key,
                fontSize = 12.sp,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                displayValue,
                fontSize = 10.sp,
                color = scheme.onSurfaceContainerVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.size(6.dp))
        MappingChip("账号", selected = userSelected, onClick = onUser)
        Spacer(Modifier.size(4.dp))
        MappingChip("密码", selected = passSelected, onClick = onPass)
    }
}

@Composable
private fun MappingChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MiuixTheme.colorScheme
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (selected) scheme.primary.copy(alpha = 0.16f)
                else scheme.surfaceContainer,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 10.sp,
            color = if (selected) scheme.primary else scheme.onSurfaceContainerVariant,
        )
    }
}

/**
 * YAML 预览独立成子组合：预览依赖 ssid/节点名/关键字等大量状态，
 * 放在页面根部会让每次输入都重组整页；这里只让预览卡片自己重组，
 * 并在 220ms 防抖后把 buildYaml 放到 Default 线程。
 */
@Composable
private fun YamlPreviewCard() {
    val scheme = MiuixTheme.colorScheme
    val previewScrollState = rememberScrollState()
    var analysis by GenSession.analysis
    var loginIndex by GenSession.loginIndex
    var checkIndex by GenSession.checkIndex
    var userKey by GenSession.userKey
    var passKey by GenSession.passKey
    var successKeyword by GenSession.successKeyword
    var onlineKeyword by GenSession.onlineKeyword
    var offlineKeyword by GenSession.offlineKeyword
    var ssid by GenSession.ssid
    var pluginName by GenSession.pluginName
    var pluginId by GenSession.pluginId
    var statusCheckEnabled by GenSession.statusCheckEnabled
    var ispChoices by GenSession.ispChoices
    var ispInUsername by GenSession.ispInUsername
    var authHint by GenSession.authHint
    var priorityMode by GenSession.priorityMode
    var preview by remember { mutableStateOf("") }
    var building by remember { mutableStateOf(false) }
    // Analysis 内含几十条请求和响应文本，直接作为 key 会做深比较；
    // 这里用对象身份作为“换了一份分析结果”的信号，避免预览刷新时反复遍历大对象。
    val analysisToken = analysis?.let { System.identityHashCode(it) } ?: 0

    LaunchedEffect(
        analysisToken, loginIndex, checkIndex, userKey, passKey,
        successKeyword, onlineKeyword, offlineKeyword, ssid, pluginName, pluginId,
        statusCheckEnabled, ispChoices, ispInUsername, authHint, priorityMode,
    ) {
        val a = analysis
        val login = a?.all?.firstOrNull { it.index == loginIndex }
        val check = a?.all?.firstOrNull { it.index == checkIndex }
        if (login == null || check == null || pluginId.isBlank()) {
            building = false
            preview = ""
            return@LaunchedEffect
        }
        building = true
        delay(220)
        val loginForBuild = HarPluginGenerator.withIspSuffix(
            login,
            userKey,
            ispInUsername && ispChoices.isNotEmpty(),
        )
        val effectiveCheck = if (statusCheckEnabled) check else check.copy(
            onlineStatus = emptyList(),
            offlineStatus = emptyList(),
        )
        // 预览也在进入后台线程前固化 auth/fallback 配置，避免工作线程读 Compose 状态。
        val previewAuthOrder = resolveAuthOrder(priorityMode, authHint)
        val previewManualRequired = authHint?.manualRequired == true || loginForBuild.captchaValue.isNotBlank()
        val previewWebview = resolveWebviewSpec(previewAuthOrder, authHint, loginForBuild)
        preview = withContext(Dispatchers.Default) {
            runCatching {
                HarPluginGenerator.buildYaml(
                    HarPluginGenerator.BuildSpec(
                        pluginId = pluginId,
                        pluginName = pluginName.ifBlank { "校园网自动插件" },
                        description = when (a.origin) {
                            "auto" -> "一键探测自动生成"
                            "manual" -> "手动地址生成"
                            else -> "由导入会话自动生成"
                        },
                        ssid = ssid,
                        login = loginForBuild,
                        check = effectiveCheck,
                        usernameKey = userKey,
                        passwordKey = passKey,
                        successKeyword = successKeyword,
                        onlineKeyword = onlineKeyword,
                        offlineKeyword = offlineKeyword,
                        isps = ispChoices,
                        authOrder = previewAuthOrder,
                        manualRequired = previewManualRequired,
                        webview = previewWebview,
                    )
                )
            }.getOrElse { "// 预览生成失败：${it.message}" }
        }
        building = false
    }

    Card(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(previewScrollState)
                    .padding(14.dp),
            ) {
                when {
                    preview.isNotBlank() -> {
                        SelectionContainer {
                            Text(
                                preview,
                                fontSize = 10.sp,
                                lineHeight = 14.sp,
                                fontFamily = MiSansFontFamily,
                                color = scheme.onSurface,
                            )
                        }
                    }
                    building -> Text(
                        "正在生成预览…",
                        fontSize = 12.sp,
                        color = scheme.onSurfaceContainerVariant,
                    )
                    else -> Text(
                        "选好登录 / 检测请求后这里生成 YAML。",
                        fontSize = 12.sp,
                        color = scheme.onSurfaceContainerVariant,
                    )
                }
            }
            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(previewScrollState),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight(),
            )
        }
    }
}

/** 日志/界面里不要把 query 里的密码原值显示出来。 */
private fun safeEndpoint(url: String): String = url.replace(
    Regex("(?i)(password|passwd|pwd|user_password|user_account)=([^&]*)"),
    "$1=***",
)

/** 插件生成页的跨页会话状态；进程存活期间保留，重新探测即覆盖。 */

@Composable
private fun CredentialPrompt(
    initialUser: String,
    onCancel: () -> Unit,
    onStart: (String, String) -> Unit,
) {
    var user by remember { mutableStateOf(initialUser) }
    var pass by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth()) {
        Text(
            "账号只用于本次登录校验，不会写入插件或日志。若学校有连续失败锁定策略，建议先确认当前未认证后再继续。",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
        )
        Spacer(Modifier.height(10.dp))
        TextField(
            value = user,
            onValueChange = { user = it },
            modifier = Modifier.fillMaxWidth(),
            label = "用户名 / 学号",
        )
        Spacer(Modifier.height(8.dp))
        TextField(
            value = pass,
            onValueChange = { pass = it },
            modifier = Modifier.fillMaxWidth(),
            label = "密码",
            visualTransformation = PasswordVisualTransformation(),
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton("取消", onClick = onCancel, modifier = Modifier.weight(1f))
            Button(
                onClick = { onStart(user.trim(), pass) },
                modifier = Modifier.weight(1f),
                enabled = user.isNotBlank() && pass.isNotBlank(),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text("开始识别", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

private object GenSession {
    val analysis = mutableStateOf<HarPluginGenerator.Analysis?>(null)
    val fileName = mutableStateOf("")
    val pluginId = mutableStateOf("")
    val loginIndex = mutableIntStateOf(-1)
    val checkIndex = mutableIntStateOf(-1)
    val userKey = mutableStateOf("")
    val passKey = mutableStateOf("")
    val successKeyword = mutableStateOf("")
    val onlineKeyword = mutableStateOf("")
    val offlineKeyword = mutableStateOf("")
    val ssid = mutableStateOf("")
    val pluginName = mutableStateOf("")
    val manualUrl = mutableStateOf("")
    val probeSummary = mutableStateOf("")
    val statusCheckEnabled = mutableStateOf(true)
    val ispChoices = mutableStateOf<List<IspDef>>(emptyList())
    val ispInUsername = mutableStateOf(false)
    val validationSummary = mutableStateOf("")
    val authHint = mutableStateOf<HarPluginGenerator.AuthHint?>(null)
    val priorityMode = mutableStateOf("heuristic")
}
