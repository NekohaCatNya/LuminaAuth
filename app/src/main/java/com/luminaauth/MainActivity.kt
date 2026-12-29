package com.luminaauth
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import android.net.Uri
import android.content.pm.PackageManager
import android.app.ActivityManager
import android.app.NotificationManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastRoundToInt
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import rikka.shizuku.Shizuku
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Add
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.Notes
import top.yukonga.miuix.kmp.icon.extended.Settings as SettingsIcon
import androidx.compose.runtime.CompositionLocalProvider
import com.luminaauth.ui.PluginGenPage
import com.luminaauth.ui.SettingsPageGlass
import com.luminaauth.ui.buildLogLine
import com.luminaauth.ui.glass.BarBackdropContent
import com.luminaauth.ui.glass.BarBlurHost
import androidx.compose.ui.res.painterResource
import com.luminaauth.ui.glass.LocalRootBottomBarPadding
import com.luminaauth.ui.glass.PreferenceSwitch
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.WindowSpinnerPreference
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import com.luminaauth.theme.LuminaAuthTheme
import com.luminaauth.theme.LocalAppColors
import com.luminaauth.plugin.IspDef
import com.luminaauth.plugin.PluginManager
import com.luminaauth.plugin.resolveIsp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {
    companion object {
        @JvmField
        var foreground = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppContext.init(this)
        super.onCreate(savedInstanceState)
        // 清理上次更新残留的安装包
        UpdateChecker.cleanupStale(this)
        // 每次启动自动重绑通知监听：
        // 前提 = 通知检测模式已开启 + 已获得通知使用权。
        // 解决国产 ROM 上进程被杀/重启后通知监听 IPC 断开、收不到网关通知的问题。
        if (PrefUtils.isNotifyDetectEnabled(this)
            && GatewayNotificationListener.isAccessGranted(this)
            && !GatewayNotificationListener.isListenerConnected()
        ) {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                try {
                    GatewayNotificationListener.requestRebind(applicationContext)
                } catch (e: Exception) {
                    LogBuffer.addDetail("NTFY", "launch rebind_err=" + e.message)
                }
            }, 1200)
        }
        setContent {
            val crashText = androidx.compose.runtime.remember { CrashLog.consume(this@MainActivity) }
            if (crashText != null) {
                CrashScreen(crashText)
            } else {
                LuminaAuthTheme {
                    SchoolAutologinApp()
                }
            }
        }
        applyHighRefreshRate()
        // 初始化网络通道绑定（固定三项，不扫描）
        NetworkChannel.init(this)
        val ch = PrefUtils.getNetChannel(this)
        val iface = NetworkChannel.applyChannel(ch)
        NativeBridge.nativeSetBindIface(iface)
        LogBuffer.add("NET", "CHANNEL: " + NetworkChannel.labels.getOrElse(ch) { "na" }
                + (if (iface.isEmpty()) " (failed)" else " iface=$iface"))
    }

    /**
     * 高刷采样：让本页面按屏幕刷新率渲染，而不是被系统按 60Hz 降帧（只碰窗口动画/绘制参数，不动业务逻辑）。
     * - Android 15+：关闭「省电帧率均衡」+ 触摸时提升帧率；
     * - Android 11+：把窗口首选刷新率指到「同分辨率」的最高刷新率模式；
     * - Android 15+：再用 View 级 setRequestedFrameRate 告知系统期望帧率。
     */
    private fun applyHighRefreshRate() {
        try {
            if (Build.VERSION.SDK_INT >= 35) {
                window.setFrameRatePowerSavingsBalanced(false)
                window.setFrameRateBoostOnTouchEnabled(true)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val display = window.decorView.display ?: return
                val current = display.mode
                val best = display.supportedModes
                    .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                    .maxByOrNull { it.refreshRate } ?: current
                if (best.refreshRate > current.refreshRate) {
                    val attrs = window.attributes
                    attrs.preferredRefreshRate = best.refreshRate
                    attrs.preferredDisplayModeId = best.modeId
                    window.attributes = attrs
                }
                if (Build.VERSION.SDK_INT >= 35) {
                    window.decorView.setRequestedFrameRate(best.refreshRate)
                }
                LogBuffer.add("UI", "high_refresh rate=" + best.refreshRate)
            }
        } catch (e: Exception) {
            LogBuffer.addDetail("UI", "high_refresh_err=" + e.message)
        }
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        // 兜底：自动认证已开启但前台服务不在运行时，打开 App 即重新拉起服务
        try {
            if (PrefUtils.isAutoAuthEnabled(this) && !isAutoLoginServiceRunning()) {
                val intent = Intent(this, AutoLoginService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(this, intent)
                } else {
                    startService(intent)
                }
                LogBuffer.add("UI", "launch svc=restart")
            }
        } catch (e: Exception) {
            LogBuffer.add("UI", "launch svc=restart_fail err=" + e.message)
        }
    }

    override fun onStop() {
        super.onStop()
        foreground = false
    }

    /** 检查自动认证前台服务是否在运行（Android 8+ 仅返回本应用自己的服务，正好适用） */
    private fun isAutoLoginServiceRunning(): Boolean {
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getRunningServices(Int.MAX_VALUE).any {
                AutoLoginService::class.java.name == it.service?.className
            }
        } catch (e: Exception) {
            false
        }
    }
}

