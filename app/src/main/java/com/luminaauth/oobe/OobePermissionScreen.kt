package com.luminaauth.oobe

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.luminaauth.ui.icons.MiuixIcons
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.theme.MiuixTheme

// —— HyperCeiler provision 尺寸原值（res/values/dimens.xml + layout XML）——
/** provision_actionbar_margin_top：actionbar 距屏幕顶 50dp */
private val ACTIONBAR_MARGIN_TOP = 50.dp
/** provision_actionbar_padding_horizontal / vertical：20dp / 8dp */
private val ACTIONBAR_PADDING_H = 20.dp
private val ACTIONBAR_PADDING_V = 8.dp
/** provision_actionbar_icon_size：back_icon 40dp */
private val ACTIONBAR_ICON_SIZE = 40.dp
/** provision_preview_image_size：顶部图标槽位 80dp（承载 140×140 自绘图标画布，内部图形约 60dp） */
private val PREVIEW_IMAGE_SIZE = 80.dp
private val PREVIEW_IMAGE_MARGIN_TOP = 10.dp
private val PREVIEW_IMAGE_MARGIN_BOTTOM = 8.dp
/** provision_title_padding_horizontal / bottom：35dp / 30dp；provision_title_text_size：32sp */
private val TITLE_PADDING_H = 35.dp
private val TITLE_PADDING_BOTTOM = 30.dp
/** provision_container_padding_horizontal_common：fragment 容器左右 12dp + 列表内边距 8dp */
private val CONTAINER_PADDING_H = 12.dp
private val LIST_PADDING_H = 8.dp
/** provision_list_item_height：权限项高 56dp；项内左右 16dp（miuix 列表项内容内边距） */
private val LIST_ITEM_HEIGHT = 56.dp
private val LIST_ITEM_PADDING_H = 16.dp
/** provision_permission_layout：项间距 10dp；说明文字 marginTop 16dp / marginBottom 8dp、13sp */
private val LIST_ITEM_SPACING = 10.dp
private val LIST_HINT_MARGIN_TOP = 16.dp
private val LIST_HINT_MARGIN_BOTTOM = 8.dp
/** 勾选图标颜色：provision_picker_btn_radio 原值 #277af7 */
private val CHECK_COLOR = Color(0xFF277AF7)
/** provision_navigation_button_height：底部主按钮 50dp；provision_lyt_btn_margin_bottom：距底 44dp */
private val BOTTOM_BUTTON_HEIGHT = 50.dp
private val BOTTOM_MARGIN_BOTTOM = 44.dp

/**
 * OOBE 第二页（权限设置）。
 *
 * 布局照抄 HyperCeiler `library/provision` 的权限设置页：
 * - `provision_detail_layout.xml`：顶部 actionbar（返回）→ 70dp 预览图标 → 32sp 标题「权限设置」→ 内容区 weight 1；
 * - `PermissionSettingsActivity`：标题 `provision_permission_settings_title`、预览图标 `provision_service_state`
 *   （换成 Compose 自绘小锁动图，对应原 HyperOS 4 OOBE 的 `password.json` 动画）；
 * - `provision_permission_layout.xml`：必须权限项（定位、通知）→「您可以稍后设置下列必要权限」（16/8dp、13sp）→ 可选项（电池优化、自启动，间距 10dp）；
 * - `PermissionItemView`（`provision_permission_list_item_view.xml`）：56dp 圆角列表项，左标题右勾选图标。
 * 权限项内容换成 LuminaAuth 实际需要的 4 个权限（定位 / 通知 / 电池优化 / 自启动），勾选状态按真实授权结果刷新；
 * 其中定位、通知是必须权限（点「继续」时校验并弹出申请），电池优化、自启动是可选项（只在列表里点按，不拦「继续」）。
 * 所有组件（Card / Text / Icon / IconButton / Button / TextButton）统一用项目内置的 miuix 组件。
 * 底部两个按钮横向排列：「跳过」在左（不申请权限，直接进入第三页生成插件）、「继续」在右（先检查 2 项必须权限，缺定位就弹定位、缺通知就弹通知，
 * 两项都就绪才进入第三页；若某项被永久拒绝（系统不再弹授权框），则改为跳对应的系统设置页让用户手动打开，不会点了没反应）。
 */
