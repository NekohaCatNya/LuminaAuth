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
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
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

/** 复制/导出时才读取完整日志；界面刷新只取尾部。 */
private fun fullLogText(): String {
    val main = LogBuffer.getAllText()
    val detail = LogBuffer.getDetailAllText()
    return if (detail.isBlank()) main else (main + "\n" + detail)
}

private const val LOG_MAIN_CACHE_LINES = 300
private const val LOG_DETAIL_CACHE_LINES = 200
private const val LOG_INITIAL_VISIBLE_LINES = 100
private const val LOG_PAGE_STEP = 100

/** 一条日志在界面上的最小模型；详细日志只影响颜色，不再拼成一整段富文本。 */
private data class LogPageLine(val text: String, val detail: Boolean)

/**
 * 主日志在下、详细日志在上（reverseLayout 时主日志最新在底部）。
 * 两类日志相加最多 500 条，和原生环形缓冲容量保持一致。
 */
private fun loadLogPageLines(): List<LogPageLine> {
    val main = LogBuffer.getTailText(false, LOG_MAIN_CACHE_LINES)
        .lineSequence()
        .filter { it.isNotEmpty() }
        .map { LogPageLine(it, detail = false) }
        .toList()
    val detail = LogBuffer.getTailText(true, LOG_DETAIL_CACHE_LINES)
        .lineSequence()
        .filter { it.isNotEmpty() }
        .map { LogPageLine(it, detail = true) }
        .toList()
    val chronological = buildList {
        addAll(detail)
        if (detail.isNotEmpty() && main.isNotEmpty()) {
            add(LogPageLine("──── 详细日志 ────", detail = true))
        }
        addAll(main)
    }
    // 最新的一批日志放列表前面，LazyColumn reverseLayout 从底部开始显示。
    return chronological.asReversed()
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

    // 等新的列表完成一次布局后再贴底，避免 scrollToItem 在旧列表上执行成空操作。
    LaunchedEffect(logLines, autoScroll) {
        if (autoScroll && logLines.isNotEmpty()) listState.scrollToItem(0)
    }

    val visibleLines = remember(logLines, visibleCount) {
        logLines.take(visibleCount.coerceAtMost(logLines.size))
    }

    // 反向列表的末尾就是更早的日志；滑到末尾附近时再追加一页。
    LaunchedEffect(listState, visibleCount, logLines.size) {
        if (visibleCount >= logLines.size) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last ->
                if (last >= visibleCount - 2 && visibleCount < logLines.size) {
                    visibleCount = minOf(visibleCount + LOG_PAGE_STEP, logLines.size)
                }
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
                    .height(540.dp)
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
                        reverseLayout = true,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        items(visibleLines) { line ->
                            val text = remember(
                                line.text, line.detail, onSurface, secondary, errorColor,
                            ) {
                                buildLogLine(
                                    raw = line.text,
                                    onSurface = onSurface,
                                    secondary = secondary,
                                    errorColor = errorColor,
                                    dim = line.detail,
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
                        item(key = "log_window_status") {
                            Text(
                                if (visibleLines.size < logLines.size) {
                                    "已加载 ${visibleLines.size}/${logLines.size} 条 · 向上滑动加载更早"
                                } else {
                                    "已加载全部 ${logLines.size} 条"
                                },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                fontSize = 10.sp,
                                color = secondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(120.dp)) }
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

// ==================== 设置页 ====================
@Composable
private fun SettingsPage(
    autoAuth: Boolean,
    pollSec: Float,
    onPollChange: (Float) -> Unit,
    onAutoAuthChange: (Boolean) -> Unit,
    onControlDrag: (Boolean) -> Unit,
    blurEnabled: Boolean,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val accent = MiuixTheme.colorScheme.primary
    val onSurface = MiuixTheme.colorScheme.onSurface
    val secondary = MiuixTheme.colorScheme.onSurfaceContainerVariant
    val appColors = LocalAppColors.current
    val scope = rememberCoroutineScope()
    val surfaceColor = MiuixTheme.colorScheme.surface
    val canvasBackdrop = rememberCanvasBackdrop { drawRect(surfaceColor) }
    var enhancedMode by remember { mutableStateOf(PrefUtils.isEnhancedModeEnabled(context)) }
    var notifyDetect by remember { mutableStateOf(PrefUtils.isNotifyDetectEnabled(context)) }
    // 通道固定三项，历史保存值可能越界，读取时夹到合法范围
    var netChannel by remember {
        mutableStateOf(PrefUtils.getNetChannel(context).coerceIn(0, NetworkChannel.labels.lastIndex))
    }
    var waitSec by remember { mutableFloatStateOf(PrefUtils.getWaitTimeMs(context) / 1000f) }
    var hasRoot by remember { mutableStateOf(false) }
    var hasShizuku by remember { mutableStateOf(false) }
    val realVersion = remember {
        try {
            val pi = context.packageManager.getPackageInfo(context.packageName, 0)
            "v" + pi.versionName + " · VersionCode " + pi.longVersionCode
        } catch (e: Exception) {
            "v1.1.0"
        }
    }
    // 进入设置页时检测 root 和 Shizuku 可用性
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val root = RootUtils.isRootAvailable()
            val shizuku = ShizukuUtils.isReady()
            withContext(Dispatchers.Main) {
                hasRoot = root
                hasShizuku = shizuku
            }
        }
    }
    // 权限申请
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    // 权限状态检测：回到前台时自动刷新
    val lifecycleOwner = LocalLifecycleOwner.current
    var permTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val locGranted = remember(permTick) { isLocationGranted(context) }
    val notifGranted = remember(permTick) { isNotificationGranted(context) }
    val battGranted = remember(permTick) { isBatteryOptimizationIgnored(context) }
    val bootGranted = remember(permTick) { isAutoStartGranted(context) }
    // 通知监听权限（通知检测模式使用）：从系统授权页返回后自动刷新
    val notifyAccessGranted = remember(permTick) { GatewayNotificationListener.isAccessGranted(context) }
    // 权限被用户在系统设置手动撤销 -> 自动关闭通知检测开关并写日志
    LaunchedEffect(notifyAccessGranted) {
        if (!notifyAccessGranted && notifyDetect) {
            notifyDetect = false
            PrefUtils.setNotifyDetectEnabled(context, false)
            LogBuffer.add("UI", "notifyaccess=revoked detect=off")
            LogBuffer.addDetail("NTFY", "access=revoked detect=force_off")
        }
    }
    // 通知检测开启但监听服务未连接（被系统杀掉）-> 请求系统重新绑定恢复
    LaunchedEffect(notifyDetect, notifyAccessGranted) {
        if (notifyDetect && notifyAccessGranted && !GatewayNotificationListener.isListenerConnected()) {
            LogBuffer.addDetail("NTFY", "settings listener=0 act=rebind")
            GatewayNotificationListener.requestRebind(context)
        }
    }
    // 监听器连接状态（通知检测卡片显示）：每 3 秒轮询刷新，恢复连接后自动更新
    var listenerConnected by remember { mutableStateOf(GatewayNotificationListener.isListenerConnected()) }
    LaunchedEffect(notifyDetect, notifyAccessGranted, permTick) {
        while (notifyDetect && notifyAccessGranted) {
            listenerConnected = GatewayNotificationListener.isListenerConnected()
            delay(3000)
        }
        listenerConnected = GatewayNotificationListener.isListenerConnected()
    }
    // Shizuku 授权结果回调
    val shizukuReqCode = 1001
    DisposableEffect(Unit) {
        val listener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                enhancedMode = true
                PrefUtils.setEnhancedModeEnabled(context, true)
                ShizukuUtils.init(context)
                LogBuffer.add("UI", "enhanced=on via=shizuku")
                // 增强模式开启：尝试提升后台进程优先级（shell 权限下尽力而为）
                AutoLoginService.boostPriorityIfEnhanced(context)
            } else {
                enhancedMode = false
                PrefUtils.setEnhancedModeEnabled(context, false)
            }
        }
        Shizuku.addRequestPermissionResultListener(listener)
        onDispose { Shizuku.removeRequestPermissionResultListener(listener) }
    }
    // 本页自有的嵌套 backdrop（HyperIsland CollapsingPage 同款）：
    // 捕获边界只包住滚动内容，顶部模糊栏在边界之外，
    // 避免模糊节点采样到含自身的 Pager 级 backdrop、形成渲染循环而闪退
    val pageBackdrop = if (blurEnabled) {
        rememberLayerBackdrop {
            drawRect(surfaceColor)
            drawContent()
        }
    } else null
    // 顶部模糊栏实测高度（含状态栏）：滚动内容据此精确避让，字号缩放也能对齐
    var topBarHeightPx by remember { mutableIntStateOf(0) }
    // 拖动滑块/开关时：同时锁定外层 Pager 左右翻页与本页上下滚动
    var pageControlDragging by remember { mutableStateOf(false) }
    val handleControlDrag: (Boolean) -> Unit = { dragging ->
        pageControlDragging = dragging
        onControlDrag(dragging)
    }
    val settingsScroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
      // 滚动内容捕获层（填充整页，不含顶部模糊栏）
      Box(
        Modifier
            .fillMaxSize()
            .then(if (pageBackdrop != null) Modifier.layerBackdrop(pageBackdrop) else Modifier)
      ) {
        Column(
          Modifier
              .fillMaxSize()
              // 拖动滑块/开关时锁定本页上下滚动
              // 滑到顶 / 滑到底的触感（与滑块撞到头同款）
              .scrollEndHaptic(HapticFeedbackType.GestureThresholdActivate)
              .verticalScroll(settingsScroll, enabled = !pageControlDragging)
              // 内容延伸到顶部模糊栏下方，滚动时从模糊中穿过（HyperIsland 同款）
              .padding(horizontal = 20.dp)
              .padding(top = with(LocalDensity.current) { topBarHeightPx.toDp() })
              .padding(bottom = 100.dp)
        ) {
        // 权限卡片（miuix 卡片，SukiSU 同款）
        Card(Modifier.fillMaxWidth()) {
            PermRow("定位权限", "识别校园网 WiFi 必需", locGranted) {
                locLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            PermDivider()
            PermRow("通知权限", "后台认证状态提醒", notifGranted) {
                if (Build.VERSION.SDK_INT >= 33) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            PermDivider()
            PermRow("电池优化", "允许后台运行不被省电杀掉", battGranted) {
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                if (!pm.isIgnoringBatteryOptimizations(context.packageName)) {
                    try {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + context.packageName)
                            )
                        )
                    } catch (e: Exception) {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            }
            PermDivider()
            PermRow("自启动", "开机后自动运行认证服务", bootGranted) {
                openAutoStartSettings(context)
            }
        }
        Spacer(Modifier.height(16.dp))
        // 检测速度卡片
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("检测速度", fontSize = 15.sp, color = onSurface, modifier = Modifier.weight(1f))
                    Text(
                        String.format(Locale.US, "%.1f 秒", pollSec),
                        fontSize = 14.sp,
                        color = secondary
                    )
                }
                Spacer(Modifier.height(8.dp))
                LiquidSlider(
                    value = { pollSec },
                    onValueChange = onPollChange,
                    valueRange = 0.5f..10f,
                    visibilityThreshold = 0.001f,
                    backdrop = canvasBackdrop,
                    onDragStateChange = handleControlDrag,
                    // 数字按 0.1 秒显示，跨一个 0.1 秒就轻震一下
                    hapticStep = 0.1f,
                )
                // 等待时间：网络就绪后、认证前的稳定等待
                Spacer(Modifier.height(16.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                )
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "等待时间",
                        fontSize = 15.sp,
                        color = if (notifyDetect) secondary else onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        if (notifyDetect) "0 秒" else String.format(Locale.US, "%.0f 秒", waitSec),
                        fontSize = 14.sp,
                        color = secondary
                    )
                }
                Spacer(Modifier.height(8.dp))
                LiquidSlider(
                    value = { waitSec },
                    onValueChange = { sec ->
                        // 拖动中保持连续，滑块才跟手；数字显示 %.0f 自动取整，
                        // 持久化按整数秒写，松手再回弹吸附
                        waitSec = sec
                        PrefUtils.setWaitTimeMs(context, sec.fastRoundToInt().toLong() * 1000L)
                    },
                    valueRange = 0f..15f,
                    visibilityThreshold = 0.001f,
                    backdrop = canvasBackdrop,
                    onDragStateChange = handleControlDrag,
                    // 通知检测模式走快速通道、跳过该等待，开启时灰掉
                    enabled = !notifyDetect,
                    // 松手回弹到整数秒
                    valueSnap = { it.fastRoundToInt().toFloat() },
                    // 数字按整秒显示，每跨 1 秒轻震一下
                    hapticStep = 1f,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        // 开关卡片：自动认证 / 通知检测模式 / 增强模式，合到同一个框
        Card(Modifier.fillMaxWidth()) {
            // —— 自动认证 ——
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(64.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "自动认证",
                    fontSize = 15.sp,
                    color = onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                LiquidToggle(
                    selected = { autoAuth },
                    onSelect = {
                        haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        onAutoAuthChange(it)
                    },
                    backdrop = canvasBackdrop,
                    onDragStateChange = handleControlDrag,
                )
            }
            PermDivider()
            // —— 通知检测模式 ——
            Row(
                Modifier
                    .fillMaxWidth()
                    // 监听未连接时点按整行可请求重新绑定（原卡片行为）
                    .clickable(enabled = notifyAccessGranted && !listenerConnected) {
                        LogBuffer.add("UI", "ntfy rebind=request src=click")
                        GatewayNotificationListener.requestRebind(context)
                    }
                    .padding(horizontal = 16.dp)
                    .height(64.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "通知检测模式",
                    fontSize = 15.sp,
                    color = onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                LiquidToggle(
                    selected = { notifyDetect && notifyAccessGranted },
                    backdrop = canvasBackdrop,
                    onDragStateChange = handleControlDrag,
                    onSelect = { on ->
                        haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        if (on) {
                            if (notifyAccessGranted) {
                                notifyDetect = true
                                PrefUtils.setNotifyDetectEnabled(context, true)
                                LogBuffer.add("UI", "detect=on")
                            } else {
                                // 无通知监听权限：跳转系统授权页（系统硬性限制，无法直接弹窗申请）
                                try {
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                } catch (e: Exception) {
                                    LogBuffer.addDetail("NTFY", "open_settings err=" + e.message)
                                }
                            }
                        } else {
                            notifyDetect = false
                            PrefUtils.setNotifyDetectEnabled(context, false)
                            LogBuffer.add("UI", "detect=off")
                        }
                    }
                )
            }
            PermDivider()
            // —— 增强模式 ——
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(64.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    when {
                        hasRoot -> "增强模式（root）"
                        hasShizuku -> "增强模式（Shizuku）"
                        else -> "增强模式（需 root 或 Shizuku）"
                    },
                    fontSize = 15.sp,
                    color = onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                LiquidToggle(
                    selected = { enhancedMode },
                    backdrop = canvasBackdrop,
                    onDragStateChange = handleControlDrag,
                    onSelect = { on ->
                        haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        if (on) {
                            enhancedMode = true
                            scope.launch(Dispatchers.IO) {
                                val rootOk = RootUtils.isRootAvailable()
                                val shizukuReady = ShizukuUtils.isReady()
                                withContext(Dispatchers.Main) {
                                    when {
                                        // 有 root -> 直接开启（优先 root）
                                        rootOk -> {
                                            hasRoot = true
                                            PrefUtils.setEnhancedModeEnabled(context, true)
                                            LogBuffer.add("UI", "enhanced=on via=root")
                                            // 增强模式开启：root 写 oom_score_adj + renice，把进程优先级拉满
                                            AutoLoginService.boostPriorityIfEnhanced(context)
                                        }
                                        // 有 Shizuku -> 用 Shizuku
                                        shizukuReady -> {
                                            hasShizuku = true
                                            PrefUtils.setEnhancedModeEnabled(context, true)
                                            ShizukuUtils.init(context)
                                            LogBuffer.add("UI", "enhanced=on via=shizuku")
                                            // 增强模式开启：尝试提升后台进程优先级（shell 权限下尽力而为）
                                            AutoLoginService.boostPriorityIfEnhanced(context)
                                        }
                                        // Shizuku 已连接但未授权 -> 弹出授权框
                                        ShizukuUtils.isShizukuAvailable() -> {
                                            try {
                                                Shizuku.requestPermission(shizukuReqCode)
                                            } catch (e: Exception) {
                                                enhancedMode = false
                                                PrefUtils.setEnhancedModeEnabled(context, false)
                                                LogBuffer.add("UI", "enhanced shizuku grant_err=" + e.message)
                                            }
                                        }
                                        // 都没有 -> 不开启
                                        else -> {
                                            enhancedMode = false
                                            PrefUtils.setEnhancedModeEnabled(context, false)
                                        }
                                    }
                                }
                            }
                        } else {
                            enhancedMode = false
                            PrefUtils.setEnhancedModeEnabled(context, false)
                            LogBuffer.add("UI", "enhanced=off")
                        }
                    }
                )
            }
            PermDivider()
            // —— 发送通道（固定三项）——
            WindowSpinnerPreference(
                title = "发送通道",
                items = NetworkChannel.labels.map { DropdownItem(text = it) },
                selectedIndex = netChannel,
                onSelectedIndexChange = {
                    netChannel = it
                    PrefUtils.setNetChannel(context, it)
                    val iface = NetworkChannel.applyChannel(it)
                    NativeBridge.nativeSetBindIface(iface)
                    LogBuffer.add("NET", "CHANNEL: " + NetworkChannel.labels.getOrElse(it) { "na" }
                            + (if (iface.isEmpty()) " (failed)" else " iface=$iface"))
                },
            )
        }
        Spacer(Modifier.height(24.dp))
        // 主题与配色入口（独立页面：主题模式 + 每类元素的调色板）
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        context.startActivity(android.content.Intent(context, com.luminaauth.theme.ThemeSettingsActivity::class.java))
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "主题与配色",
                    fontSize = 15.sp,
                    color = onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text("›", fontSize = 20.sp, color = secondary)
            }
        }
        Spacer(Modifier.height(12.dp))
        // 高级设置入口
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        context.startActivity(android.content.Intent(context, AdvancedSettingsActivity::class.java))
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "高级设置",
                    fontSize = 15.sp,
                    color = onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text("›", fontSize = 20.sp, color = secondary)
            }
        }
        Spacer(Modifier.height(12.dp))
        // 关于入口
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        context.startActivity(android.content.Intent(context, AboutActivity::class.java))
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("关于", fontSize = 15.sp, color = onSurface)
                    Text(realVersion, fontSize = 12.sp, color = secondary)
                }
                Text("›", fontSize = 20.sp, color = secondary)
            }
        }
        Spacer(Modifier.height(40.dp))
        }
      }

      // 固定在顶部的渐进模糊栏 + 大标题（HyperIsland 同款），采样本页自有 backdrop
      TopBlurBar(
          backdrop = pageBackdrop,
          blurEnabled = blurEnabled,
          modifier = Modifier
              .align(Alignment.TopCenter)
              .onSizeChanged { topBarHeightPx = it.height }
      ) {
          Column(
              Modifier
                  .statusBarsPadding()
                  .padding(horizontal = 20.dp)
                  .padding(top = 16.dp)
          ) {
              Text("设置", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = onSurface)
              Spacer(Modifier.height(16.dp))
          }
      }
    }
}