// 手动登录防连点：一次只允许一个手动登录在途（跨重组共享）
private val manualInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

// ==================== 主界面 ====================
@Composable
fun SchoolAutologinApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState { 4 }
    val mainPagerState = rememberMainPagerState(pagerState)
    val surfaceColor = MiuixTheme.colorScheme.surface
    // 关键：仅在设备支持 RenderEffect（Android 12+ 且 GPU 支持 RuntimeShader）时才启用 blur，
    // 不支持的设备走纯色降级，避免渲染崩溃（SukiSU 同款防护）
    val blurSupported = remember { isRenderEffectSupported() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
    // 手动滑动时同步 Dock 高亮
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { mainPagerState.syncPage() }
    }

    // Dock 隐藏/显示：直接照抄 HyperIsland AppShell 的 bottomBarProgress + graphicsLayer 方案
    val dockProgress = remember { Animatable(0f) }
    var dockComposed by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        snapshotFlow { com.luminaauth.ui.glass.DockVisibility.hidden }.collect { hiding ->
            if (!hiding) dockComposed = true
            dockProgress.animateTo(
                if (hiding) 1f else 0f,
                tween(if (hiding) 240 else 320, easing = FastOutSlowInEasing),
            )
            if (hiding) dockComposed = false
        }
    }

    // ---- 应用状态 ----
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    // 运营商选项完全由当前插件声明；切换插件后重新读取，选中值必须仍在该插件列表内
    var ispOptions by remember { mutableStateOf<List<com.luminaauth.plugin.IspDef>>(emptyList()) }
    var isp by remember { mutableStateOf(PrefUtils.getIsp(context)) }
    var pluginTick by remember { mutableIntStateOf(0) }
    var rememberPwd by remember { mutableStateOf(false) }
    var autoAuth by remember { mutableStateOf(PrefUtils.isAutoAuthEnabled(context)) }
    var pollSec by remember { mutableFloatStateOf(PrefUtils.getPollIntervalMs(context) / 1000f) }
    var statusText by remember { mutableStateOf("状态：未登录") }
    val uiHandler = remember { Handler(Looper.getMainLooper()) }
    var isControlDragging by remember { mutableStateOf(false) }

    // 恢复保存的配置：先读记住密码开关，再决定是否加载配置
    LaunchedEffect(Unit) {
        rememberPwd = PrefUtils.isRememberPwdEnabled(context)
        if (rememberPwd) {
            val saved = PrefUtils.loadConfig(context)
            if (saved != null) {
                username = saved[0]
                password = saved[1]
            }
        }
    }

    // 回到前台时重读插件：可能在高级设置里换了插件或重新导入了插件
    val ispLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(ispLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) pluginTick++
        }
        ispLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { ispLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 按当前插件刷新运营商列表；保存值失效时回落到插件默认项
    LaunchedEffect(pluginTick) {
        val plugin = withContext(Dispatchers.IO) {
            runCatching { PluginManager.active(context) }.getOrNull()
        }
        val isps = plugin?.isps ?: emptyList()
        ispOptions = isps
        val saved = PrefUtils.getIsp(context)
        // 与 Service / LoginService 走同一套校准，保证界面显示的就是实际会用的
        val resolved = plugin?.resolveIsp(saved) ?: ""
        if (resolved != saved) PrefUtils.setIsp(context, resolved)
        isp = resolved
        if (isps.isNotEmpty()) {
            LogBuffer.addDetail("UI", "isps=${isps.size} isp=${resolved.ifEmpty { "na" }}")
        }
    }

    BarBlurHost(enabled = blurSupported && isRuntimeShaderSupported(), liquidGlassEnabled = true) {
    CompositionLocalProvider(LocalRootBottomBarPadding provides 86.dp) {
    Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background)) {
        // 只把页面内容登记进 backdrop，Dock 不参与，避免采到自己
        BarBackdropContent(modifier = Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !isControlDragging,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            when (page) {
                0 -> LoginPage(
                    username = username,
                    password = password,
                    isps = ispOptions,
                    isp = isp,
                    rememberPwd = rememberPwd,
                    autoAuth = autoAuth,
                    statusText = statusText,
                    onUsernameChange = { username = it },
                    onPasswordChange = { password = it },
                    onIspChange = { newIsp ->
                        // 重复点当前项不算变更，别把已认证状态打回待认证
                        if (newIsp != isp) {
                            isp = newIsp
                            PrefUtils.setIsp(context, newIsp)
                            // 换了运营商等于换了账号身份，需要重新认证
                            AuthGlobalState.setStatus(AuthStatus.NEED_AUTH)
                            LogBuffer.addDetail("UI", "isp=$newIsp")
                        }
                    },
                    onRememberChange = {
                        rememberPwd = it
                        PrefUtils.setRememberPwdEnabled(context, it)
                        if (it) {
                            if (username.isNotBlank() && password.isNotBlank()) {
                                PrefUtils.saveConfig(context, username, password, isp)
                                // 保存了新凭据：需要重新认证
                                AuthGlobalState.setStatus(AuthStatus.NEED_AUTH)
                            }
                        } else {
                            PrefUtils.clearConfig(context)
                        }
                    },
                    onAutoAuthChange = { on ->
                        autoAuth = on
                        PrefUtils.setAutoAuthEnabled(context, on)
                        toggleService(context, on)
                    },
                    onLogin = {
                        if (username.isBlank() || password.isBlank()) {
                            statusText = "请填写完整信息"
                            LogBuffer.addDetail("AUTH", "manual abort reason=empty_fields")
                        } else if (!manualInFlight.compareAndSet(false, true)) {
                            statusText = "上一次登录仍在进行，请稍候"
                            LogBuffer.addDetail("AUTH", "manual abort reason=busy")
                        } else {
                            if (rememberPwd) {
                                PrefUtils.saveConfig(context, username, password, isp)
                            }
                            statusText = "正在登录..."
                            // 手动登录：用户主动操作优先级最高，强制进入待认证状态
                            AuthGlobalState.setStatus(AuthStatus.NEED_AUTH)
                            LogBuffer.addDetail("AUTH", "manual begin")
                            Thread {
                                try {
                                    // 手动认证前重新解析当前通道：服务/系统可能刚换过 Network，
                                    // 旧 boundNetwork 已失效时直接发请求会得到 ENETUNREACH。
                                    val ch = PrefUtils.getNetChannel(context)
                                        .coerceIn(0, NetworkChannel.labels.lastIndex)
                                    val iface = NetworkChannel.applyChannel(ch)
                                    NativeBridge.nativeSetBindIface(iface)
                                    LogBuffer.addDetail("AUTH", "manual channel=${NetworkChannel.labels[ch]}"
                                            + " iface=${iface.ifEmpty { "na" }}")
                                    val ip = LoginService.getLocalIPv4(context)
                                    if (ip == null) {
                                        uiHandler.post { statusText = "无法获取本机 IP，请连接 Wi-Fi" }
                                        LogBuffer.addDetail("AUTH", "manual ip=na")
                                    } else {
                                        var status = LoginService.checkNetworkStatus(ip)
                                        LogBuffer.addDetail("AUTH", "manual ip=$ip chk=$status")
                                        if (status == "unreachable") {
                                            // 门户刚放行/WiFi 刚重连时首次请求常瞬时不可达，刷新通道后重试一次
                                            Thread.sleep(1200)
                                            val iface2 = NetworkChannel.applyChannel(ch)
                                            NativeBridge.nativeSetBindIface(iface2)
                                            status = try { LoginService.checkNetworkStatus(ip) } catch (_: Exception) { status }
                                            LogBuffer.addDetail("AUTH", "manual retry chk=$status iface=${iface2.ifEmpty { "na" }}")
                                        }
                                        if ("online" == status) {
                                            uiHandler.post { statusText = "已在线，无需登录" }
                                            AuthGlobalState.setStatus(AuthStatus.AUTH_SUCCESS)
                                            LogBuffer.addDetail("AUTH", "manual already_online submit=0")
                                            LogBuffer.add("AUTH", "manual login=skip reason=online")
                                        } else if ("offline" == status) {
                                            val r = LoginService.doLogin(username, password, isp, ip)
                                            uiHandler.post {
                                                statusText = if (r.success) "登录成功" else "登录失败: " + r.message
                                            }
                                            AuthGlobalState.setStatus(
                                                if (r.success) AuthStatus.AUTH_SUCCESS else AuthStatus.NEED_AUTH
                                            )
                                            val result = if (r.success) "ok" else "fail"
                                            LogBuffer.addDetail("AUTH", "manual login=$result")
                                            LogBuffer.add("AUTH", "manual login=$result")
                                        } else {
                                            uiHandler.post { statusText = "网络不可达" }
                                            LogBuffer.addDetail("AUTH", "manual chk=unreachable")
                                        }
                                    }
                                } catch (e: Exception) {
                                    uiHandler.post { statusText = "异常: " + e.message }
                                    LogBuffer.addDetail("AUTH", "manual err=" + e.message)
                                } finally {
                                    manualInFlight.set(false)
                                }
                            }.start()
                        }
                    },
                    onControlDrag = { isControlDragging = it }
                )
                1 -> PluginGenPage(onPluginSaved = { pluginTick++ })
                2 -> LogPage()
                3 -> SettingsPageGlass(
                    autoAuth = autoAuth,
                    pollSec = pollSec,
                    onPollChange = { sec ->
                        pollSec = sec
                        PrefUtils.setPollIntervalMs(context, (sec * 1000).toLong())
                        AutoLoginService.restartPolling(context)
                    },
                    onAutoAuthChange = { on ->
                        autoAuth = on
                        PrefUtils.setAutoAuthEnabled(context, on)
                        toggleService(context, on)
                    },
                )
            }
        }
        }

        // 底部 Dock：抄 HyperIsland 的 LiquidGlassNavigationBar（液态玻璃）
        // 隐藏方式同 HI AppShell：Animatable 进度驱动 translationY + alpha，docked 时整体下沉淡出
        if (dockComposed) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer {
                        translationY = size.height * dockProgress.value
                        alpha = 1f - dockProgress.value
                    }
            ) {
        com.luminaauth.ui.glass.LiquidGlassNavigationBar(
            selectedIndex = mainPagerState.selectedPage,
            onTabSelected = { mainPagerState.animateToPage(it) },
            items = listOf(
                top.yukonga.miuix.kmp.basic.NavigationItem(
                    icon = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_cottage),
                    label = "主页",
                ),
                top.yukonga.miuix.kmp.basic.NavigationItem(
                    icon = MiuixIcons.Add,
                    label = "生成",
                ),
                top.yukonga.miuix.kmp.basic.NavigationItem(
                    icon = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_article),
                    label = "日志",
                ),
                top.yukonga.miuix.kmp.basic.NavigationItem(
                    icon = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_settings),
                    label = "设置",
                ),
            ),
            backdrop = com.luminaauth.ui.glass.uiGlassBackdrop(),
            // 走 HyperIsland 的 LiquidGlass 分支，不是 OS3/OS4；模糊再压到 10dp，底色留 20% 透明
            blurRadius = 10.dp,
            tintStrength = 0.80f,
            enabled = true,
            modifier = Modifier,
        )
            }
        }
    }
    }
    }
}

