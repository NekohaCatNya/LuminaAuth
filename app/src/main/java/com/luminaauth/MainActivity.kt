package com.luminaauth
import android.Manifest
import com.luminaauth.bridge.LogBridge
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
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.animation.core.spring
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
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import com.luminaauth.ui.icons.MiuixIcons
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
import com.luminaauth.theme.MiSansFontFamily

class MainActivity : ComponentActivity() {
    companion object {
        @JvmField
        var foreground = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppContext.init(this)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 首次启动先走应用内引导（OOBE）
        if (PrefUtils.isOobePending(this)) {
            if (CrashLog.peek() == null) {
                startActivity(android.content.Intent(this, com.luminaauth.oobe.OobeActivity::class.java))
                finish()
                return
            }
        }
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
        // 首启引导分流时本页会立刻 finish，别再去碰服务与前台状态
        if (isFinishing || isDestroyed) return
        foreground = true
        // 服务独立进程后，两边的静态状态互不可见：界面是否在前台要落盘给服务看
        PrefUtils.setUpForeground(this, true)
        // 冷启动/回前台时主动取一次服务进程写下的认证状态快照，避免界面停在旧状态
        syncAuthStateFromStore()
        // 兜底：自动认证已开启但前台服务不在运行时，打开 App 即重新拉起服务
        try {
            if (PrefUtils.isAutoAuthEnabled(this) && !isAutoLoginServiceRunning()) {
                if (ServiceLaunch.startAutoLogin(this)) {
                    LogBuffer.add("UI", "launch svc=restart")
                }
            }
        } catch (e: Exception) {
            LogBuffer.add("UI", "launch svc=restart_fail err=" + e.message)
        }
    }

    override fun onStop() {
        super.onStop()
        foreground = false
        PrefUtils.setUpForeground(this, false)
    }

