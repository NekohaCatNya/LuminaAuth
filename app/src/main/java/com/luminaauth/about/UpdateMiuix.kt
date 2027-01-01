package com.luminaauth.about

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.width
import com.luminaauth.R
import com.luminaauth.UpdateChecker
import androidx.compose.animation.core.LinearEasing
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.draw.clip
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
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import com.luminaauth.ui.icons.MiuixIcons
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import androidx.compose.ui.graphics.BlendMode as ComposeBlendMode
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.luminaauth.ChannelUi
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import java.util.Locale

internal data class DownloadUiState(
    val releaseUrl: String,
    val done: Long,
    val total: Long,
    val speed: Long,
)

@Composable
internal fun UpdateScreenMiuix(
    state: AboutUiState,
    stableState: ChannelUi,
    prereleaseState: ChannelUi,
    downloadState: DownloadUiState?,
    onBack: () -> Unit,
    onRetryStable: () -> Unit,
    onRetryPrerelease: () -> Unit,
    onUpdate: (UpdateChecker.Release) -> Unit,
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

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {},
            popupHost = { top.yukonga.miuix.kmp.utils.MiuixPopupUtils.MiuixPopupHost() },
            contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal),
        ) { innerPadding ->
            val barBlurBackdrop = com.luminaauth.ui.glass.LocalBarBlurBackdrop.current
            Box(modifier = if (barBlurBackdrop != null) Modifier.layerBackdrop(barBlurBackdrop) else Modifier) {
                UpdateContentMiuix(
                    state = state,
                    stableState = stableState,
                    prereleaseState = prereleaseState,
                    downloadState = downloadState,
                    innerPadding = innerPadding,
                    topAppBarScrollBehavior = topAppBarScrollBehavior,
                    lazyListState = lazyListState,
                    scrollProgress = scrollProgress,
                    onLogoHeightChanged = { logoHeightPx = it },
                    onRetryStable = onRetryStable,
                    onRetryPrerelease = onRetryPrerelease,
                    onUpdate = onUpdate,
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
                    top.yukonga.miuix.kmp.glass.GlassIconButton(onClick = onBack) {
                        Icon(MiuixIcons.Back, "返回")
                    }
                },
            )
        }
    }
}

@Composable
private fun UpdateContentMiuix(
    state: AboutUiState,
    stableState: ChannelUi,
    prereleaseState: ChannelUi,
    downloadState: DownloadUiState?,
    innerPadding: PaddingValues,
    topAppBarScrollBehavior: ScrollBehavior,
    lazyListState: LazyListState,
    scrollProgress: Float,
    onLogoHeightChanged: (Int) -> Unit,
    onRetryStable: () -> Unit,
    onRetryPrerelease: () -> Unit,
    onUpdate: (UpdateChecker.Release) -> Unit,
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
    val useBlurButton = enableBlur && remember { isRenderEffectSupported() }
    val cardModifier = if (enableBlur) {
        Modifier.textureBlur(
            backdrop = backdrop,
            shape = RoundedCornerShape(16.dp),
            blurRadius = 60f,
            colors = BlurColors(blendColors = blendColors),
            enabled = true,
        )
    } else Modifier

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

            item(key = "updateCards") {
                Column(
                    modifier = Modifier
                        .fillParentMaxHeight()
                        .padding(bottom = innerPadding.calculateBottomPadding() + 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 12.dp)) {
                        UpdateChannelCard(
                            title = "最新正式版",
                            state = stableState,
                            isStable = true,
                            useBlur = enableBlur,
                            useBlurButton = useBlurButton,
                            cardModifier = cardModifier,
                            buttonBackdrop = backdrop,
                            activeDownload = downloadState,
                            onUpdate = onUpdate,
                            onRetry = onRetryStable,
                        )
                    }
                    Box(modifier = Modifier.padding(horizontal = 12.dp)) {
                        UpdateChannelCard(
                            title = "最新预发布版本",
                            state = prereleaseState,
                            isStable = false,
                            useBlur = enableBlur,
                            useBlurButton = useBlurButton,
                            cardModifier = cardModifier,
                            buttonBackdrop = backdrop,
                            activeDownload = downloadState,
                            onUpdate = onUpdate,
                            onRetry = onRetryPrerelease,
                        )
                    }
                }
            }
        }
        VerticalScrollBar(
            adapter = rememberScrollBarAdapter(lazyListState),
            topAppBarScrollBehavior = topAppBarScrollBehavior,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight(),
        )
    }
}