private fun toggleService(context: Context, on: Boolean) {
    val intent = Intent(context, AutoLoginService::class.java)
    if (on) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(context, intent)
        } else {
            context.startService(intent)
        }
        LogBuffer.add("UI", "autoauth=on")
    } else {
        context.stopService(intent)
        LogBuffer.add("UI", "autoauth=off")
    }
}

// ==================== 主页（登录） ====================
@Composable
private fun LoginPage(
    username: String,
    password: String,
    isps: List<IspDef>,
    isp: String,
    rememberPwd: Boolean,
    autoAuth: Boolean,
    statusText: String,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onIspChange: (String) -> Unit,
    onRememberChange: (Boolean) -> Unit,
    onAutoAuthChange: (Boolean) -> Unit,
    onLogin: () -> Unit,
    onControlDrag: (Boolean) -> Unit,
) {
    val secondary = MiuixTheme.colorScheme.onSurfaceContainerVariant
    com.luminaauth.ui.glass.CollapsingPage(title = "自动认证") {
        item {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = username,
                    onValueChange = onUsernameChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = "用户名",
                )
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = "密码",
                )
                if (isps.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    PluginIspTabs(
                        isps = isps,
                        selectedId = isp,
                        onSelect = onIspChange,
                        onControlDrag = onControlDrag,
                    )
                }
                Spacer(Modifier.height(16.dp))
                Card(Modifier.fillMaxWidth()) {
                    PreferenceSwitch(
                        title = "记住密码",
                        summary = null,
                        icon = null,
                        checked = rememberPwd,
                        onCheckedChange = onRememberChange,
                    )
                    PreferenceSwitch(
                        title = "自动认证",
                        summary = "连接校园网 WiFi 自动登录",
                        icon = null,
                        checked = autoAuth,
                        onCheckedChange = onAutoAuthChange,
                    )
                }
                Spacer(Modifier.height(24.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(MiuixTheme.colorScheme.primary)
                        .clickable(onClick = onLogin),
                    contentAlignment = Alignment.Center
                ) {
                    Text("登录", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    statusText,
                    fontSize = 14.sp,
                    color = secondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(140.dp))
            }
        }
    }
}