    /** 认证状态快照由服务进程落盘，界面进程启动时主动对齐一次（等价于向服务要一次快照）。 */
    private fun syncAuthStateFromStore() {
        runCatching {
            val ord = PrefUtils.loadAuthState(this)
            val ts = PrefUtils.getAuthStateTime(this)
            if (ord < 0 || ord >= AuthStatus.values().size || ts <= 0L) return
            // 超过 15 分钟的快照不再可信，交给服务重新判定
            if (System.currentTimeMillis() - ts > 15 * 60 * 1000L) return
            val target = AuthStatus.values()[ord]
            if (AuthGlobalState.currentStatus != target) {
                AuthGlobalState.restore(target)
                LogBuffer.addDetail("STATE", "ui_sync s=$target age=" + (System.currentTimeMillis() - ts) / 1000)
            }
        }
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
                                if (!PrefUtils.saveConfig(context, username, password, isp)) {
                                    rememberPwd = false
                                    PrefUtils.setRememberPwdEnabled(context, false)
                                    statusText = "保存配置失败"
                                    LogBuffer.add("SECURITY", "save_config_failed")
                                } else {
                                    // 保存了新凭据：需要重新认证
                                    AuthGlobalState.setStatus(AuthStatus.NEED_AUTH)
                                }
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
                            if (rememberPwd && !PrefUtils.saveConfig(context, username, password, isp)) {
                                LogBuffer.add("SECURITY", "save_config_failed")
                                Toast.makeText(context, "保存配置失败", Toast.LENGTH_SHORT).show()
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
                2 -> LogPage(
                    active = pagerState.currentPage == 2 &&
                        pagerState.settledPage == 2 &&
                        !pagerState.isScrollInProgress
                )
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
                    icon = MiuixIcons.HomeScreen,
                    label = "主页",
                ),
                top.yukonga.miuix.kmp.basic.NavigationItem(
                    icon = MiuixIcons.Add,
                    label = "生成",
                ),
                top.yukonga.miuix.kmp.basic.NavigationItem(
                    icon = MiuixIcons.Log1,
                    label = "日志",
                ),
                top.yukonga.miuix.kmp.basic.NavigationItem(
                    icon = MiuixIcons.Settings,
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
        ServiceLaunch.startAutoLogin(context)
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
    com.luminaauth.ui.glass.CollapsingPage(title = "自动认证", showScrollBar = false) {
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
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                )
                if (isps.size > 1) {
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

/** 日志页统一复制入口：写剪贴板 + 吐司；空内容不覆盖剪贴板。 */
private fun copyText(context: Context, text: String, tip: String) {
    if (text.isBlank()) return
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("LuminaAuth 日志", text))
        Toast.makeText(context, tip, Toast.LENGTH_SHORT).show()
    }
}

private fun String.nonEmptyLines(): List<String> =
    lineSequence().filter { it.isNotEmpty() }.toList()

/** 复制/导出时才读取完整日志：日志由服务进程持有，这里跨进程取一次全量。 */
private fun fullLogText(context: android.content.Context): String =
    LogBridge.allText(context).nonEmptyLines().joinToString("\n")

/** 界面窗口上限与服务侧环形缓冲一致：超出就丢最旧的已加载行。 */
private const val LOG_WINDOW_MAX = 1000
private const val LOG_INITIAL_ROWS = 100
/** 向上一次预取的行数（视觉上仍逐条进入列表）。 */
private const val LOG_PREFETCH_UP = 20
/** 向下一次拉取的行数。 */
private const val LOG_PREFETCH_DOWN = 60
/** 实时模式下轮询新日志的间隔。 */
private const val LOG_POLL_MS = 700L
/** 首屏 / 新增日志逐条进入列表的间隔。 */
private const val LOG_REVEAL_STEP_MS = 12L

/** 一条日志在界面上的最小模型：序号用于游标与列表 key，不再需要 page 概念。 */
private data class LogRow(val seq: Long, val text: String, val popIn: Boolean = false)

private fun List<Pair<Long, String>>.toRows(): List<LogRow> =
    map { LogRow(it.first, it.second) }

@Composable
private fun LogPage(active: Boolean) {
    val context = LocalContext.current
    val onSurface = MiuixTheme.colorScheme.onSurface
    val secondary = MiuixTheme.colorScheme.onSurfaceContainerVariant
    val boxBg = MiuixTheme.colorScheme.surfaceContainer
    val errorColor = Color(0xFFEF4444)
    val lifecycleOwner = LocalLifecycleOwner.current
    var appResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    // 已加载窗口：[rows.first().seq, rows.last().seq]；窗口本身最多 LOG_WINDOW_MAX 条。
    var rows by remember { mutableStateOf<List<LogRow>>(emptyList()) }
    var firstAvail by remember { mutableLongStateOf(0L) }
    var lastAvail by remember { mutableLongStateOf(0L) }
    var hasLoaded by remember { mutableStateOf(false) }
    // 首屏在逐条展开期间为 true：阻止轮询与滚动加载插进来重复拉取。
    var revealing by remember { mutableStateOf(false) }
    // 本进程写日志时给轮询一个加速信号（服务进程的日志靠轮询）
    var pollTick by remember { mutableIntStateOf(0) }
    // 清空 / 切页时递增，让正在逐条展开的旧协程立刻停手。
    var loadGeneration by remember { mutableIntStateOf(0) }
    // 已播放过弹入动画的行；滚出再滚回来不重播。
    val playedPopIn = remember { mutableSetOf<Long>() }
    // 实时模式：停在底部时新日志自动追加；用户一旦上滑就看历史，不再被拽回底部。
    var autoScroll by remember { mutableStateOf(true) }
    var loadingUp by remember { mutableStateOf(false) }
    var loadingDown by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val popShiftPx = with(LocalDensity.current) { 5.dp.toPx() }

    // 是否停在底部：实时追加只在“停在底部”时发生。
    // 这里只读不写 autoScroll —— 之前用 isScrollInProgress 反向翻 autoScroll，
    // 程序自身贴底滚动也会被当成用户上滑，结果自动滚动被自己关掉，表现就是“自动滚动失效”。
    var atBottom by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 1
        }.collect { atBottom = it }
    }

    suspend fun refreshBounds() {
        val b = withContext(Dispatchers.IO) { LogBridge.bounds(context) }
        firstAvail = b.getOrElse(0) { 0L }
        lastAvail = b.getOrElse(1) { 0L }
    }

    /** 首屏：拉到最新一屏（最多 100 条），从旧到新逐条弹入，底部对齐。 */
    suspend fun loadLatest() {
        if (revealing) return
        revealing = true
        val epoch = ++loadGeneration
        rows = emptyList()
        playedPopIn.clear()
        hasLoaded = false
        try {
            refreshBounds()
            if (epoch != loadGeneration) return
            if (lastAvail <= 0L) {
                rows = emptyList()
                hasLoaded = true
                return
            }
            val start = (lastAvail - LOG_INITIAL_ROWS + 1).coerceAtLeast(1L)
            val fetched = withContext(Dispatchers.IO) {
                LogBridge.range(context, start, (lastAvail - start + 1).toInt())
            }.toRows()
            if (epoch != loadGeneration) return
            hasLoaded = true
            for (row in fetched) {
                if (epoch != loadGeneration) return
                rows = rows + row.copy(popIn = true)
                if (autoScroll && atBottom) listState.scrollToItem(rows.size)
                delay(LOG_REVEAL_STEP_MS)
            }
        } finally {
            if (epoch == loadGeneration) revealing = false
        }
    }