@Composable
internal fun OobePermissionScreen(
    onBack: () -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MiuixTheme.colorScheme
    val activity = context.findActivity()

    // 权限状态：等价 HyperCeiler PermissionSettingsFragment 的 onResume 全量重查 + 4 个 item 的 setChecked
    var refreshTick by remember { mutableIntStateOf(0) }
    // 「继续」的权限检查流程：只检查 2 项必须权限（定位、通知），缺哪项就弹出哪项的系统授权框；
    // 电池优化、自启动是可选项，不拦「继续」，只在列表里供用户自行点按
    var continuing by remember { mutableStateOf(false) }
    // 每 +1 就推进一步检查（不是每次 resume 都推进，避免用户拒绝授权后反复弹窗）
    var advanceToken by remember { mutableIntStateOf(0) }
    // 本次页面里是否已经弹过系统授权框：用来区分「还没问过」（直接弹框）和「已被永久拒绝、系统不再弹框」（跳系统设置页）
    var locationRequested by remember { mutableStateOf(false) }
    var notificationRequested by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // 首帧优先读取第一页停留期间后台预热的权限状态快照，避免在组合阶段同步查系统服务/反射；
    // 没有快照时（极少见，如进程被直接恢复到本页）才同步查一次兜底。
    var permissionSnapshot by remember {
        mutableStateOf(
            OobePermissionCache.peek() ?: OobePermissionSnapshot(
                locationGranted = isLocationGranted(context),
                notificationGranted = isNotificationGranted(context),
                batteryGranted = isBatteryOptimizationIgnored(context),
                autoStartGranted = isAutoStartGranted(context),
            )
        )
    }
    LaunchedEffect(refreshTick) {
        permissionSnapshot = OobePermissionCache.refresh(context)
    }
    val locationGranted = permissionSnapshot.locationGranted
    val notificationGranted = permissionSnapshot.notificationGranted
    val batteryGranted = permissionSnapshot.batteryGranted
    val autoStartGranted = permissionSnapshot.autoStartGranted

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshTick++
        // 点「继续」触发的申请：给了就推进下一项；拒绝就停下——但如果系统已经不再弹框（永久拒绝），直接跳应用设置页
        if (continuing) {
            if (granted) {
                advanceToken++
            } else {
                continuing = false
                if (!canAskAgain(activity, com.luminaauth.WifiSsidReader.ssidPermission())) {
                    openAppDetailsSettings(context)
                }
            }
        }
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshTick++
        if (continuing) {
            if (granted) {
                advanceToken++
            } else {
                continuing = false
                if (!canAskAgain(activity, Manifest.permission.POST_NOTIFICATIONS)) {
                    openNotificationSettings(context)
                }
            }
        }
    }

    // 点列表项直接申请：能弹框就弹框，已被永久拒绝（系统不再弹框）就跳对应系统设置页，避免点了没反应
    val requestLocation: () -> Unit = {
        if (!isLocationGranted(context)) {
            if (com.luminaauth.WifiSsidReader.hasSsidPermission(context)) {
                // 权限已有但定位服务关闭：跳到系统定位开关
                runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            } else if (canShowRequestDialog(activity, com.luminaauth.WifiSsidReader.ssidPermission(), locationRequested)) {
                locationRequested = true
                locationLauncher.launch(com.luminaauth.WifiSsidReader.ssidPermission())
            } else {
                openAppDetailsSettings(context)
            }
        }
    }
    val requestNotification: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33 && !isNotificationGranted(context)) {
            if (canShowRequestDialog(activity, Manifest.permission.POST_NOTIFICATIONS, notificationRequested)) {
                notificationRequested = true
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                openNotificationSettings(context)
            }
        }
    }

    // 推进「继续」流程：只补齐 2 项必须权限（定位 → 通知），两项都有就进入第三页（生成插件）
    LaunchedEffect(advanceToken) {
        if (!continuing) return@LaunchedEffect
        when {
            !isLocationGranted(context) -> {
                if (com.luminaauth.WifiSsidReader.hasSsidPermission(context)) {
                    continuing = false
                    runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                } else if (canShowRequestDialog(activity, com.luminaauth.WifiSsidReader.ssidPermission(), locationRequested)) {
                    locationRequested = true
                    locationLauncher.launch(com.luminaauth.WifiSsidReader.ssidPermission())
                } else {
                    continuing = false
                    openAppDetailsSettings(context)
                }
            }
            !isNotificationGranted(context) -> {
                if (canShowRequestDialog(activity, Manifest.permission.POST_NOTIFICATIONS, notificationRequested)) {
                    notificationRequested = true
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    continuing = false
                    openNotificationSettings(context)
                }
            }
            else -> {
                continuing = false
                onFinish()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.surface),
    ) {
        // provision_actionbar_layout.xml：marginTop 50dp、minHeight 56dp、padding 20/8dp、back_icon 40dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = ACTIONBAR_MARGIN_TOP,
                    start = ACTIONBAR_PADDING_H,
                    end = ACTIONBAR_PADDING_H,
                    bottom = ACTIONBAR_PADDING_V,
                ),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(ACTIONBAR_ICON_SIZE),
            ) {
                Icon(
                    imageVector = MiuixIcons.Back,
                    contentDescription = "返回",
                    modifier = Modifier.size(24.dp),
                    tint = scheme.onBackground,
                )
            }
        }

        // preview_image：Compose 自绘小锁动图（单次播放，停在闭合状态）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = PREVIEW_IMAGE_MARGIN_TOP, bottom = PREVIEW_IMAGE_MARGIN_BOTTOM),
            contentAlignment = Alignment.Center,
        ) {
            OobeLockIcon(
                modifier = Modifier.size(PREVIEW_IMAGE_SIZE),
            )
        }

        // provision_lyt_title_layout.xml：paddingHorizontal 35dp、paddingBottom 30dp，32sp 居中
        Text(
            text = "权限设置",
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = TITLE_PADDING_H, end = TITLE_PADDING_H, bottom = TITLE_PADDING_BOTTOM),
            style = MiuixTheme.textStyles.title1,
            color = scheme.onBackground,
            textAlign = TextAlign.Center,
        )

        // provision_fragment_content + provision_permission_layout：容器 12dp + 列表 8dp，可滚动
        val permissionScrollState = rememberScrollState()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(permissionScrollState)
                .padding(horizontal = CONTAINER_PADDING_H + LIST_PADDING_H)
                .padding(bottom = 12.dp),
        ) {
            // 必须权限（点「继续」时校验并弹出申请）：定位、通知排在上面
            OobePermissionItem(
                title = "允许获取位置信息",
                checked = locationGranted,
            ) {
                requestLocation()
            }

            Spacer(Modifier.height(LIST_ITEM_SPACING))

            OobePermissionItem(
                title = "允许发送通知",
                checked = notificationGranted,
            ) {
                requestNotification()
            }

            // provision_set_permission_later：marginTop 16dp、marginBottom 8dp、13sp
            Text(
                text = "您可以稍后设置下列必要权限",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LIST_ITEM_PADDING_H)
                    .padding(top = LIST_HINT_MARGIN_TOP, bottom = LIST_HINT_MARGIN_BOTTOM),
                color = scheme.onSurfaceVariantSummary,
                fontSize = 13.sp,
            )

            // 可选项（不拦「继续」）：电池优化、自启动
            OobePermissionItem(
                title = "允许后台运行（忽略电池优化）",
                checked = batteryGranted,
            ) {
                requestIgnoreBatteryOptimization(context)
            }

            Spacer(Modifier.height(LIST_ITEM_SPACING))

            OobePermissionItem(
                title = "允许开机自启动",
                checked = autoStartGranted,
            ) {
                openAutoStartSettings(context)
            }
        }
        VerticalScrollBar(
            adapter = rememberScrollBarAdapter(permissionScrollState),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight(),
        )
        }

        // 底部按钮横向排列：「跳过」在左、「继续」在右（miuix 的 TextButton + Button，等宽）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = BOTTOM_MARGIN_BOTTOM),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                text = "跳过",
                onClick = onFinish,
                modifier = Modifier
                    .weight(1f)
                    .height(BOTTOM_BUTTON_HEIGHT),
            )
            Button(
                onClick = {
                    // 点「继续」：只检查 2 项必须权限（定位、通知），缺的话从定位开始逐个弹出申请；两项齐了进入第三页
                    continuing = true
                    advanceToken++
                },
                modifier = Modifier
                    .weight(1f)
                    .height(BOTTOM_BUTTON_HEIGHT),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text("继续")
            }
        }
    }
}