private fun String.nonEmptyLines(): List<String> =
    lineSequence().filter { it.isNotEmpty() }.toList()

/** 复制/导出时才读取完整日志；界面刷新只取尾部。普通/详细日志已在原生层统一缓冲，无需再合并。 */
private fun fullLogText(): String =
    LogBuffer.getAllText().nonEmptyLines().joinToString("\n")

private const val LOG_CACHE_LINES = 500
private const val LOG_INITIAL_VISIBLE_LINES = 100
private const val LOG_PAGE_STEP = 100

/** 一条日志在界面上的最小模型。 */
private data class LogPageLine(val text: String)

/**
 * 普通日志与详细日志共用同一个 500 条环形缓冲，直接按写入时间（即时间先后）返回。
 */
private fun loadLogPageLines(): List<LogPageLine> {
    val all = LogBuffer.getTailText(false, LOG_CACHE_LINES).nonEmptyLines()
    // 时间正序：第一条最早的在顶部，最新一条在底部。
    return all.map { LogPageLine(it) }
}

@Composable
private fun LogPage() {
    val context = LocalContext.current
    val onSurface = MiuixTheme.colorScheme.onSurface
    val secondary = MiuixTheme.colorScheme.onSurfaceContainerVariant
    val boxBg = MiuixTheme.colorScheme.surfaceContainer
    val errorColor = Color(0xFFEF4444)
    var logVersion by remember { mutableIntStateOf(0) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val refreshPending = remember { AtomicBoolean(false) }
    val disposed = remember { AtomicBoolean(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // 日志监听只跟随日志页生命周期：离开本页/退到后台立刻解绑，避免后台轮询日志
    // 持续驱动 Compose 重组，也避免把已销毁的 Activity/Composition 留在监听器里。
    DisposableEffect(lifecycleOwner) {
        disposed.set(false)
        val refresh = Runnable {
            refreshPending.set(false)
            if (!disposed.get()) logVersion++
        }
        val listener = object : LogBuffer.LogListener {
            override fun onLogUpdated() {
                if (disposed.get()) return
                // 日志可能来自后台服务线程；合并到主线程并限制刷新频率。
                if (refreshPending.compareAndSet(false, true)) {
                    mainHandler.postDelayed(refresh, 300)
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    LogBuffer.setListener(listener)
                    // 后台期间日志仍在累积；回来先取一次最新内容，不用等下一条日志。
                    logVersion++
                }
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> {
                    LogBuffer.clearListener(listener)
                    mainHandler.removeCallbacks(refresh)
                    refreshPending.set(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            LogBuffer.setListener(listener)
        }
        onDispose {
            disposed.set(true)
            lifecycleOwner.lifecycle.removeObserver(observer)
            LogBuffer.clearListener(listener)
            mainHandler.removeCallbacks(refresh)
            refreshPending.set(false)
        }
    }

    // 日志页不再按整份文本 Composable：只保留最多 500 行快照，首屏暴露 100 行，
    // 向上翻到边界再追加 100 行；LazyColumn 自动销毁离开视口的行。
    var logLines by remember { mutableStateOf<List<LogPageLine>>(emptyList()) }
    var visibleCount by remember { mutableIntStateOf(LOG_INITIAL_VISIBLE_LINES) }
    var hasLoaded by remember { mutableStateOf(false) }
    var autoScroll by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()

    // 退到后台就丢掉日志快照：500 条已格式化的行在后台没有任何用处，
    // 留着只会让服务常驻进程长期占住这部分堆内存。
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                logLines = emptyList()
                hasLoaded = false
                visibleCount = LOG_INITIAL_VISIBLE_LINES
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(logVersion, autoScroll) {
        val oldSize = logLines.size
        val next = withContext(Dispatchers.Default) { loadLogPageLines() }
        logLines = next
        hasLoaded = true
        if (autoScroll) {
            visibleCount = minOf(LOG_INITIAL_VISIBLE_LINES, next.size)
        } else {
            // 暂停滚动时保留已经加载的窗口范围，不因为新日志到来把旧行丢掉。
            val added = (next.size - oldSize).coerceAtLeast(0)
            visibleCount = (visibleCount + added).coerceIn(0, next.size)
        }
    }

    // 时间正序（最新在最后）：只保留尾部 visibleCount 行，第一条从顶部开始排。
    val visibleStart = (logLines.size - visibleCount).coerceAtLeast(0)
    val visibleLines = remember(logLines, visibleStart) {
        logLines.subList(visibleStart, logLines.size)
    }

    // 等新的列表完成一次布局后再贴底（最新一条在底部），避免 scrollToItem 在旧列表上执行成空操作。
    LaunchedEffect(logLines, autoScroll, visibleStart) {
        if (autoScroll && visibleLines.isNotEmpty()) listState.scrollToItem(visibleLines.size)
    }

    // 滑到顶部附近时把更早的一页加进来，并补偿滚动位置，画面不跳动。
    var pendingPrepend by remember { mutableIntStateOf(0) }
    LaunchedEffect(listState, visibleCount, logLines.size) {
        if (visibleCount >= logLines.size) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }
            .collect { first ->
                if (pendingPrepend == 0 && first <= 1 && visibleCount < logLines.size) {
                    val oldStart = (logLines.size - visibleCount).coerceAtLeast(0)
                    val nextCount = minOf(visibleCount + LOG_PAGE_STEP, logLines.size)
                    val newStart = (logLines.size - nextCount).coerceAtLeast(0)
                    pendingPrepend = oldStart - newStart
                    visibleCount = nextCount
                }
            }
    }
    LaunchedEffect(visibleLines, pendingPrepend) {
        if (pendingPrepend > 0) {
            listState.scrollToItem(listState.firstVisibleItemIndex + pendingPrepend)
            pendingPrepend = 0
        }
    }

    fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    fun writeTo(uri: Uri, text: String) {
        try {
            context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        } catch (_: Exception) {
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri -> if (uri != null) writeTo(uri, fullLogText()) }

    com.luminaauth.ui.glass.CollapsingPage(title = "日志") {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionChip(if (autoScroll) "暂停滚动" else "自动滚动", Modifier.weight(1.25f)) {
                    autoScroll = !autoScroll
                }
                ActionChip("复制", Modifier.weight(0.85f)) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("LuminaAuth 日志", fullLogText()))
                    Toast.makeText(context, "日志已复制", Toast.LENGTH_SHORT).show()
                }
                ActionChip("导出", Modifier.weight(0.85f)) {
                    exportLauncher.launch("lumina_run_${stamp()}.log")
                }
                ActionChip("清空", Modifier.weight(0.85f)) {
                    LogBuffer.clearAll()
                }
            }
        }
        item {
            // 固定预览框；内部是真正的懒加载列表，而不是一整块 Text 的嵌套滚动。
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(480.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(boxBg)
                    .padding(12.dp)
            ) {
                when {
                    !hasLoaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("正在加载日志…", fontSize = 12.sp, color = secondary)
                    }
                    logLines.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无日志", fontSize = 12.sp, color = secondary)
                    }
                    else -> LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        item(key = "log_window_status") {
                            Text(
                                if (visibleLines.size < logLines.size) {
                                    "已加载 ${visibleLines.size}/${logLines.size} 条 · 向上滑动加载更早"
                                } else {
                                    "已加载全部 ${logLines.size} 条"
                                },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                fontSize = 10.sp,
                                color = secondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                        items(visibleLines) { line ->
                            val text = remember(
                                line.text, onSurface, secondary, errorColor,
                            ) {
                                buildLogLine(
                                    raw = line.text,
                                    onSurface = onSurface,
                                    secondary = secondary,
                                    errorColor = errorColor,
                                    dim = false,
                                )
                            }
                            SelectionContainer {
                                Text(
                                    text,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = onSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(64.dp)) }
    }
}

@Composable
private fun ActionChip(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val accent = MiuixTheme.colorScheme.primary
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 14.sp, color = accent, fontWeight = FontWeight.Medium)
    }
}


@androidx.compose.runtime.Composable
private fun CrashScreen(text: String) {
    androidx.compose.material3.Surface(
        color = androidx.compose.ui.graphics.Color(0xFF101010),
        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
    ) {
        androidx.compose.foundation.layout.Column(
            modifier = androidx.compose.ui.Modifier
                .fillMaxSize()
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(16.dp),
        ) {
            androidx.compose.material3.Text(
                text = "上次崩溃日志（截图发我）",
                color = androidx.compose.ui.graphics.Color(0xFFFF6B6B),
                fontSize = 16.sp,
            )
            androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
            androidx.compose.material3.Text(
                text = text,
                color = androidx.compose.ui.graphics.Color(0xFFEDEDED),
                fontSize = 11.sp,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            )
        }
    }
}