    /** 向上翻：按需拉更早的一批，逐条插到头部；到最早可用条目就停。 */
    suspend fun loadOlder() {
        if (!active || !appResumed) return
        if (loadingUp) return
        if (revealing) return
        if (rows.isEmpty()) return
        if (rows.first().seq <= firstAvail) return
        val epoch = loadGeneration
        loadingUp = true
        try {
            val end = rows.first().seq - 1
            val start = (end - LOG_PREFETCH_UP + 1).coerceAtLeast(firstAvail)
            val fetched = withContext(Dispatchers.IO) {
                LogBridge.range(context, start, (end - start + 1).toInt())
            }.toRows().filter { it.seq < rows.first().seq }
            // 视觉上逐条进入：一条条插到头部，等价于“边滑边加载”
            for (row in fetched.asReversed()) {
                if (epoch != loadGeneration) return
                // 头部插入更早的行：服务侧缓冲本身最多 1000 条，窗口不会因此超限
                rows = listOf(row.copy(popIn = true)) + rows
                delay(LOG_REVEAL_STEP_MS)
            }
        } finally {
            loadingUp = false
        }
    }

    /** 向下翻 / 实时追加：拉更新的一批并逐条追加；超出 1000 条窗口就丢最旧的。 */
    suspend fun loadNewer() {
        if (!active || !appResumed) return
        if (loadingDown) return
        if (revealing) return
        val epoch = loadGeneration
        loadingDown = true
        try {
            val from = rows.lastOrNull()?.seq ?: run { loadLatest(); return }
            refreshBounds()
            if (epoch != loadGeneration) return
            if (lastAvail <= from) return
            val start = from + 1
            val count = minOf(lastAvail - start + 1, LOG_PREFETCH_DOWN.toLong()).toInt()
            val fetched = withContext(Dispatchers.IO) { LogBridge.range(context, start, count) }
                .toRows().filter { it.seq > from }
            if (fetched.isEmpty()) return
            for (row in fetched) {
                if (epoch != loadGeneration) return
                var next = rows + row.copy(popIn = true)
                if (next.size > LOG_WINDOW_MAX) {
                    val drop = next.size - LOG_WINDOW_MAX
                    next.subList(0, drop).forEach { playedPopIn.remove(it.seq) }
                    next = next.subList(drop, next.size).toList()
                }
                rows = next
                if (autoScroll && atBottom) listState.scrollToItem(rows.size)
                delay(LOG_REVEAL_STEP_MS)
            }
        } finally {
            loadingDown = false
        }
    }

    // 只跟踪 Activity 前后台；监听与加载由 active + appResumed 双重门控。
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> appResumed = true
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> appResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 只有真正停留在日志页且前台时才监听日志变化；没翻到/滑走/退后台立刻解绑。
    DisposableEffect(active, appResumed) {
        if (!active || !appResumed) return@DisposableEffect onDispose {}
        val mainHandler = Handler(Looper.getMainLooper())
        val refreshPending = AtomicBoolean(false)
        val disposed = AtomicBoolean(false)
        val refresh = Runnable {
            refreshPending.set(false)
            // 新日志到达：让轮询立刻补一刀，不必等下一个 700ms
            if (!disposed.get()) pollTick++
        }
        val listener = object : LogBuffer.LogListener {
            override fun onLogUpdated() {
                if (disposed.get()) return
                if (refreshPending.compareAndSet(false, true)) mainHandler.postDelayed(refresh, 300)
            }
        }
        LogBuffer.setListener(listener)
        onDispose {
            disposed.set(true)
            LogBuffer.clearListener(listener)
            mainHandler.removeCallbacks(refresh)
        }
    }

