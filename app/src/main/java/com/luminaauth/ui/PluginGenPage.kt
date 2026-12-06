package com.luminaauth.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminaauth.LogBuffer
import com.luminaauth.PrefUtils
import com.luminaauth.plugin.IspDef
import com.luminaauth.plugin.PluginManager
import com.luminaauth.ui.glass.CollapsingPage
import com.luminaauth.ui.glass.GlassAlertDialog
import com.luminaauth.ui.glass.PreferenceSwitch
import com.luminaauth.ui.glass.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 页面内的 Miuix 对话框状态。 */
private sealed interface GenDialog {
    data class Message(val title: String, val summary: String) : GenDialog
    data class Pick(val forCheck: Boolean, val showAll: Boolean) : GenDialog
    /** 一键解析前填写账号密码；密码只留在本次校验的内存里。 */
    data object Credentials : GenDialog
}

@Composable
internal fun PluginGenPage(onPluginSaved: () -> Unit) {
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
    var ispIdDraft by remember { mutableStateOf("") }
    var ispNameDraft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<GenDialog?>(null) }
    // 关闭时 dialog 先变 null，再用上一份内容播滑出，避免滑出过程中变成空白框
    var lastDialog by remember { mutableStateOf<GenDialog?>(null) }
    LaunchedEffect(dialog) { if (dialog != null) lastDialog = dialog }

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
            if (result.notes.isNotEmpty()) append("\n").append(result.notes.joinToString("；"))
        }
        LogBuffer.add("PLUGIN", "portal detect source=$source login=${result.method} ${safeEndpoint(result.loginUrl)}")
    }

    fun runAutoDetect(loginUser: String, loginPass: String) {
        if (busy) return
        val priorIsps = ispChoices
        val priorSuffix = ispInUsername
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
                dialog = GenDialog.Message(
                    "没有自动识别到登录页",
                    (it.message ?: it.javaClass.simpleName) +
                        "\n\n请确认连着校园 WiFi、当前未认证；也可以展开上面「手动填写登录地址」粘贴登录页面地址。",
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
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { PortalAutoDetector.fromManualUrl(context, raw) }
            }
            busy = false
            result.onSuccess { d ->
                applyDiscovery(d, "手动地址")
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
                dialog = GenDialog.Message(
                    "地址解析失败",
                    (it.message ?: it.javaClass.simpleName) +
                        "\n\n如果这是 POST 登录接口，建议直接填登录页面地址让程序解析表单。",
                )
            }
        }
    }

    val preview = remember(
        analysis, loginIndex, checkIndex, userKey, passKey,
        successKeyword, onlineKeyword, offlineKeyword, ssid, pluginName, pluginId,
        statusCheckEnabled, ispChoices, ispInUsername,
    ) {
        if (loginForBuild == null || effectiveCheck == null || pluginId.isBlank()) {
            ""
        } else {
            runCatching {
                HarPluginGenerator.buildYaml(
                    HarPluginGenerator.BuildSpec(
                        pluginId = pluginId,
                        pluginName = pluginName.ifBlank { "校园网自动插件" },
                        description = when (analysis?.origin) {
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
                    )
                )
            }.getOrElse { "// 预览生成失败：${it.message}" }
        }
    }

    fun save() {
        if (busy) return
        val a = analysis
        val l = loginForBuild
        val c = effectiveCheck
        when {
            a == null -> { dialog = GenDialog.Message("还没有识别", "先点「一键探测并生成」，或在下面手动填写登录地址。"); return }
            l == null -> { dialog = GenDialog.Message("缺少登录请求", "在「登录请求」里选择真正提交账号密码的那一条。"); return }
            c == null -> { dialog = GenDialog.Message("缺少检测请求", "需要一个用于判断在线状态的 GET/POST 请求。"); return }
            ssid.isBlank() -> { dialog = GenDialog.Message("缺少 SSID", "填写这个校园网的 WiFi 名称，多个用逗号分隔。"); return }
            userKey.isBlank() || passKey.isBlank() -> { dialog = GenDialog.Message("字段没对上", "在「字段映射」里指定哪个参数是账号、哪个是密码。"); return }
            userKey.equals(passKey, true) -> { dialog = GenDialog.Message("字段冲突", "账号和密码不能是同一个参数。"); return }
            l.fieldPairs().none { it.key.equals(userKey, true) } ->
                { dialog = GenDialog.Message("账号字段不存在", "选中的登录请求里没有「$userKey」这个参数，重新在字段映射里点一下。"); return }
            l.fieldPairs().none { it.key.equals(passKey, true) } ->
                { dialog = GenDialog.Message("密码字段不存在", "选中的登录请求里没有「$passKey」这个参数，重新在字段映射里点一下。"); return }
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
        val captcha = l.captchaValue.ifBlank { null }
        if (captcha != null) {
            dialog = GenDialog.Message(
                "这条登录带验证码",
                "请求里有非空的验证码参数「${captcha.take(12)}」，每次登录都会变，插件没法自动重放。这种校园网需要学校提供免验证码接口，或改用其他认证方式。",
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
        busy = true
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
                dialog = GenDialog.Message("保存失败", it.message ?: it.javaClass.simpleName)
            }
        }
    }

    CollapsingPage(
        title = "插件生成",
        overlay = {
            val current = dialog
            val render = current ?: lastDialog
            GlassAlertDialog(
                show = current != null,
                slideDownOnDismiss = true,
                title = when (render) {
                    is GenDialog.Message -> render.title
                    is GenDialog.Pick -> if (render.forCheck) "选择检测请求" else "选择登录请求"
                    is GenDialog.Credentials -> "填写登录账号"
                    null -> ""
                },
                summary = when (render) {
                    is GenDialog.Message -> render.summary
                    is GenDialog.Pick -> "分数只作参考，点一条即选中"
                    is GenDialog.Credentials ->
                        "会先用一次 12 位随机凭据确认失败页，再用真实账号提交校验；密码不会保存。"
                    null -> ""
                },
                onDismissRequest = { dialog = null },
            ) {
                when (render) {
                    is GenDialog.Message -> {
                        TextButton("知道了", onClick = { dialog = null }, modifier = Modifier.fillMaxWidth())
                    }
                    is GenDialog.Credentials -> {
                        CredentialPrompt(
                            initialUser = PrefUtils.loadConfig(context)?.getOrNull(0).orEmpty(),
                            onCancel = { dialog = null },
                            onStart = { user, pass ->
                                dialog = null
                                runAutoDetect(user.trim(), pass)
                            },
                        )
                    }
                    is GenDialog.Pick -> {
                        val rawSource = if (render.forCheck) {
                            if (render.showAll) analysis?.all.orEmpty()
                            else analysis?.checkCandidates?.map { it.request }.orEmpty()
                        } else {
                            if (render.showAll) analysis?.all.orEmpty()
                            else analysis?.loginCandidates?.map { it.request }.orEmpty()
                        }
                        // “全部请求”按相关度排，避免真正的登录请求排在 80 条之后根本翻不到
                        val source = if (render.showAll) {
                            rawSource.sortedByDescending {
                                if (render.forCheck) HarPluginGenerator.checkScore(it)
                                else HarPluginGenerator.loginScore(it)
                            }
                        } else rawSource
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 340.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            source.take(80).forEach { req ->
                                val selected = if (render.forCheck) req.index == checkIndex else req.index == loginIndex
                                Column(
                                    Modifier
                                        .fillMaxWidth()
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
                                Text(
                                    "这里没有可选项，试试「显示全部请求」。",
                                    fontSize = 12.sp,
                                    color = scheme.onSurfaceContainerVariant,
                                )
                            }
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
        },
    ) {
        item {
            SectionTitle("一键生成")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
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
                    if (probeSummary.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(probeSummary, fontSize = 11.sp, color = scheme.onSurfaceContainerVariant)
                    }
                }
            }
        }

        item {
            SectionTitle("运营商映射")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                    Text(
                        "自动识别到的运营商可在这里增删；账号需要 @后缀 时打开下面开关，插件会生成 ${'$'}{isp} 模板并在主页显示运营商栏。",
                        fontSize = 12.sp,
                        color = scheme.onSurfaceContainerVariant,
                    )
                    if (ispChoices.isEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "未识别到运营商。可手动添加，例如 telecom / 中国电信。",
                            fontSize = 11.sp,
                            color = scheme.onSurfaceContainerVariant,
                        )
                    }
                    ispChoices.forEachIndexed { index, item ->
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${item.label}  @${item.id}",
                                    fontSize = 12.sp,
                                    color = scheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.default) {
                                    Text("默认", fontSize = 10.sp, color = scheme.primary)
                                }
                            }
                            if (!item.default) {
                                TextButton(
                                    "设为默认",
                                    onClick = {
                                        ispChoices = ispChoices.mapIndexed { i, e ->
                                            e.copy(default = i == index)
                                        }
                                    },
                                )
                            }
                            TextButton(
                                "删除",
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
                    Spacer(Modifier.height(8.dp))
                    TextField(
                        value = ispIdDraft,
                        onValueChange = { ispIdDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "运营商后缀（如 telecom）",
                    )
                    Spacer(Modifier.height(8.dp))
                    TextField(
                        value = ispNameDraft,
                        onValueChange = { ispNameDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "显示名称（如 中国电信）",
                    )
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

        item {
            SectionTitle("手动填写登录地址")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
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

        if (busy) {
            item {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    InfiniteProgressIndicator(Modifier.size(16.dp), color = scheme.primary)
                    Text(" 正在处理…", fontSize = 12.sp, color = scheme.onSurfaceContainerVariant)
                }
            }
        }

        if (analysis != null) {
            item {
                SectionTitle("登录请求")
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        Text(
                            login?.let { "${it.method} ${it.host}${it.path}" } ?: "未选择",
                            fontSize = 12.sp,
                            color = scheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(6.dp))
                        TextButton(
                            "更换（${if (login == null) "当前未选" else "已选 #${login.index}"}）",
                            onClick = { dialog = GenDialog.Pick(forCheck = false, showAll = false) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            item {
                SectionTitle("字段映射")
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                        val fields = login?.fieldPairs().orEmpty()
                            .sortedByDescending {
                                maxOf(
                                    it.usernameScore,
                                    it.passwordScore,
                                )
                            }
                        if (fields.isEmpty()) {
                            Text(
                                "这条请求没有可映射的参数，换一条带账号密码的请求。",
                                fontSize = 12.sp,
                                color = scheme.onSurfaceContainerVariant,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                        fields.take(14).forEach { f ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.key, fontSize = 12.sp, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (f.passwordScore >= 40) "••••••"
                                        else f.value.take(28).ifBlank { "（空）" },
                                        fontSize = 10.sp,
                                        color = scheme.onSurfaceContainerVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                TextButton(
                                    if (userKey.equals(f.key, true)) "账号✓" else "设为账号",
                                    onClick = { userKey = f.key },
                                )
                                TextButton(
                                    if (passKey.equals(f.key, true)) "密码✓" else "设为密码",
                                    onClick = { passKey = f.key },
                                )
                            }
                        }
                    }
                }
            }

            item {
                SectionTitle("检测请求")
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        Text(
                            check?.let { "${it.method} ${it.host}${it.path}" } ?: "未选择（缺少它插件无法判断在线状态）",
                            fontSize = 12.sp,
                            color = scheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(6.dp))
                        TextButton(
                            "更换检测请求",
                            onClick = { dialog = GenDialog.Pick(forCheck = true, showAll = false) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (check != null && check.onlineStatus.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "状态码判定：在线 ${check.onlineStatus.joinToString("/")} · 离线 ${check.offlineStatus.joinToString("/")}",
                                fontSize = 11.sp,
                                color = scheme.onSurfaceContainerVariant,
                            )
                            TextButton(
                                if (statusCheckEnabled) "改用正文关键字" else "恢复状态码判定",
                                onClick = { statusCheckEnabled = !statusCheckEnabled },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        TextField(
                            value = onlineKeyword,
                            onValueChange = { onlineKeyword = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = if (statusCheckEnabled && check?.onlineStatus?.isNotEmpty() == true) {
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
                            label = if (statusCheckEnabled && check?.offlineStatus?.isNotEmpty() == true) {
                                "离线判定包含（状态码检测时可空）"
                            } else {
                                "离线判定包含（当前必填）"
                            },
                        )
                    }
                }
            }

            item {
                SectionTitle("插件信息")
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        TextField(
                            value = ssid,
                            onValueChange = { ssid = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "校园网 SSID",
                        )
                        Spacer(Modifier.height(8.dp))
                        TextField(
                            value = pluginName,
                            onValueChange = { pluginName = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "插件名称",
                        )
                        Spacer(Modifier.height(8.dp))
                        TextField(
                            value = successKeyword,
                            onValueChange = { successKeyword = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "登录成功包含（可空）",
                        )
                    }
                }
            }

            item {
                SectionTitle("YAML 预览")
                Card(Modifier.fillMaxWidth()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                    ) {
                        if (preview.isBlank()) {
                            Text("选好登录 / 检测请求后这里生成 YAML。", fontSize = 12.sp, color = scheme.onSurfaceContainerVariant)
                        } else {
                            SelectionContainer {
                                Text(
                                    preview,
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = scheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            item {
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

        item { Spacer(Modifier.height(120.dp)) }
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
}
