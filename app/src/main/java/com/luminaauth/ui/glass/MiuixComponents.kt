package com.luminaauth.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.SolidColor
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRowDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import com.luminaauth.ui.icons.MiuixIcons
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

@Composable
internal fun CollapsingPage(
    title: String,
    subtitle: String = "",
    /** 非空时在标题栏左侧显示返回按钮（OOBE 等独立页面用；主界面各页不传，保持原样） */
    onBack: (() -> Unit)? = null,
    actionIcon: ImageVector? = null,
    actionDescription: String = "",
    onAction: (() -> Unit)? = null,
    snackbarHost: @Composable () -> Unit = {},
    horizontalContentPadding: Dp = 16.dp,
    topContentPadding: Dp = 8.dp,
    bottomContentPadding: Dp = 28.dp,
    overlay: @Composable () -> Unit = {},
    showScrollBar: Boolean = true,
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val listState = rememberLazyListState()
    // 页面自带一层 BarBlurHost（Activity 层不再重复包一层，避免嵌套 backdrop）
    val blurEnabled = isRuntimeShaderSupported()
    BarBlurHost(enabled = blurEnabled) {
        Scaffold(
            topBar = {
                BlurredBar(topGradient = true) {
                    TopAppBar(
                        title = title,
                        largeTitle = title,
                        subtitle = subtitle,
                        color = Color.Transparent,
                        scrollBehavior = scrollBehavior,
                        navigationIcon = {
                            if (onBack != null) {
                                IconButton(onClick = onBack) {
                                    Icon(MiuixIcons.Back, "返回")
                                }
                            }
                        },
                        actions = {
                            if (actionIcon != null && onAction != null) {
                                IconButton(onClick = onAction) {
                                    Icon(actionIcon, actionDescription)
                                }
                            }
                        },
                    )
                }
            },
            snackbarHost = snackbarHost,
        ) { padding ->
            BarBackdropContent(modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        PageList(
                            padding = padding,
                            scrollBehavior = scrollBehavior,
                            listState = listState,
                            horizontalContentPadding = horizontalContentPadding,
                            topContentPadding = topContentPadding,
                            bottomContentPadding = bottomContentPadding,
                            content = content,
                        )
                        if (showScrollBar) {
                            VerticalScrollBar(
                                adapter = rememberScrollBarAdapter(listState),
                                topAppBarScrollBehavior = scrollBehavior,
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxHeight(),
                            )
                        }
                    }
                    overlay()
                }
            }
        }
    }
}

@Composable
internal fun GlassPageTopBar(
    title: String,
    scrollBehavior: ScrollBehavior,
    onBack: () -> Unit,
    actionIcon: ImageVector? = null,
    actionDescription: String = "",
    onAction: (() -> Unit)? = null,
    bottomContent: @Composable () -> Unit = {},
) {
    val backdrop = uiGlassBackdrop()
    val scrolled = remember(scrollBehavior) {
        derivedStateOf { scrollBehavior.state.contentOffset < 0f }
    }
    GlassTopAppBar(
        title = title,
        largeTitle = title,
        isContentScrolled = scrolled.value,
        modifier = if (backdrop == null) {
            Modifier.background(GlassTopAppBarDefaults.bandBrush(MiuixTheme.colorScheme.surface))
        } else Modifier,
        progressiveBlur = backdrop != null,
        backdrop = backdrop,
        bandBrush = SolidColor(Color.Transparent),
        bandOverhang = 0.dp,
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(MiuixIcons.Back, "返回")
            }
        },
        actions = {
            if (actionIcon != null && onAction != null) {
                GlassIconButton(onClick = onAction) {
                    Icon(actionIcon, actionDescription)
                }
            }
        },
        bottomContent = bottomContent,
    )
}

/**
 * 顶栏分段标签条（照 HyperIsland「应用适配」页的 PageTabRow 抄来并适配本工程）：
 *
 * 要点（不改就地调用 miuix 组件的原因）：
 * 1. 原生 tab track 自带一层固定 action-bar 底色，直接调会在页面里多出一块死灰底；
 *    这里用 `surfaceAlpha = 0f` + `trackColor = 透明` 把原生底关掉。
 * 2. 玻璃底由 [glassPanel] 单独画（shape / material / stroke / shadow 全取
 *    [GlassSegmentedTabRowDefaults]，与 HyperIsland 同款），保证与顶栏玻璃同一材质。
 * 3. 传给组件的 backdrop 只能是「纯色 TintBackdrop」，不能用页面级 backdrop：
 *    页面级 backdrop 在录制子树里被控件自己采样会形成采样环（卡死/黑块/闪退）。
 * 4. 本控件只能放在顶栏这类 BarBackdropContent 之外的槽位。
 */
@Composable
internal fun PageTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val backdrop = uiGlassBackdrop()
    val tint = MiuixTheme.colorScheme.surface
    val fallbackBackdrop = remember(tint) { TintBackdrop(tint) }
    val shape = GlassSegmentedTabRowDefaults.shape()
    val stroke = GlassSegmentedTabRowDefaults.stroke()
    val trackModifier = modifier.glassPanel(
        backdrop = backdrop,
        shape = shape,
        material = GlassSegmentedTabRowDefaults.material(),
        stroke = stroke.takeIf { backdrop != null },
        shadow = GlassShadows.Float,
        shading = false,
        fallback = Modifier
            .clip(shape)
            .background(MiuixTheme.colorScheme.surfaceContainerHigh),
    )
    GlassSegmentedTabRow(
        tabs = tabs,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        backdrop = fallbackBackdrop,
        surfaceAlpha = 0f,
        shadow = null,
        trackColor = if (backdrop != null) {
            Color.Transparent
        } else {
            GlassSegmentedTabRowDefaults.restingTrackColor()
        },
        modifier = trackModifier,
    )
}