    // 只有 pager 完全静止且停在日志页（active=true）才加载：
    // 滑过/经过日志页时 isScrollInProgress 为 true，不会产生任何日志 IPC。
    // 真正停稳后立刻逐条拉取并弹入。
    LaunchedEffect(active, appResumed) {
        if (!appResumed) {
            loadGeneration++
            revealing = false
            rows = emptyList()
            playedPopIn.clear()
            hasLoaded = false
            firstAvail = 0L
            lastAvail = 0L
            loadingUp = false
            loadingDown = false
            return@LaunchedEffect
        }
        if (!active) {
            // 经过或滑走：立刻停掉进行中的加载和展开；已完整显示的窗口保留到页面销毁，
            // 避免刚一开始横滑日志内容就闪空；若首屏还没展开完则丢弃，回来重新加载。
            val interrupted = revealing
            loadGeneration++
            revealing = false
            loadingUp = false
            loadingDown = false
            if (interrupted || !hasLoaded) {
                rows = emptyList()
                playedPopIn.clear()
                hasLoaded = false
                firstAvail = 0L
                lastAvail = 0L
            }
            return@LaunchedEffect
        }
        if (hasLoaded) return@LaunchedEffect
        loadGeneration++
        revealing = false
        rows = emptyList()
        playedPopIn.clear()
        hasLoaded = false
        firstAvail = 0L
        lastAvail = 0L
        loadingUp = false
        loadingDown = false
        if (!active || !appResumed) return@LaunchedEffect
        loadLatest()
        // 列表第 0 项是状态条，最后一行索引就是 rows.size
        if (rows.isNotEmpty()) listState.scrollToItem(rows.size)
    }

    // 实时轮询：只在日志页可见、前台且首屏逐条展开结束后才跑；
    // 停在底部才自动追加，否则只更新可用边界。
    LaunchedEffect(pollTick, active, appResumed) {
        if (!active || !appResumed) return@LaunchedEffect
        while (true) {
            if (hasLoaded && !revealing) {
                refreshBounds()
                val last = rows.lastOrNull()?.seq ?: 0L
                // 服务进程重启过：序号从头开始，窗口里的旧行已经不可能再追上，直接重新拉一屏
                if (last > 0L && lastAvail in 1L until last) {
                    loadLatest()
                    if (autoScroll && rows.isNotEmpty()) listState.scrollToItem(rows.size)
                } else if (lastAvail > last && rows.isNotEmpty()) {
                    // 只有“开着自动滚动 + 用户就停在底部”才追加，滑上去看历史时不动
                    if (autoScroll && atBottom) loadNewer()
                }
            }
            delay(LOG_POLL_MS)
        }
    }