/**
 * PermissionItemView（provision_permission_list_item_view.xml）的 miuix 版：
 * 56dp 高圆角列表项（miuix Card，按下去有 miuix 按压反馈），左标题（16sp）、右勾选图标（MiuixIcons.Ok）。
 */
@Composable
private fun OobePermissionItem(
    title: String,
    checked: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(horizontal = LIST_ITEM_PADDING_H),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LIST_ITEM_HEIGHT)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                color = scheme.onSurfaceContainer,
                fontSize = 16.sp,
            )
            if (checked) {
                Icon(
                    imageVector = MiuixIcons.Ok,
                    contentDescription = "已授权",
                    modifier = Modifier.size(24.dp),
                    tint = CHECK_COLOR,
                )
            }
        }
    }
}

// ==================== 权限检查 / 跳转（与主界面「设置 → 权限」一致） ====================

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** 系统现在是否还会弹该权限的授权框（之前拒绝过一次、且不是「不再询问」时才会再弹） */
private fun canAskAgain(activity: Activity?, permission: String): Boolean =
    activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)

/**
 * 决定申请权限时是弹系统授权框还是跳设置页：
 * 本页还没申请过 → 直接弹框；申请过 → 看系统是否还允许弹框（被永久拒绝后系统会直接秒拒，弹不出来）。
 */
