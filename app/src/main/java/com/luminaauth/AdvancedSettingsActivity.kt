package com.luminaauth

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.io.File
import com.luminaauth.plugin.PluginLoader
import com.luminaauth.plugin.PluginManager
import com.luminaauth.plugin.PluginParseException
import com.luminaauth.plugin.PluginRuntime
import com.luminaauth.plugin.PluginSource
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextButton
import com.luminaauth.ui.glass.GlassAlertDialog
import com.luminaauth.ui.WifiSsidPickerDialog
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import com.luminaauth.theme.LuminaAuthTheme
import com.luminaauth.theme.LocalAppColors
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

class AdvancedSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LuminaAuthTheme {
                com.luminaauth.ui.glass.BarBlurHost(
                    enabled = top.yukonga.miuix.kmp.material.isRuntimeShaderSupported(),
                ) {
                    AdvancedSettingsScreen(
                        onBack = { finish() }
                    )
                }
            }
        }
    }
}

private fun getEffectiveAuthUrl(customInputUrl: String): String {
    return PluginRuntime.getEffectiveLoginUrl(AppContext.get(), customInputUrl)
}

@Composable
private fun AdvancedSettingsScreen(onBack: () -> Unit) {
    val appColors = LocalAppColors.current
    val lazyListState = rememberLazyListState()
    val ssidState = rememberTextFieldState()
    var customAuthUrl by rememberSaveable { mutableStateOf("") }
    var ssidList by remember { mutableStateOf(PrefUtils.getSsidList(AppContext.get()).split(",").filter { it.isNotBlank() }) }
    var showResetSsidDialog by remember { mutableStateOf(false) }
    // 扫描选 SSID 对话框：先确认定位权限，没授权就申请
    var showSsidPicker by remember { mutableStateOf(false) }
    val ssidScanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // 扫描结果以定位权限为准（安卓 13+ 还需要 NEARBY_WIFI_DEVICES，否则直接抛 SecurityException）
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION]
            ?: (ContextCompat.checkSelfPermission(
                AppContext.get(), Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED)
        if (granted) {
            showSsidPicker = true
        } else {
            Toast.makeText(AppContext.get(), "需要定位权限才能扫描 WiFi 列表", Toast.LENGTH_LONG).show()
        }
    }
    var showResetUrlDialog by remember { mutableStateOf(false) }
    // 插件导入/解析失败的详细原因：用底部对话框完整展示，Toast 装不下多行报错
    var pluginImportError by remember { mutableStateOf<String?>(null) }
    val deletingSsids = remember { mutableStateListOf<String>() }

    val refreshList = {
        ssidList = PrefUtils.getSsidList(AppContext.get()).split(",").filter { it.isNotBlank() }
    }

    // 通用按钮样式
    @Composable
    fun ActionButton(
        text: String,
        color: Color,
        onClick: () -> Unit,
        modifier: Modifier = Modifier
    ) {
        Box(
            modifier = modifier
                .height(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(color.copy(alpha = 0.12f))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Text(text, color = color, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
    }

    val pagerState = rememberPagerState(pageCount = { 2 })
    val scrollBehavior0 = MiuixScrollBehavior()
    val scrollBehavior1 = MiuixScrollBehavior()
    val scrollBehaviors = listOf(scrollBehavior0, scrollBehavior1)
    val coroutineScope = rememberCoroutineScope()

    val overlayContent: @Composable () -> Unit = {
    // 恢复 SSID 确认对话框（Miuix 原生 OverlayDialog）
    GlassAlertDialog(
        show = showResetSsidDialog,
        title = "确认恢复",
        summary = "确定要恢复默认 SSID 列表吗？当前自定义的 SSID 将被清除。",
        onDismissRequest = { showResetSsidDialog = false },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(
                text = "取消",
                onClick = { showResetSsidDialog = false },
                modifier = Modifier.weight(1f)
            )
            TextButton(
                text = "确定",
                               onClick = {
                    PrefUtils.resetSsidList(AppContext.get())
                    refreshList()
                    AuthGlobalState.setStatus(AuthStatus.NEED_AUTH)
                    showResetSsidDialog = false
                },
                modifier = Modifier.weight(1f)
            )
        }
    }

    // 恢复登录地址确认对话框（Miuix 原生 OverlayDialog）
    GlassAlertDialog(
        show = showResetUrlDialog,
        title = "确认恢复",
        summary = "确定要恢复默认登录地址吗？当前自定义的地址将被清除。",
        onDismissRequest = { showResetUrlDialog = false },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(
                text = "取消",
                onClick = { showResetUrlDialog = false },
                modifier = Modifier.weight(1f)
            )
            TextButton(
                text = "确定",
                onClick = {
                    PrefUtils.resetLoginUrl(AppContext.get())
                    customAuthUrl = ""
                    showResetUrlDialog = false
                },
                modifier = Modifier.weight(1f)
            )
        }
    }

    // 扫描选择 WiFi：Miuix 对话框 + Miuix 勾选框，12 秒自动刷新
    WifiSsidPickerDialog(
        show = showSsidPicker,
        existing = ssidList,
        onDismissRequest = { showSsidPicker = false },
        onConfirm = { picked ->
            picked.forEach { PrefUtils.addSsid(AppContext.get(), it) }
            refreshList()
            // SSID 列表变更：重新评估当前网络
            AuthGlobalState.setStatus(AuthStatus.NEED_AUTH)
            showSsidPicker = false
        },
    )

    // 插件导入失败详情对话框（Miuix 原生 OverlayDialog）
    GlassAlertDialog(
        show = pluginImportError != null,
        title = "插件导入失败",
        summary = pluginImportError ?: "",
        onDismissRequest = { pluginImportError = null },
    ) {
        TextButton(
            text = "关闭",
            onClick = { pluginImportError = null },
            modifier = Modifier.fillMaxWidth()
        )
    }
    }

    com.luminaauth.ui.glass.BarBlurHost(
        enabled = com.luminaauth.ui.glass.LocalBarBlurEnabled.current,
    ) {
        Scaffold(
            containerColor = MiuixTheme.colorScheme.surface,
            topBar = {
                com.luminaauth.ui.glass.GlassPageTopBar(
                    title = "高级设置",
                    scrollBehavior = scrollBehaviors[pagerState.currentPage],
                    onBack = onBack,
                    bottomContent = {
                        com.luminaauth.ui.glass.PageTabRow(
                            tabs = listOf("WiFi", "插件"),
                            selectedIndex = pagerState.currentPage,
                            onSelect = { page ->
                                coroutineScope.launch { pagerState.animateScrollToPage(page) }
                            },
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        )
                    },
                )
            },
        ) { topPadding ->
            com.luminaauth.ui.glass.BarBackdropContent(modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                    ) { page ->
                        val pageListState = rememberLazyListState()
                        val pageScrollBehavior = scrollBehaviors[page]
                        Box(Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = pageListState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .overScrollVertical()
                                    .nestedScroll(pageScrollBehavior.nestedScrollConnection),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    start = 16.dp,
                                    top = topPadding.calculateTopPadding() + 8.dp,
                                    end = 16.dp,
                                    bottom = 28.dp,
                                ),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (page == 0) {
            item {
                com.luminaauth.ui.glass.SectionTitle("WiFi")
                // 标题卡片
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(colorScheme.surfaceContainer, Color.Transparent)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colorScheme.primary.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(MiuixIcons.Link, contentDescription = "WiFi", tint = colorScheme.primary, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("目标 WiFi SSID 列表", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colorScheme.onSurface)
                            Text("连接到以下 WiFi 时自动认证", fontSize = 12.sp, color = colorScheme.onSurfaceContainerVariant)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))

                // 添加 SSID 卡片
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(colorScheme.surfaceContainer, Color.Transparent)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("添加新 SSID", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = colorScheme.onSurface)
                        Spacer(Modifier.height(12.dp))
                        // 原生 miuix TextField
                        TextField(
                            state = ssidState,
                            modifier = Modifier.fillMaxWidth(),
                            label = "WiFi 名称",
                            textStyle = TextStyle(color = colorScheme.onSurface, fontSize = 16.sp),
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ActionButton(
                                text = "添加",
                                color = colorScheme.primary,
                                onClick = {
                                    val ssid = ssidState.text.toString().trim()
                                    if (ssid.isNotEmpty() && !ssidList.contains(ssid)) {
                                        PrefUtils.addSsid(AppContext.get(), ssid)
                                        ssidState.edit { replace(0, length, "") }
                                        refreshList()
                                        // SSID 列表变更：重新评估当前网络（下次轮询按新列表判断）
                                        AuthGlobalState.setStatus(AuthStatus.NEED_AUTH)
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                            ActionButton(
                                text = "选择",
                                color = colorScheme.primary,
                                onClick = {
                                    val granted = ContextCompat.checkSelfPermission(
                                        AppContext.get(), Manifest.permission.ACCESS_FINE_LOCATION,
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        showSsidPicker = true
                                    } else {
                                        val perms = buildList {
                                            add(Manifest.permission.ACCESS_FINE_LOCATION)
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                add(Manifest.permission.NEARBY_WIFI_DEVICES)
                                            }
                                        }.toTypedArray()
                                        ssidScanLauncher.launch(perms)
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                            ActionButton(
                                text = "恢复默认",
                                color = appColors.danger,
                                onClick = { showResetSsidDialog = true },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))

                // 列表标题
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("当前列表 (${ssidList.size})", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = colorScheme.onSurface)
                    Spacer(Modifier.weight(1f))
                    Text("点击删除", fontSize = 12.sp, color = colorScheme.onSurfaceContainerVariant)
                }
            }

            // SSID 列表项
            items(ssidList, key = { it }) { ssid ->
                AnimatedVisibility(
                    visible = ssid !in deletingSsids,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        colors = CardDefaults.defaultColors(colorScheme.surfaceContainer, Color.Transparent)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (ssid !in deletingSsids) {
                                        deletingSsids.add(ssid)
                                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                                            PrefUtils.removeSsid(AppContext.get(), ssid)
                                            refreshList()
                                            // SSID 列表变更：重新评估当前网络
                                            AuthGlobalState.setStatus(AuthStatus.NEED_AUTH)
                                            deletingSsids.remove(ssid)
                                        }, 300)
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colorScheme.primary.copy(alpha = 0.1f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(MiuixIcons.Link, contentDescription = "SSID", tint = colorScheme.onSurfaceContainerVariant, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(ssid, fontSize = 15.sp, color = colorScheme.onSurface, modifier = Modifier.weight(1f))
                            Icon(MiuixIcons.Close, contentDescription = "删除", tint = colorScheme.onSurfaceContainerVariant, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            item {
                // 分割线：隔开 SSID 列表与登录认证地址
                HorizontalDivider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                )
            }

            item {
                Spacer(Modifier.height(8.dp))
                // 登录地址卡片（标题在卡片内）
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(colorScheme.surfaceContainer, Color.Transparent)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "登录认证地址",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "默认地址由认证插件提供",
                            fontSize = 12.sp,
                            color = colorScheme.onSurfaceContainerVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        // 原生 miuix TextField
                        TextField(
                            value = customAuthUrl,
                            onValueChange = { customAuthUrl = it },
                            label = "认证地址（留空使用插件默认地址）",
                            useLabelAsPlaceholder = true,
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = TextStyle(color = colorScheme.onSurface, fontSize = 14.sp),
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ActionButton(
                                text = "保存",
                                color = colorScheme.primary,
                                onClick = {
                                    val url = customAuthUrl.trim()
                                    if (url.isEmpty()) {
                                        PrefUtils.resetLoginUrl(AppContext.get())
                                    } else {
                                        PrefUtils.setLoginUrl(AppContext.get(), url)
                                    }
                                    LogBuffer.addDetail("PLUGIN", "auth_url eff=${getEffectiveAuthUrl(customAuthUrl)}")
                                },
                                modifier = Modifier.weight(1f)
                            )
                            ActionButton(
                                text = "恢复默认",
                                color = appColors.danger,
                                onClick = { customAuthUrl = "" },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

                                } else {
            item {
                com.luminaauth.ui.glass.SectionTitle("插件")
                PluginManagerCard(onError = { pluginImportError = it })
                Spacer(Modifier.height(40.dp))
            }
                                }
                            }
                            VerticalScrollBar(
                                adapter = rememberScrollBarAdapter(pageListState),
                                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                            )
                        }
                    }
                    overlayContent()
                }
            }
        }
    }
}

/**
 * Plugin management card: list/select active plugin, import a new
 * *.plugin.yaml document, delete external plugins.
 */
@Composable
private fun PluginManagerCard(onError: (String) -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val plugins = remember(tick) {
        runCatching { PluginManager.list(AppContext.get()) }.getOrDefault(emptyList())
    }
    val activeId = remember(tick) {
        runCatching { PluginManager.active(AppContext.get()).id }.getOrNull()
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        try {
            val inputStream = AppContext.get().contentResolver.openInputStream(uri)
            val rawYaml = inputStream?.bufferedReader().use { it?.readText() }
            inputStream?.close()
            if (rawYaml.isNullOrBlank()) {
                onError("文件读取失败：无法从所选文件读到任何内容")
                return@rememberLauncherForActivityResult
            }
            // 隐藏字符清洗与 YAML 校验都在 C++ 插件引擎内完成；这里落盘原始文本。
            val yamlText = rawYaml
            val plugin = PluginLoader.load(yamlText, "imported.plugin.yaml", PluginSource.EXTERNAL)
            val pluginDir = PluginManager.pluginDir(AppContext.get())
            if (!pluginDir.exists()) pluginDir.mkdirs()
            // 插件 id 只作为文件名的一部分，过滤路径分隔符，避免导入时写出插件目录。
            val safeId = plugin.id.map { ch ->
                if (ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-') ch else '_'
            }.joinToString("").trim('.').ifEmpty { "imported" }
            val outFile = File(pluginDir, "$safeId.plugin.yaml")
            outFile.writeText(yamlText)
            PluginManager.reload(AppContext.get())
            Toast.makeText(AppContext.get(), "插件导入成功", Toast.LENGTH_SHORT).show()
            tick++
        } catch (e: PluginParseException) {
            // 精准报错：条目标号 / 未知键 / 端口范围等细节原样展示，不再统一提示
            onError("插件解析失败：${e.message}")
        } catch (e: Exception) {
            e.printStackTrace()
            onError("插件解析失败：${e.message}\n（隐藏字符由原生引擎清理；若仍报错，请检查缩进与键名）")
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(colorScheme.surfaceContainer, Color.Transparent)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("认证插件", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = colorScheme.onSurface)
            Spacer(Modifier.height(4.dp))
            Text("选择或导入 *.plugin.yaml 认证插件", fontSize = 12.sp, color = colorScheme.onSurfaceContainerVariant)
            Spacer(Modifier.height(12.dp))

            if (plugins.isEmpty()) {
                Text(
                    "当前没有已安装的插件，请先导入 *.plugin.yaml（插件不再随 APK 内置）",
                    fontSize = 12.sp,
                    color = colorScheme.onSurfaceContainerVariant,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
            plugins.forEach { p ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            PluginManager.setActive(AppContext.get(), p.id)
                            tick++
                        }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontSize = 14.sp, color = colorScheme.onSurface)
                        val tag = when (p.source) {
                            PluginSource.BUILTIN -> "内置"
                            PluginSource.GENERATED -> "自动生成"
                            else -> "外部"
                        }
                        Text("$tag · v${p.version}", fontSize = 11.sp, color = colorScheme.onSurfaceContainerVariant)
                    }
                    if (p.id == activeId) {
                        Text("使用中", fontSize = 12.sp, color = colorScheme.primary)
                    } else if (p.source == PluginSource.EXTERNAL || p.source == PluginSource.GENERATED) {
                        Icon(
                            MiuixIcons.Close,
                            contentDescription = "删除",
                            tint = colorScheme.onSurfaceContainerVariant,
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    PluginManager.delete(AppContext.get(), p)
                                    tick++
                                }
                                .padding(4.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colorScheme.primary.copy(alpha = 0.12f))
                    .clickable {
                        importLauncher.launch(
                            arrayOf("text/plain", "text/yaml", "application/x-yaml", "text/*", "*/*")
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "导入插件",
                    color = colorScheme.primary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}