/**
 * 纯色 Backdrop：只输出一层稳定底色，不录制页面内容，因此不会被采样环牵连。
 * `isCoordinatesDependent = false`：输出与绘制位置无关，不需要任何布局坐标。
 */
private class TintBackdrop(private val color: Color) : Backdrop {

    override val isCoordinatesDependent: Boolean = false

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Float,
    ) {
        drawRect(color)
    }
}

@Composable
internal fun DetailPage(
    title: String,
    onBack: () -> Unit,
    actionIcon: ImageVector? = null,
    actionDescription: String = "",
    onAction: (() -> Unit)? = null,
    snackbarHost: @Composable () -> Unit = {},
    overlay: @Composable () -> Unit = {},
    showScrollBar: Boolean = true,
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val listState = rememberLazyListState()
    // 页面自带一层 BarBlurHost（Activity 层不再重复包一层，避免嵌套 backdrop）
    val blurEnabled = isRuntimeShaderSupported()
    BarBlurHost(enabled = blurEnabled) {
        Scaffold(
            topBar = {
                GlassPageTopBar(
                    title = title,
                    scrollBehavior = scrollBehavior,
                    onBack = onBack,
                    actionIcon = actionIcon,
                    actionDescription = actionDescription,
                    onAction = onAction,
                )
            },
            snackbarHost = snackbarHost,
        ) { padding ->
            BarBackdropContent(modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        PageList(
                            padding = padding,
                            scrollBehavior = scrollBehavior,
                            listState = listState,
                            content = content,
                        )
                        if (showScrollBar) {
                            VerticalScrollBar(
                                adapter = rememberScrollBarAdapter(listState),
                                topAppBarScrollBehavior = scrollBehavior,
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxHeight(),
                            )
                        }
                    }
                    overlay()
                }
            }
        }
    }
}

@Composable
private fun PageList(
    padding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    listState: LazyListState,
    horizontalContentPadding: Dp = 16.dp,
    topContentPadding: Dp = 8.dp,
    bottomContentPadding: Dp = 28.dp,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentPadding = PaddingValues(
            start = horizontalContentPadding,
            top = padding.calculateTopPadding() + topContentPadding,
            end = horizontalContentPadding,
            bottom = bottomContentPadding + LocalRootBottomBarPadding.current,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
internal fun SectionTitle(title: String) {
    SmallTitle(
        text = title,
        modifier = Modifier.padding(top = 4.dp),
        insideMargin = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
    )
}

@Composable
internal fun SettingsAction(
    title: String,
    icon: ImageVector? = null,
    summary: String? = null,
    endIcon: ImageVector? = null,
    endIconSize: Dp = 20.dp,
    endContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    BasicComponent(
        title = title,
        summary = summary,
        startAction = icon?.let { image -> { SettingsIcon(image) } },
        endActions = {
            if (endContent != null) {
                endContent()
            } else if (endIcon != null) {
                Icon(
                    imageVector = endIcon,
                    contentDescription = null,
                    modifier = Modifier.size(endIconSize),
                    tint = if (enabled) {
                        MiuixTheme.colorScheme.onSurfaceVariantActions
                    } else {
                        MiuixTheme.colorScheme.disabledOnSurface
                    },
                )
            }
        },
        insideMargin = SettingsItemMargin,
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
internal fun SettingsActionWithArrow(
    title: String,
    icon: ImageVector,
    summary: String? = null,
    onClick: () -> Unit,
) {
    BasicComponent(
        title = title,
        summary = summary,
        startAction = { SettingsIcon(icon) },
        endActions = {
            Icon(
                imageVector = MiuixIcons.ChevronForward,
                contentDescription = null,
                modifier = Modifier.size(width = 10.dp, height = 16.dp),
                tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
            )
        },
        insideMargin = SettingsItemMargin,
        onClick = onClick,
    )
}

@Composable
internal fun SettingsIcon(imageVector: ImageVector) {
    Icon(
        modifier = Modifier.padding(end = 16.dp),
        imageVector = imageVector,
        contentDescription = null,
        tint = MiuixTheme.colorScheme.onBackground,
    )
}

internal val SettingsItemMargin = PaddingValues(horizontal = 18.dp, vertical = 14.dp)


/** HyperIsland 同款高光玻璃圆形按钮（顶部栏返回 / 刷新用） */
@Composable
internal fun GlassCircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = 64.dp,
) {
    val scheme = MiuixTheme.colorScheme
    val isDark = scheme.surface.luminance() < 0.5f
    // 与 HyperIsland 一致：一颗实心白玻璃圆，细白边 + 柔和大阴影，图标用 onSurface
    Box(
        modifier = modifier
            .size(diameter)
            .shadow(10.dp, CircleShape, clip = false)
            .clip(CircleShape)
            .background(
                if (isDark) Color(0xFF2C2C2C).copy(alpha = 0.60f)
                else Color.White.copy(alpha = 0.94f),
            )
            .border(
                1.dp,
                if (isDark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.92f),
                CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(24.dp),
            tint = scheme.onSurface,
        )
    }
}