private fun canShowRequestDialog(activity: Activity?, permission: String, requestedBefore: Boolean): Boolean =
    if (!requestedBefore) true else canAskAgain(activity, permission)

/** 跳应用详情页（权限被永久拒绝时让用户手动允许） */
private fun openAppDetailsSettings(context: Context) {
    try {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.packageName),
            )
        )
    } catch (_: Exception) {
    }
}

/** 跳本应用的通知设置页（通知权限被永久拒绝时让用户手动打开） */
private fun openNotificationSettings(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        )
    } catch (_: Exception) {
        openAppDetailsSettings(context)
    }
}

/** 第二页首次组合用的权限状态快照，由后台线程查询并缓存在进程内。 */
internal data class OobePermissionSnapshot(
    val locationGranted: Boolean,
    val notificationGranted: Boolean,
    val batteryGranted: Boolean,
    val autoStartGranted: Boolean,
)

/**
 * OOBE 权限状态的进程内缓存：
 * - 第一页停留时后台预热，第二页首帧直接读 [peek]，不在主线程同步查系统服务/反射；
 * - 第二页进入后和授权/返回时仍通过 [refresh] 异步刷新，保证状态及时更新。
 */
internal object OobePermissionCache {
    @Volatile
    private var cached: OobePermissionSnapshot? = null

    fun peek(): OobePermissionSnapshot? = cached

    suspend fun refresh(context: Context): OobePermissionSnapshot {
        val appContext = context.applicationContext
        return withContext(Dispatchers.Default) {
            OobePermissionSnapshot(
                locationGranted = isLocationGranted(appContext),
                notificationGranted = isNotificationGranted(appContext),
                batteryGranted = isBatteryOptimizationIgnored(appContext),
                autoStartGranted = isAutoStartGranted(appContext),
            ).also { cached = it }
        }
    }
}

private fun isLocationGranted(context: Context): Boolean =
    com.luminaauth.WifiSsidReader.hasSsidPermission(context) &&
        com.luminaauth.WifiSsidReader.isLocationServiceEnabled(context)

private fun isNotificationGranted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 33) return true
    return ContextCompat.checkSelfPermission(
        context, Manifest.permission.POST_NOTIFICATIONS
    ) == PackageManager.PERMISSION_GRANTED
}

private fun isBatteryOptimizationIgnored(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

/** 自启动检查只用于列表勾选显示（可选项，不参与「继续」判定） */
private fun isAutoStartGranted(context: Context): Boolean {
    try {
        val miui = context.getSystemService("miui")
        if (miui != null) {
            val m = miui.javaClass.getMethod("isAppOnWhiteList", String::class.java)
            return m.invoke(miui, context.packageName) as? Boolean ?: false
        }
    } catch (_: Exception) {
    }
    return false
}

private fun requestIgnoreBatteryOptimization(context: Context) {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    if (pm.isIgnoringBatteryOptimizations(context.packageName)) return
    try {
        context.startActivity(
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + context.packageName),
            )
        )
    } catch (_: Exception) {
        try {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
        }
    }
}

private fun openAutoStartSettings(context: Context) {
    try {
        context.startActivity(
            Intent().apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity",
                )
            }
        )
        return
    } catch (_: Exception) {
    }
    try {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.packageName),
            )
        )
    } catch (_: Exception) {
    }
}