@Composable
private fun UpdateChannelCard(
    title: String,
    state: ChannelUi,
    isStable: Boolean,
    useBlur: Boolean,
    useBlurButton: Boolean,
    cardModifier: Modifier,
    buttonBackdrop: LayerBackdrop,
    activeDownload: DownloadUiState?,
    onUpdate: (UpdateChecker.Release) -> Unit,
    onRetry: () -> Unit,
) {
    val notesScrollState = rememberScrollState()
    val subtitle = when (state) {
        ChannelUi.Checking -> if (isStable) "正在识别最新正式版…" else "正在识别最新预发布版本…"
        is ChannelUi.Ready -> {
            val v = buildString {
                append(state.release.version)
                if (state.release.vc > 0) append(" (vc${state.release.vc})")
            }
            when {
                state.hasUpdate -> if (isStable) "发现新正式版 $v" else "发现预发布版 $v"
                isStable -> "当前已是最新正式版"
                else -> "当前已是最新预发布版本"
            }
        }
        ChannelUi.NotFound -> if (isStable) "未找到可用的正式版 Release" else "暂无可用的预发布版本"
        ChannelUi.Failed -> "检查失败，请点击右侧重试"
    }

    val availableRelease = (state as? ChannelUi.Ready)?.takeIf { it.hasUpdate }?.release
    val hasUpdate = availableRelease != null
    // 折叠动画期间继续显示上一次的说明内容，避免瞬间闪成占位文案
    var shownRelease by remember { mutableStateOf<UpdateChecker.Release?>(null) }
    LaunchedEffect(availableRelease) {
        if (availableRelease != null) shownRelease = availableRelease
    }
    val detailRelease = availableRelease ?: shownRelease
    val notes = detailRelease?.body.orEmpty().ifBlank { "无更新说明" }
    val downloadUi = activeDownload?.takeIf { it.releaseUrl == availableRelease?.apkUrl }
    val showUpdateContent = hasUpdate && downloadUi == null

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                )
            )
            .then(cardModifier),
        colors = CardDefaults.defaultColors(
            if (useBlur) Color.Transparent else colorScheme.surfaceContainer,
            Color.Transparent,
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, fontSize = 15.sp, color = colorScheme.onSurface)
                    Spacer(Modifier.height(3.dp))
                    Text(subtitle, fontSize = 12.sp, color = colorScheme.onSurfaceVariantSummary)
                }
                Spacer(Modifier.width(12.dp))
                Crossfade(
                    targetState = state,
                    modifier = Modifier.size(width = 92.dp, height = 32.dp),
                    label = if (isStable) "stableChannelAction" else "prereleaseChannelAction",
                    animationSpec = tween(durationMillis = 400),
                ) { st ->
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (st) {
                            ChannelUi.Checking -> InfiniteProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = colorScheme.primary,
                            )
                            is ChannelUi.Ready -> if (!st.hasUpdate) {
                                UpdateActionButton(
                                    text = "已是最新",
                                    accent = colorScheme.onSurfaceVariantSummary,
                                    enabled = false,
                                    onClick = {},
                                )
                            }
                            ChannelUi.NotFound -> UpdateActionButton(
                                text = "暂无",
                                accent = colorScheme.onSurfaceVariantSummary,
                                enabled = false,
                                onClick = {},
                            )
                            ChannelUi.Failed -> UpdateActionButton(
                                text = "重试",
                                accent = colorScheme.primary,
                                enabled = true,
                                onClick = onRetry,
                            )
                        }
                    }
                }
            }

            // 更新说明：检查结果回来前就随 Release 一起取好，检测到新版本后向下展开
            AnimatedVisibility(
                visible = showUpdateContent,
                enter = expandVertically(
                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Top,
                ) + fadeIn(tween(durationMillis = 220)),
                exit = shrinkVertically(
                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(tween(durationMillis = 140)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                ) {
                    Text(
                        text = "更新说明",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(notesScrollState)
                        ) {
                            Text(
                                text = notes,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        VerticalScrollBar(
                            adapter = rememberScrollBarAdapter(notesScrollState),
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight(),
                        )
                    }
                }
            }

            // 最下方「下载并安装」：等说明展开后再淡入，按钮样式照抄 OOBE 第四页底部按钮
            AnimatedVisibility(
                visible = showUpdateContent,
                enter = expandVertically(
                    animationSpec = tween(
                        durationMillis = 260,
                        delayMillis = 300,
                        easing = FastOutSlowInEasing,
                    ),
                    expandFrom = Alignment.Top,
                ) + fadeIn(
                    animationSpec = tween(durationMillis = 300, delayMillis = 300),
                ),
                exit = shrinkVertically(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(tween(durationMillis = 140)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)
                ) {
                    UpdateInstallButton(
                        useBlur = useBlurButton,
                        backdrop = buttonBackdrop,
                        enabled = availableRelease != null && activeDownload == null,
                        onClick = { availableRelease?.let(onUpdate) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // 下载中：更新说明区域换成进度条，卡片高度弹性回缩；下方左侧大小·速度，右侧百分比
            AnimatedVisibility(
                visible = hasUpdate && downloadUi != null,
                enter = expandVertically(
                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Top,
                ) + fadeIn(tween(durationMillis = 220)),
                exit = shrinkVertically(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(tween(durationMillis = 140)),
            ) {
                val d = downloadUi
                if (d != null) {
                    val total = if (d.total > 0L) d.total else (availableRelease?.size ?: 0L)
                    val pct = if (total > 0L) ((d.done * 100L) / total).toInt().coerceIn(0, 100) else 0
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 0.dp)
                            .padding(bottom = 16.dp),
                    ) {
                        LinearProgressIndicator(
                            progress = if (total > 0L) {
                                (d.done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            } else 0f,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${formatProgressSize(d.done)}/${formatProgressSize(total)} · ${formatProgressSpeed(d.speed)}",
                                fontSize = 12.sp,
                                color = colorScheme.onSurfaceVariantSummary,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = "$pct%",
                                fontSize = 12.sp,
                                color = colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 更新说明已经展开后的主按钮：直接照抄 OOBE 第四页「开始使用」按钮（OobeFinishButton）。 */
private val INSTALL_BUTTON_BLEND = listOf(
    BlendColorEntry(Color(0xFF3D3D3D), BlurBlendMode.LinearLight),
    BlendColorEntry(Color(0xFF1ACC00), BlurBlendMode.Lab),
)
private val INSTALL_BUTTON_HEIGHT = 50.dp
private val INSTALL_BUTTON_CORNER = 16.dp
private val INSTALL_BUTTON_MAX_WIDTH = 336.dp

@Composable
private fun UpdateInstallButton(
    useBlur: Boolean,
    backdrop: LayerBackdrop,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .widthIn(max = INSTALL_BUTTON_MAX_WIDTH)
            .fillMaxWidth()
            .height(INSTALL_BUTTON_HEIGHT)
            .then(
                if (useBlur) {
                    Modifier.textureBlur(
                        backdrop = backdrop,
                        shape = RoundedCornerShape(INSTALL_BUTTON_CORNER),
                        blurRadius = 150f,
                        colors = BlurColors(blendColors = INSTALL_BUTTON_BLEND),
                        enabled = true,
                    )
                } else {
                    Modifier.background(Color(0x99000000), RoundedCornerShape(INSTALL_BUTTON_CORNER))
                }
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
            ) {
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "下载并安装",
            color = Color.White,
            fontSize = 17.sp,
        )
    }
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

private fun formatProgressSize(bytes: Long): String {
    if (bytes <= 0L) return "0MB"
    val kb = bytes / 1024.0
    if (kb < 1024.0) {
        return if (kb < 10.0) String.format(Locale.US, "%.1fKB", kb)
        else String.format(Locale.US, "%.0fKB", kb)
    }
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1fMB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2fGB", gb)
}

private fun formatProgressSpeed(bytesPerSec: Long): String {
    if (bytesPerSec < 1024L) return "$bytesPerSec B/s"
    val kb = bytesPerSec / 1024.0
    if (kb < 1024.0) return "${trimProgressNumber(kb)} KB/s"
    val mb = kb / 1024.0
    return "${trimProgressNumber(mb)} MB/s"
}

private fun trimProgressNumber(v: Double): String =
    String.format(Locale.US, "%.1f", v).trimEnd('0').trimEnd('.')
