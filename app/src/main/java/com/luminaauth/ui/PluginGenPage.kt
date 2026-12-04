package com.luminaauth.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminaauth.LogBuffer
import com.luminaauth.PrefUtils
import com.luminaauth.plugin.PluginManager
import com.luminaauth.ui.glass.CollapsingPage
import com.luminaauth.ui.glass.GlassAlertDialog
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
    var busy by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<GenDialog?>(null) }
    // 关闭时 dialog 先变 null，再用上一份内容播滑出，避免滑出过程中变成空白框
    var lastDialog by remember { mutableStateOf<GenDialog?>(null) }
    LaunchedEffect(dialog) { if (dialog != null) lastDialog = dialog }

    val login = analysis?.all?.firstOrNull { it.index == loginIndex }
    val check = analysis?.all?.firstOrNull { it.index == checkIndex }

    fun applyAutoSelection(result: HarPluginGenerator.Analysis) {
        val bestLogin = result.loginCandidates.firstOrNull()?.request
        loginIndex = bestLogin?.index ?: -1
        userKey = bestLogin?.let { HarPluginGenerator.bestUsernameKey(it) }.orEmpty()
        passKey = bestLogin?.let { HarPluginGenerator.bestPasswordKey(it) }.orEmpty()
        successKeyword = HarPluginGenerator.detectSuccess(bestLogin?.responseText)

        val bestCheck = result.checkCandidates.firstOrNull {
            it.request.index != loginIndex && it.request.scheme == "http"
        }?.request
            ?: result.checkCandidates.firstOrNull { it.request.index != loginIndex }?.request
        checkIndex = bestCheck?.index ?: -1
        val (online, offline) = HarPluginGenerator.detectOnlineOffline(bestCheck?.responseText)
        onlineKeyword = online
        offlineKeyword = offline

        if (ssid.isBlank()) ssid = PrefUtils.getSsidArray(context).firstOrNull()?.trim().orEmpty()
        pluginName = fileName.substringBeforeLast('.').ifBlank { "HAR 自动插件" }
        pluginId = HarPluginGenerator.newId()
        if (bestLogin != null && bestLogin.method == "GET" &&
            HarPluginGenerator.bestPasswordKey(bestLogin) != null
        ) {
            dialog = GenDialog.Message(
                "GET 登录会暴露密码",
                "这条登录把密码放在 URL 查询串里，代理日志、浏览器历史都会留下明文。确认学校系统确实如此再继续。",
            )
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = queryName(context, uri)
                    val text = readText(context, uri)
                    val a = HarPluginGenerator.analyze(text)
                    name to a
                }
            }
            busy = false
            result.onSuccess { (name, a) ->
                fileName = name
                analysis = a
                applyAutoSelection(a)
                LogBuffer.add("PLUGIN", "har parsed entries=${a.entries} usable=${a.usable} login=${a.loginCandidates.size}")
                if (a.loginCandidates.isEmpty()) {
                    dialog = GenDialog.Message(
                        "没认出登录请求",
                        "已解析 ${a.usable} 条请求，但没有找到同时带账号和密码的提交。可以在「登录请求」里点「更换」，切到全部请求手动挑一条。",
                    )
                }
            }.onFailure {
                dialog = GenDialog.Message("HAR 解析失败", it.message ?: it.javaClass.simpleName)
            }
        }
    }

    val preview = remember(
        analysis, loginIndex, checkIndex, userKey, passKey,
        successKeyword, onlineKeyword, offlineKeyword, ssid, pluginName, pluginId,
    ) {
        if (login == null || check == null || pluginId.isBlank()) {
            ""
        } else {
            runCatching {
                HarPluginGenerator.buildYaml(
                    HarPluginGenerator.BuildSpec(
                        pluginId = pluginId,
                        pluginName = pluginName.ifBlank { "HAR 自动插件" },
                        description = "由 HAR 自动生成：$fileName",
                        ssid = ssid,
                        login = login,
                        check = check,
                        usernameKey = userKey,
                        passwordKey = passKey,
                        successKeyword = successKeyword,
                        onlineKeyword = onlineKeyword,
                        offlineKeyword = offlineKeyword,
                    )
                )
            }.getOrElse { "// 预览生成失败：${it.message}" }
        }
    }

    fun save() {
        if (busy) return
        val a = analysis
        val l = login
        val c = check
        when {
            a == null -> { dialog = GenDialog.Message("还没有导入", "先选择一个 HAR 文件。"); return }
            l == null -> { dialog = GenDialog.Message("缺少登录请求", "在「登录请求」里选择真正提交账号密码的那一条。"); return }
            c == null -> { dialog = GenDialog.Message("缺少检测请求", "需要一个用于判断在线状态的 GET/POST 请求。"); return }
            ssid.isBlank() -> { dialog = GenDialog.Message("缺少 SSID", "填写这个校园网的 WiFi 名称，多个用逗号分隔。"); return }
            userKey.isBlank() || passKey.isBlank() -> { dialog = GenDialog.Message("字段没对上", "在「字段映射」里指定哪个参数是账号、哪个是密码。"); return }
            userKey.equals(passKey, true) -> { dialog = GenDialog.Message("字段冲突", "账号和密码不能是同一个参数。"); return }
            l.fieldPairs().none { it.key.equals(userKey, true) } ->
                { dialog = GenDialog.Message("账号字段不存在", "选中的登录请求里没有「$userKey」这个参数，重新在字段映射里点一下。"); return }
            l.fieldPairs().none { it.key.equals(passKey, true) } ->
                { dialog = GenDialog.Message("密码字段不存在", "选中的登录请求里没有「$passKey」这个参数，重新在字段映射里点一下。"); return }
            onlineKeyword.isBlank() -> { dialog = GenDialog.Message("缺少在线判定", "检测响应里没找到可用的在线标志。换一条能返回在线状态的检测请求，或手动填响应里的关键字。"); return }
            offlineKeyword.isBlank() -> { dialog = GenDialog.Message("缺少离线判定", "插件必须能区分在线和离线：检测响应里没找到离线标志。换一条检测请求，或手动填离线时响应的关键字。"); return }
            l.scheme == "https" -> { dialog = GenDialog.Message("不支持 https", "内置 HTTP 引擎只支持 http，这条登录请求是 https，生成后无法使用。"); return }
            c.scheme == "https" -> { dialog = GenDialog.Message("不支持 https", "检测请求是 https，换一条 http 的检测请求。"); return }
            l.index == c.index -> { dialog = GenDialog.Message("请求冲突", "登录请求和检测请求不能是同一条。"); return }
        }
        val captcha = HarPluginGenerator.captchaValue(l)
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

        val warnings = HarPluginGenerator.loginConcerns(l, passKey)
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val existing = PluginManager.list(context).map { it.id }.toSet()
                    var id = pluginId
                    if (id.isBlank() || id in existing) id = HarPluginGenerator.newId()
                    var suffix = 2
                    while (id in existing) {
                        id = HarPluginGenerator.newId() + "-" + suffix
                        suffix++
                    }
                    val yaml = HarPluginGenerator.buildYaml(
                        HarPluginGenerator.BuildSpec(
                            pluginId = id,
                            pluginName = pluginName.ifBlank { "HAR 自动插件" },
                            description = "由 HAR 自动生成：$fileName",
                            ssid = ssid,
                            login = l,
                            check = c,
                            usernameKey = userKey,
                            passwordKey = passKey,
                            successKeyword = successKeyword,
                            onlineKeyword = onlineKeyword,
                            offlineKeyword = offlineKeyword,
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
                    null -> ""
                },
                summary = when (render) {
                    is GenDialog.Message -> render.summary
                    is GenDialog.Pick -> "分数只作参考，点一条即选中"
                    null -> ""
                },
                onDismissRequest = { dialog = null },
            ) {
                when (render) {
                    is GenDialog.Message -> {
                        TextButton("知道了", onClick = { dialog = null }, modifier = Modifier.fillMaxWidth())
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
                                                val (on, off) = HarPluginGenerator.detectOnlineOffline(req.responseText)
                                                onlineKeyword = on
                                                offlineKeyword = off
                                            } else {
                                                loginIndex = req.index
                                                userKey = HarPluginGenerator.bestUsernameKey(req).orEmpty()
                                                passKey = HarPluginGenerator.bestPasswordKey(req).orEmpty()
                                                successKeyword = HarPluginGenerator.detectSuccess(req.responseText)
                                            }
                                            dialog = if (!render.forCheck && req.method == "GET" &&
                                                HarPluginGenerator.bestPasswordKey(req) != null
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
            SectionTitle("导入")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                    Text(
                        "在浏览器里正常登录一次校园网，导出该会话的 HAR 文件（Chrome 开发者工具 → Network → 右键 → Save all as HAR）。",
                        fontSize = 12.sp,
                        color = scheme.onSurfaceContainerVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { picker.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text("选择 HAR 文件", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    if (fileName.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(fileName, fontSize = 12.sp, color = scheme.onSurface)
                    }
                    analysis?.let { a ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "共 ${a.entries} 条记录，可解析 ${a.usable} 条；登录候选 ${a.loginCandidates.size} 条，检测候选 ${a.checkCandidates.size} 条。",
                            fontSize = 11.sp,
                            color = scheme.onSurfaceContainerVariant,
                        )
                    }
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
                                    HarPluginGenerator.usernameScore(it.key),
                                    HarPluginGenerator.passwordScore(it.key),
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
                                        if (HarPluginGenerator.passwordScore(f.key) >= 40) "••••••"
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
                        Spacer(Modifier.height(6.dp))
                        TextField(
                            value = onlineKeyword,
                            onValueChange = { onlineKeyword = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "在线判定包含（必填）",
                        )
                        Spacer(Modifier.height(8.dp))
                        TextField(
                            value = offlineKeyword,
                            onValueChange = { offlineKeyword = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = "离线判定包含（必填）",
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

/** HAR 生成页的跨页会话状态；进程存活期间保留，重新导入即覆盖。 */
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
}

private fun queryName(context: Context, uri: Uri): String = try {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
} catch (t: Throwable) {
    null
} ?: "imported.har"

private fun readText(context: Context, uri: Uri): String {
    val input = context.contentResolver.openInputStream(uri)
        ?: throw IllegalArgumentException("无法打开所选文件")
    input.use { stream ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > HarPluginGenerator.MAX_HAR_BYTES) {
                throw IllegalArgumentException("HAR 超过 24MB，先在浏览器里过滤后重新导出")
            }
            out.write(buf, 0, n)
        }
        return String(out.toByteArray(), Charsets.UTF_8).removePrefix("\uFEFF")
    }
}