    // 滚动方向驱动加载：只在日志页可见、前台且首屏逐条展开结束后触发。
    LaunchedEffect(listState, active, appResumed) {
        if (!active || !appResumed) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: -1
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            Triple(first, last, info.totalItemsCount)
        }.collect { (first, last, total) ->
            if (!hasLoaded || revealing) return@collect
            if (total > 0 && first in 0..1) loadOlder()
            if (total > 0 && last >= total - 2) loadNewer()
        }
    }


    // 长按复制：行级 combinedClickable 与列表级兜底共用，400ms 内只认一次，避免双份吐司
    var lastCopyAt by remember { mutableLongStateOf(0L) }
    fun copyRow(text: String) {
        val now = System.currentTimeMillis()
        if (now - lastCopyAt < 400L) return
        lastCopyAt = now
        copyText(context, text, "已复制该行日志")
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
    ) { uri ->
        if (uri != null) {
            val text = fullLogText(context)
            writeTo(uri, text)
        }
    }

    com.luminaauth.ui.glass.CollapsingPage(title = "日志", showScrollBar = false) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionChip(if (autoScroll) "暂停滚动" else "自动滚动", Modifier.weight(1.25f)) {
                    autoScroll = !autoScroll
                    if (autoScroll) {
                        // 恢复实时：先把最新一段补齐，再贴到底部继续自动追加
                        scope.launch {
                            loadNewer()
                            if (rows.isNotEmpty()) listState.scrollToItem(rows.size)
                        }
                    }
                }
                ActionChip("复制", Modifier.weight(0.85f)) {
                    copyText(context, fullLogText(context), "日志已复制")
                }
                ActionChip("导出", Modifier.weight(0.85f)) {
                    exportLauncher.launch("lumina_run_${stamp()}.log")
                }
                ActionChip("清空", Modifier.weight(0.85f)) {
                    loadGeneration++
                    revealing = false
                    LogBridge.clear(context)
                    rows = emptyList()
                    playedPopIn.clear()
                    firstAvail = 0L
                    lastAvail = 0L
                    hasLoaded = true
                }
            }
        }
        item {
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
                        // 只是滑过/还没停稳时不显示加载文案，真正停在日志页才提示加载
                        if (active) {
                            Text("正在加载日志…", fontSize = 12.sp, color = secondary)
                        }
                    }
                    rows.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无日志", fontSize = 12.sp, color = secondary)
                    }
                    else -> LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            // 兜底：行内手势万一被外层滚动吃掉，这里按触点位置直接定位到行再复制
                            // key 必须是 Unit：用 rows 当 key 的话，每来一条新日志都会重启手势，
                            // 长按会被打断（这正是上一版“长按没反应”的原因之一）
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val noUp = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            val change = ev.changes.firstOrNull { it.id == down.id }
                                                ?: return@withTimeoutOrNull false
                                            if (!change.pressed) return@withTimeoutOrNull false
                                            if (change.positionChange().getDistance() >
                                                viewConfiguration.touchSlop
                                            ) return@withTimeoutOrNull false
                                        }
                                        @Suppress("UNREACHABLE_CODE") false
                                    }
                                    if (noUp == null) {
                                        val y = down.position.y
                                        val hit = listState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { y >= it.offset && y <= it.offset + it.size }
                                        val seq = hit?.key as? Long
                                        val text = seq?.let { q -> rows.firstOrNull { it.seq == q }?.text }
                                        if (text != null) copyRow(text)
                                    }
                                }
                            },
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        item(key = "log_window_status") {
                            // LazyColumn 的行内容是延迟组合的：rows 被清空（重新拉取/切页）后，
                            // 这一行仍可能再组合一次，直接用 rows.first() 会抛
                            // NoSuchElementException: List is empty.，这里必须走 firstOrNull()
                            val head = rows.firstOrNull()
                            val atEarliest = head == null || head.seq <= firstAvail
                            Text(
                                if (atEarliest) {
                                    "已到最早可用日志 · 当前 ${rows.size} 条"
                                } else {
                                    "已加载 ${rows.size} 条 · 向上滑动加载更早"
                                },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                fontSize = 10.sp,
                                color = secondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                        items(rows, key = { it.seq }) { row ->
                            val text = remember(
                                row.text, onSurface, secondary, errorColor,
                            ) {
                                buildLogLine(
                                    raw = row.text,
                                    onSurface = onSurface,
                                    secondary = secondary,
                                    errorColor = errorColor,
                                    dim = false,
                                )
                            }
                            // 新行首次进入列表时播放一次弹入（淡入 + 轻微缩放 + 上移）；
                            // playedPopIn 记录已播放的行，滚出再滚回来不重播。
                            val animateIn = row.popIn && row.seq !in playedPopIn
                            val pop = remember(row.seq) { Animatable(if (animateIn) 0f else 1f) }
                            LaunchedEffect(row.seq) {
                                if (animateIn) {
                                    playedPopIn.add(row.seq)
                                    pop.animateTo(
                                        targetValue = 1f,
                                        animationSpec = spring(
                                            dampingRatio = 0.72f,
                                            stiffness = 650f,
                                        ),
                                    )
                                }
                            }
                            // 长按整行直接进剪贴板。
                            // 不再用 SelectionContainer：这个页面是「嵌套滚动里的懒加载列表」，
                            // 系统的长按选中工具栏会被列表滚动手势打断（长按没反应 / 工具栏一闪就没）。
                            // 行级用 combinedClickable（标准按压手势，和列表滚动兼容），
                            // 列表级再兜一层长按，双保险。
                            Text(
                                text,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        val p = pop.value
                                        alpha = p.coerceIn(0f, 1f)
                                        val s = 0.88f + 0.12f * p
                                        scaleX = s
                                        scaleY = s
                                        translationY = (1f - p) * popShiftPx
                                    }
                                    .combinedClickable(
                                        onClick = {},
                                        onLongClick = { copyRow(row.text) },
                                    )
                                    .padding(vertical = 1.dp),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                fontFamily = MiSansFontFamily,
                                color = onSurface,
                            )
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
    androidx.compose.foundation.layout.Box(
        modifier = androidx.compose.ui.Modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Color(0xFF101010)),
    ) {
        androidx.compose.foundation.layout.Column(
            modifier = androidx.compose.ui.Modifier
                .fillMaxSize()
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(16.dp),
        ) {
            Text(
                text = "上次崩溃日志",
                color = androidx.compose.ui.graphics.Color(0xFFFF6B6B),
                fontSize = 16.sp,
            )
            androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
            Text(
                text = text,
                color = androidx.compose.ui.graphics.Color(0xFFEDEDED),
                fontSize = 11.sp,
                fontFamily = MiSansFontFamily,
            )
        }
    }
}
