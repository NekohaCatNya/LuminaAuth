package com.luminaauth.about

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import java.util.Locale
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalContext
import com.luminaauth.R
import com.luminaauth.UpdateChecker
import java.io.File
import androidx.compose.animation.core.LinearEasing
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.flow.onEach
import com.luminaauth.abouteffect.BgEffectBackground
import com.luminaauth.abouteffect.ColorBlendToken
import com.luminaauth.abouteffect.LocalEnableBlur
import com.luminaauth.abouteffect.isInDarkTheme
import com.luminaauth.abouteffect.BlurredBar
import com.luminaauth.abouteffect.rememberBlurBackdrop
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import com.luminaauth.ui.glass.GlassAlertDialog
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import androidx.compose.ui.graphics.BlendMode as ComposeBlendMode

@Composable
fun AboutScreenMiuix(
    state: AboutUiState,
    actions: AboutScreenActions,
) {
    val topAppBarScrollBehavior = MiuixScrollBehavior()
    val lazyListState = rememberLazyListState()
    var logoHeightPx by remember { mutableIntStateOf(0) }

    val scrollProgress by remember {
        derivedStateOf {
            if (logoHeightPx <= 0) {
                0f
            } else {
                val index = lazyListState.firstVisibleItemIndex
                val offset = lazyListState.firstVisibleItemScrollOffset
                if (index > 0) 1f else (offset.toFloat() / logoHeightPx).coerceIn(0f, 1f)
            }
        }
    }

    val enableBlur = LocalEnableBlur.current
    // 直接用全局 glass backdrop，圆钮和顶栏共用同一张模糊图
    val barBlurBackdrop = com.luminaauth.ui.glass.LocalBarBlurBackdrop.current
    val blurActive = barBlurBackdrop != null
    val barColor = if (blurActive) {
        Color.Transparent
    } else {
        if (scrollProgress == 1f) colorScheme.surface else Color.Transparent
    }

    // 更新对话框状态（提升到 Scaffold 层，popupHost 才能弹出来）
    val context = LocalContext.current
    val currentVersion = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }
    val currentVc = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        }.getOrDefault(0L)
    }
    var updateState by remember { mutableStateOf<UpdateUi>(UpdateUi.Checking) }
    LaunchedEffect(Unit) {
        val rel = UpdateChecker.checkLatest(context, currentVersion, currentVc)
        updateState = if (rel != null) UpdateUi.Available(rel) else UpdateUi.UpToDate
    }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var dialogPhase by remember { mutableStateOf(DialogPhase.Loading) }
    var downloadDone by remember { mutableLongStateOf(0L) }
    var downloadTotal by remember { mutableLongStateOf(0L) }
    var downloadSpeed by remember { mutableLongStateOf(0L) }
    var lastTickTime by remember { mutableLongStateOf(0L) }
    var lastTickDone by remember { mutableLongStateOf(0L) }
    var downloadActive by remember { mutableStateOf(false) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        topBar = {},
        popupHost = { top.yukonga.miuix.kmp.utils.MiuixPopupUtils.MiuixPopupHost() },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        Box(modifier = if (barBlurBackdrop != null) Modifier.layerBackdrop(barBlurBackdrop) else Modifier) {
            AboutContent(
                state = state,
                actions = actions,
                innerPadding = innerPadding,
                topAppBarScrollBehavior = topAppBarScrollBehavior,
                lazyListState = lazyListState,
                scrollProgress = scrollProgress,
                onLogoHeightChanged = { logoHeightPx = it },
                updateState = updateState,
                showUpdateDialog = showUpdateDialog,
                onOpenUiReference = actions.onOpenUiReference,
                onShowUpdateDialog = { show ->
                    // 下载中再次打开时直接回到进度页，不能重新走“更新说明”重复开下载
                    if (show && dialogPhase != DialogPhase.Progress) {
                        dialogPhase = DialogPhase.Loading
                        downloadError = null
                    }
                    showUpdateDialog = show
                },
            )
        }

        // —— 官方玻璃顶栏：标题常显（expandable=false 时小标题不折叠）；到顶无模糊、返回钮透明只剩箭头 ——
        val isScrolled by androidx.compose.runtime.remember {
            androidx.compose.runtime.derivedStateOf {
                lazyListState.firstVisibleItemIndex > 0 || lazyListState.firstVisibleItemScrollOffset > 0
            }
        }
        val titleAlpha by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (isScrolled) 1f else 0f,
            animationSpec = androidx.compose.animation.core.tween(durationMillis = 220),
            label = "aboutTitleAlpha",
        )
        top.yukonga.miuix.kmp.glass.GlassTopAppBar(
            title = state.title,
            titleAlpha = { titleAlpha },
            expandable = false,
            isContentScrolled = isScrolled,
            progressiveBlur = isScrolled,
            backdrop = if (isScrolled) com.luminaauth.ui.glass.uiGlassBackdrop() else null,
            bandBrush = androidx.compose.ui.graphics.SolidColor(Color.Transparent),
            bandOverhang = 0.dp,
            navigationIcon = {
                // 始终是玻璃圆钮，到顶时不再退化成透明箭头
                top.yukonga.miuix.kmp.glass.GlassIconButton(onClick = {
                    // 弹窗打开时顶栏返回不能直接 finish，否则也会把 Activity 和弹窗一起拆掉
                    if (showUpdateDialog) {
                        if (dialogPhase != DialogPhase.Progress) showUpdateDialog = false
                    } else {
                        actions.onBack()
                    }
                }) {
                    Icon(MiuixIcons.Back, "返回")
                }
            },
        )

        // 更新对话框（必须在 Scaffold content lambda 内部，和高级设置页一样）
        val rel = (updateState as? UpdateUi.Available)?.rel
        LaunchedEffect(showUpdateDialog) {
            if (showUpdateDialog && dialogPhase == DialogPhase.Loading) {
                kotlinx.coroutines.delay(600)
                dialogPhase = DialogPhase.Notes
            }
        }

        // 返回键/侧滑统一走这里：更新说明可以关，更新中只吃事件不退出，避免 Activity 被系统返回杀掉后界面卡死
        BackHandler(enabled = showUpdateDialog && rel != null) {
            if (dialogPhase != DialogPhase.Progress) {
                showUpdateDialog = false
            }
        }

        GlassAlertDialog(
            show = showUpdateDialog && rel != null,
            title = null,
            summary = null,
            // 更新说明：点空白/返回都可关；更新中：全部拦截，只能点左上角向下箭头收起
            onDismissRequest = {
                if (dialogPhase != DialogPhase.Progress) {
                    showUpdateDialog = false
                }
            },
            // 内部动画结束后强制同步外部开关，防止弹窗自己收掉了但 show 还是 true，留下隐形遮罩把页面卡死
            onDismissFinished = { showUpdateDialog = false },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 更新中：在 miuix 自带的返回处理器之后再挂一个高优先级处理器，把侧滑事件吃掉。
                // 否则 DialogContentLayout 的预测返回会直接把弹窗划出屏幕，但 show 仍为 true，留下隐形遮罩卡死页面。
                if (dialogPhase == DialogPhase.Progress) {
                    NavigationBackHandler(
                        state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
                        isBackEnabled = true,
                        onBackCompleted = {},
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                ) {
                    // 只有“更新中”才保留左上角按钮；用 Back 箭头旋转成向下指的箭头，不是 ExpandMore
                    if (dialogPhase == DialogPhase.Progress) {
                        Icon(
                            imageVector = MiuixIcons.Back,
                            contentDescription = "收起更新中",
                            tint = colorScheme.onSurface,
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .rotate(270f)
                                .size(40.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { showUpdateDialog = false }
                                .padding(9.dp)
                        )
                    }
                    Text(
                        text = if (dialogPhase == DialogPhase.Progress) "更新中…" else "更新说明",
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(horizontal = if (dialogPhase == DialogPhase.Progress) 48.dp else 16.dp),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                        color = colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(Modifier.height(6.dp))
                Crossfade(
                    targetState = dialogPhase,
                    animationSpec = tween(durationMillis = 300),
                    label = "dialogPhase"
                ) { phase ->
                    when (phase) {
                        DialogPhase.Loading -> Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            InfiniteProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                color = colorScheme.primary
                            )
                        }
                        DialogPhase.Notes -> Column {
                            val notes = rel?.body.orEmpty().ifBlank { "无更新说明" }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 200.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                Text(
                                    notes,
                                    fontSize = 13.sp,
                                    color = colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            }
                            downloadError?.let { msg ->
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    msg,
                                    fontSize = 12.sp,
                                    color = colorScheme.error,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                TextButton(
                                    text = "取消",
                                    onClick = { showUpdateDialog = false },
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    text = "确定",
                                    onClick = {
                                        if (downloadActive) {
                                            dialogPhase = DialogPhase.Progress
                                            return@TextButton
                                        }
                                        val r = rel ?: return@TextButton
                                        dialogPhase = DialogPhase.Progress
                                        downloadError = null
                                        downloadActive = true
                                        downloadDone = 0L
                                        downloadTotal = 0L
                                        downloadSpeed = 0L
                                        lastTickTime = System.currentTimeMillis()
                                        lastTickDone = 0L
                                        val dest = File(context.externalCacheDir, "update.apk")
                                        runCatching {
                                            UpdateChecker.startDownload(
                                                url = r.apkUrl,
                                                dest = dest,
                                                onProgress = { done, total ->
                                                    val now = System.currentTimeMillis()
                                                    val dt = now - lastTickTime
                                                    if (dt >= 500) {
                                                        downloadSpeed = (done - lastTickDone) * 1000L / dt
                                                        lastTickTime = now
                                                        lastTickDone = done
                                                    }
                                                    downloadDone = done
                                                    downloadTotal = total
                                                },
                                                onDone = { f ->
                                                    // 下载完成先收掉进度弹窗，否则安装器返回后会停在 100% 的“更新中”
                                                    downloadActive = false
                                                    dialogPhase = DialogPhase.Notes
                                                    showUpdateDialog = false
                                                    // 用 Application Context：收起弹窗后离开关于页，下载完成仍能拉起安装器
                                                    UpdateChecker.install(context.applicationContext, f)
                                                },
                                                onError = {
                                                    downloadActive = false
                                                    downloadError = "下载失败，请检查网络后重试"
                                                    dialogPhase = DialogPhase.Notes
                                                },
                                            )
                                        }.onFailure {
                                            downloadActive = false
                                            downloadError = "下载启动失败，请检查网络后重试"
                                            dialogPhase = DialogPhase.Notes
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        DialogPhase.Progress -> Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.Start
                        ) {
                            val pct = if (downloadTotal > 0) (downloadDone * 100 / downloadTotal).toInt() else 0
                            LinearProgressIndicator(
                                progress = if (downloadTotal > 0) downloadDone.toFloat() / downloadTotal else 0f,
                                modifier = Modifier.fillMaxWidth()
                            )
                            val speedStr = if (downloadSpeed >= 1024 * 1024) {
                                String.format(Locale.US, "%.1f MB/s", downloadSpeed / (1024.0 * 1024.0))
                            } else if (downloadSpeed >= 1024) {
                                String.format(Locale.US, "%.0f KB/s", downloadSpeed / 1024.0)
                            } else {
                                "$downloadSpeed B/s"
                            }
                            Text(
                                "$speedStr · $pct% · ${formatBytes(downloadDone)}/${formatBytes(downloadTotal)}",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                fontSize = 13.sp,
                                color = colorScheme.onSurfaceVariantSummary,
                                textAlign = TextAlign.End
                            )
                        }
                    }
                }
            }
        }
    }

    }
}

@Composable
private fun AboutContent(
    state: AboutUiState,
    actions: AboutScreenActions,
    innerPadding: PaddingValues,
    topAppBarScrollBehavior: ScrollBehavior,
    lazyListState: LazyListState,
    scrollProgress: Float,
    onLogoHeightChanged: (Int) -> Unit,
    updateState: UpdateUi,
    showUpdateDialog: Boolean,
    onOpenUiReference: () -> Unit,
    onShowUpdateDialog: (Boolean) -> Unit,
) {
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val backdrop = rememberLayerBackdrop()

    val isInDark = isInDarkTheme()
    val enableBlur = LocalEnableBlur.current
    val effectBackground =
        remember(enableBlur) { isRuntimeShaderSupported() && enableBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM }

    val blendColors = remember(isInDark) {
        if (isInDark) ColorBlendToken.Overlay_Thin_Light
        else ColorBlendToken.Pured_Regular_Light
    }
    val logoBlend = remember(isInDark) {
        if (isInDark) ColorBlendToken.LogoBlend_Dark
        else ColorBlendToken.LogoBlend_Light
    }

    // Logo parallax/fade tracking
    var logoHeightDp by remember { mutableStateOf(300.dp) }
    var logoAreaY by remember { mutableFloatStateOf(0f) }
    var iconY by remember { mutableFloatStateOf(0f) }
    var projectNameY by remember { mutableFloatStateOf(0f) }
    var versionCodeY by remember { mutableFloatStateOf(0f) }

    var iconProgress by remember { mutableFloatStateOf(0f) }
    var projectNameProgress by remember { mutableFloatStateOf(0f) }
    var versionCodeProgress by remember { mutableFloatStateOf(0f) }
    var initialLogoAreaY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(lazyListState) {
        snapshotFlow { lazyListState.firstVisibleItemScrollOffset }
            .onEach { offset ->
                if (lazyListState.firstVisibleItemIndex > 0) {
                    if (iconProgress != 1f) iconProgress = 1f
                    if (projectNameProgress != 1f) projectNameProgress = 1f
                    if (versionCodeProgress != 1f) versionCodeProgress = 1f
                    return@onEach
                }

                if (initialLogoAreaY == 0f && logoAreaY > 0f) {
                    initialLogoAreaY = logoAreaY
                }
                val refLogoAreaY = if (initialLogoAreaY > 0f) initialLogoAreaY else logoAreaY

                val stage1TotalLength = refLogoAreaY - versionCodeY
                val stage2TotalLength = versionCodeY - projectNameY
                val stage3TotalLength = projectNameY - iconY

                val versionCodeDelay = stage1TotalLength * 0.5f
                versionCodeProgress = ((offset.toFloat() - versionCodeDelay) / (stage1TotalLength - versionCodeDelay).coerceAtLeast(1f))
                    .coerceIn(0f, 1f)
                projectNameProgress = ((offset.toFloat() - stage1TotalLength) / stage2TotalLength.coerceAtLeast(1f))
                    .coerceIn(0f, 1f)
                iconProgress = ((offset.toFloat() - stage1TotalLength - stage2TotalLength) / stage3TotalLength.coerceAtLeast(1f))
                    .coerceIn(0f, 1f)
            }
            .collect { }
    }

    val scrollPadding = PaddingValues(
        top = innerPadding.calculateTopPadding(),
        start = innerPadding.calculateStartPadding(layoutDirection),
        end = innerPadding.calculateEndPadding(layoutDirection),
    )
    val logoPadding = PaddingValues(
        top = innerPadding.calculateTopPadding() + 96.dp,
        start = innerPadding.calculateStartPadding(layoutDirection),
        end = innerPadding.calculateEndPadding(layoutDirection),
    )

    BgEffectBackground(
        dynamicBackground = effectBackground,
        modifier = Modifier.fillMaxSize(),
        bgModifier = Modifier.layerBackdrop(backdrop),
        isFullSize = true,
        effectBackground = effectBackground,
        alpha = { 1f - scrollProgress },
    ) {
        // Logo area
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = logoPadding.calculateTopPadding() + 52.dp,
                    start = logoPadding.calculateStartPadding(layoutDirection),
                    end = logoPadding.calculateEndPadding(layoutDirection),
                )
                .onSizeChanged { size ->
                    with(density) { logoHeightDp = size.height.toDp() }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(100.dp)
                    .clipToBounds()
                    .graphicsLayer {
                        alpha = 1 - iconProgress
                        scaleX = 1 - (iconProgress * 0.05f)
                        scaleY = 1 - (iconProgress * 0.05f)
                    }
                    .onGloballyPositioned { coordinates ->
                        if (iconY != 0f) return@onGloballyPositioned
                        val y = coordinates.positionInWindow().y
                        val size = coordinates.size
                        iconY = y + size.height
                    },
            ) {
                Image(
                    modifier = Modifier
                        .requiredSize(245.dp)
                        .then(
                            if (enableBlur) {
                                Modifier.textureBlur(
                                    backdrop = backdrop,
                                    shape = RoundedCornerShape(0.dp),
                                    blurRadius = 150f,
                                    colors = BlurColors(blendColors = logoBlend),
                                    contentBlendMode = ComposeBlendMode.DstIn,
                                    enabled = true,
                                )
                            } else Modifier
                        ),
                    painter = painterResource(id = R.drawable.ic_launcher_foreground),
                    contentDescription = null,
                )
            }
            Text(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 5.dp)
                    .onGloballyPositioned { coordinates ->
                        if (projectNameY != 0f) return@onGloballyPositioned
                        val y = coordinates.positionInWindow().y
                        val size = coordinates.size
                        projectNameY = y + size.height
                    }
                    .graphicsLayer {
                        alpha = 1 - projectNameProgress
                        scaleX = 1 - (projectNameProgress * 0.05f)
                        scaleY = 1 - (projectNameProgress * 0.05f)
                    }
                    .then(
                        if (enableBlur) {
                            Modifier.textureBlur(
                                backdrop = backdrop,
                                shape = RoundedCornerShape(0.dp),
                                blurRadius = 150f,
                                colors = BlurColors(blendColors = logoBlend),
                                contentBlendMode = ComposeBlendMode.DstIn,
                                enabled = true,
                            )
                        } else Modifier
                    ),
                text = state.appName,
                color = colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
                fontSize = 35.sp,
            )
            Text(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = 1 - versionCodeProgress
                        scaleX = 1 - (versionCodeProgress * 0.05f)
                        scaleY = 1 - (versionCodeProgress * 0.05f)
                    }
                    .onGloballyPositioned { coordinates ->
                        if (versionCodeY != 0f) return@onGloballyPositioned
                        val y = coordinates.positionInWindow().y
                        val size = coordinates.size
                        versionCodeY = y + size.height
                    },
                color = colorScheme.onSurfaceVariantSummary,
                text = state.versionName,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
            )
        }

        // Scrollable content
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic(HapticFeedbackType.GestureThresholdActivate)
                .overScrollVertical(),
            contentPadding = PaddingValues(
                top = scrollPadding.calculateTopPadding(),
                start = scrollPadding.calculateStartPadding(layoutDirection),
                end = scrollPadding.calculateEndPadding(layoutDirection),
            ),
            overscrollEffect = null,
        ) {
            // Transparent spacer matching logo height
            item(key = "logoSpacer") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(
                            logoHeightDp + 52.dp + logoPadding.calculateTopPadding() - scrollPadding.calculateTopPadding() + 126.dp,
                        )
                        .onSizeChanged { size ->
                            onLogoHeightChanged(size.height)
                        }
                        .onGloballyPositioned { coordinates ->
                            val y = coordinates.positionInWindow().y
                            val size = coordinates.size
                            logoAreaY = y + size.height
                        },
                    contentAlignment = Alignment.TopCenter,
                    content = { },
                )
            }

            item(key = "about") {
                Column(
                    modifier = Modifier
                        .fillParentMaxHeight()
                        .padding(bottom = innerPadding.calculateBottomPadding() + 12.dp),
                ) {
                    Card(
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .then(
                                if (enableBlur) {
                                    Modifier.textureBlur(
                                        backdrop = backdrop,
                                        shape = RoundedCornerShape(16.dp),
                                        blurRadius = 60f,
                                        colors = BlurColors(blendColors = blendColors),
                                        enabled = true,
                                    )
                                } else Modifier
                            ),
                        colors = CardDefaults.defaultColors(
                            if (enableBlur) Color.Transparent else colorScheme.surfaceContainer,
                            Color.Transparent,
                        ),
                    ) {
                        state.infoItems.forEachIndexed { index, item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(item.label, fontSize = 15.sp, color = colorScheme.onSurface)
                                Spacer(Modifier.weight(1f))
                                Text(item.value, fontSize = 14.sp, color = colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    Card(
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .then(
                                if (enableBlur) {
                                    Modifier.textureBlur(
                                        backdrop = backdrop,
                                        shape = RoundedCornerShape(16.dp),
                                        blurRadius = 60f,
                                        colors = BlurColors(blendColors = blendColors),
                                        enabled = true,
                                    )
                                } else Modifier
                            ),
                        colors = CardDefaults.defaultColors(
                            if (enableBlur) Color.Transparent else colorScheme.surfaceContainer,
                            Color.Transparent,
                        ),
                    ) {
                        state.openSourceItems.forEachIndexed { index, item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { actions.onOpenLink(item.url) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        painter = painterResource(id = item.iconRes),
                                        contentDescription = null,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                                Spacer(Modifier.size(16.dp))
                                Column(
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(item.name, fontSize = 15.sp, color = colorScheme.onSurface)
                                    Text(item.description, fontSize = 12.sp, color = colorScheme.onSurfaceVariantSummary)
                                }
                                Text(
                                    text = "›",
                                    fontSize = 20.sp,
                                    color = colorScheme.onSurfaceVariantSummary
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    // UI 参考 子页面入口
                    Card(
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .then(
                                if (enableBlur) {
                                    Modifier.textureBlur(
                                        backdrop = backdrop,
                                        shape = RoundedCornerShape(16.dp),
                                        blurRadius = 60f,
                                        colors = BlurColors(blendColors = blendColors),
                                        enabled = true,
                                    )
                                } else Modifier
                            ),
                        colors = CardDefaults.defaultColors(
                            if (enableBlur) Color.Transparent else colorScheme.surfaceContainer,
                            Color.Transparent,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenUiReference() }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_palette),
                                    contentDescription = null,
                                    tint = colorScheme.onSurface,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.size(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("UI 参考", fontSize = 15.sp, color = colorScheme.onSurface)
                                Text(
                                    "界面与动效参考的开源项目",
                                    fontSize = 12.sp,
                                    color = colorScheme.onSurfaceVariantSummary
                                )
                            }
                            Text("›", fontSize = 20.sp, color = colorScheme.onSurfaceVariantSummary)
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    // GitHub 开源地址
                    Card(
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .then(
                                if (enableBlur) {
                                    Modifier.textureBlur(
                                        backdrop = backdrop,
                                        shape = RoundedCornerShape(16.dp),
                                        blurRadius = 60f,
                                        colors = BlurColors(blendColors = blendColors),
                                        enabled = true,
                                    )
                                } else Modifier
                            ),
                        colors = CardDefaults.defaultColors(
                            if (enableBlur) Color.Transparent else colorScheme.surfaceContainer,
                            Color.Transparent,
                        ),
                    ) {
                        // GitHub 开源地址行
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { actions.onOpenLink(UpdateChecker.REPO_URL) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_github),
                                    contentDescription = null,
                                    tint = colorScheme.onSurface,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.size(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("GitHub 开源地址", fontSize = 15.sp, color = colorScheme.onSurface)
                                Text(
                                    "github.com/NekohaCatNya/LuminaAuth",
                                    fontSize = 12.sp,
                                    color = colorScheme.onSurfaceVariantSummary
                                )
                            }
                            Text("›", fontSize = 20.sp, color = colorScheme.onSurfaceVariantSummary)
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    Card(
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .then(
                                if (enableBlur) {
                                    Modifier.textureBlur(
                                        backdrop = backdrop,
                                        shape = RoundedCornerShape(16.dp),
                                        blurRadius = 60f,
                                        colors = BlurColors(blendColors = blendColors),
                                        enabled = true,
                                    )
                                } else Modifier
                            ),
                        colors = CardDefaults.defaultColors(
                            if (enableBlur) Color.Transparent else colorScheme.surfaceContainer,
                            Color.Transparent,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("检查更新", fontSize = 15.sp, color = colorScheme.onSurface)
                            Spacer(Modifier.weight(1f))
                            Crossfade(
                                targetState = updateState,
                                modifier = Modifier.size(width = 88.dp, height = 32.dp),
                                label = "updateState",
                                animationSpec = tween(durationMillis = 400)
                            ) { st ->
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    when (st) {
                                        is UpdateUi.Checking -> InfiniteProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            color = colorScheme.primary
                                        )
                                        is UpdateUi.UpToDate -> UpdateActionButton(
                                            text = "无更新",
                                            accent = colorScheme.onSurfaceVariantSummary,
                                            enabled = false,
                                            onClick = {}
                                        )
                                        is UpdateUi.Available -> UpdateActionButton(
                                            text = "更新",
                                            accent = Color(0xFF4CAF50),
                                            enabled = true,
                                            onClick = { onShowUpdateDialog(true) }
                                        )
                                        is UpdateUi.Downloading -> Unit
                                        is UpdateUi.Installing -> Unit
                                    }
                                }
                            }
                        }
                    }

                    Spacer(
                        Modifier.height(
                            WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
                                    WindowInsets.captionBar.asPaddingValues().calculateBottomPadding()
                        )
                    )
                }
            }
        }
    }
}

// 检查更新的 UI 状态
private sealed interface UpdateUi {
    data object Checking : UpdateUi
    data object UpToDate : UpdateUi
    data class Available(val rel: UpdateChecker.Release) : UpdateUi
    data class Downloading(val rel: UpdateChecker.Release, val done: Long, val total: Long) : UpdateUi
    data object Installing : UpdateUi
}

private enum class DialogPhase { Loading, Notes, Progress }

/** 下载大小换算：B / KB / MB / GB，二进制单位，保留合适精度。 */
private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

/** 与设置页「去开启 / 已开启」按钮一致：自动高、14/7dp 内边距、12dp 圆角、12% 同色底、13sp 中等字重 */
@Composable
private fun UpdateActionButton(
    text: String,
    accent: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(accent.copy(alpha = if (enabled) 0.12f else 0.06f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = accent.copy(alpha = if (enabled) 1f else 0.55f),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