@Composable
private fun PermRow(label: String, desc: String, granted: Boolean, onClick: () -> Unit) {
    val onSurface = MiuixTheme.colorScheme.onSurface
    val secondary = MiuixTheme.colorScheme.onSurfaceContainerVariant
    val accent = MiuixTheme.colorScheme.primary
    val surfaceColor = MiuixTheme.colorScheme.surface
    val canvasBackdrop = rememberCanvasBackdrop { drawRect(surfaceColor) }
    val green = LocalAppColors.current.success
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp)
            .height(60.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp, color = onSurface)
            Text(desc, fontSize = 12.sp, color = secondary)
        }
        // 右侧小按钮：已开启 -> 绿色，未开启 -> 主题色
        Box(
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(if (granted) green.copy(alpha = 0.15f) else accent.copy(alpha = 0.12f))
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                if (granted) "已开启" else "去开启",
                fontSize = 13.sp,
                color = if (granted) green else accent,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun PermDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp)
            .height(1.dp)
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
    )
}

private fun openAutoStartSettings(context: Context) {
    // 小米/红米系统：应用自启动管理页
    try {
        context.startActivity(
            Intent().apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
            }
        )
        return
    } catch (e: Exception) {
    }
    // 通用：应用详情页
    try {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.packageName)
            )
        )
    } catch (e: Exception) {
    }
}

// ==================== 权限状态检测 ====================
private fun isLocationGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun isNotificationGranted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 33) return true
    return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

private fun isBatteryOptimizationIgnored(context: Context): Boolean =
    (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .isIgnoringBatteryOptimizations(context.packageName)

/** 检测 MIUI 自启动白名单（小米/红米），非 MIUI 或检测失败返回 false */
private fun isAutoStartGranted(context: Context): Boolean {
    try {
        val miui = context.getSystemService("miui")
        if (miui != null) {
            val m = miui.javaClass.getMethod("isAppOnWhiteList", String::class.java)
            return m.invoke(miui, context.packageName) as? Boolean ?: false
        }
    } catch (e: Exception) {}
    return false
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
