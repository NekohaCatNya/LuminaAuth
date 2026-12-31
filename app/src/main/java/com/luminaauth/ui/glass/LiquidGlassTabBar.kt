// 基于 LiquidGlassNavigationBar（底部 Dock）的液态玻璃分段选项栏，
// 供 ISP 运营商选择等纯文字分段使用：玻璃表面、投影、边缘高光、按压弹性指示块全部与 Dock 一致。
package com.luminaauth.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.luminaauth.ui.glass.liquid.DampedDragAnimation
import com.luminaauth.ui.glass.liquid.lens
import com.luminaauth.ui.glass.liquid.rememberCombinedBackdrop
import com.luminaauth.ui.glass.liquid.vibrancy
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.material.drawEdgeStroke
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.sign

private val LocalGlassTabScale = staticCompositionLocalOf { { 1f } }

/** Dock 同款玻璃参数：模糊 10dp、底色透明度 0.4 × 0.80 */
private val GLASS_BLUR_RADIUS = 10.dp
private const val GLASS_TINT_STRENGTH = 0.80f

@Composable
internal fun LiquidGlassTabBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDragStateChange: ((Boolean) -> Unit)? = null,
) {
    if (labels.isEmpty()) return
    // 设备不支持 RuntimeShader（或不在 BarBlurHost 内）时降级为普通分段条
    if (LocalBarBlurBackdrop.current == null) {
        GlassTabFallback(labels, selectedIndex, onSelected, modifier, enabled)
        return
    }
    val tabsCount = labels.size
    val index = selectedIndex.coerceIn(0, tabsCount - 1)
    val isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val pillShape = CircleShape
    val accentColor = MiuixTheme.colorScheme.primary
    val tabContentColor = MiuixTheme.colorScheme.onSurface
    val surfaceColor = MiuixTheme.colorScheme.surface
    val containerColor = MiuixTheme.colorScheme.surfaceContainer.copy(
        alpha = 0.4f * GLASS_TINT_STRENGTH,
    )
    // 控件位于页面内部，不能采页面级 backdrop（会采到自己），
    // 这里铺一层与 surface 同色的玻璃取样源，保证模糊/折射参数与 Dock 完全同款。
    // 注意用 onDrawUnderlay 而不是 backgroundColor：backgroundColor 会被 layerBackdrop 节点直接画到屏幕上，
    // 整块矩形填色会在圆角胶囊四角露出灰色直角；onDrawUnderlay 只在采样层里铺底、不上屏，胶囊外不再多出底色。
    val sampleBackdrop = rememberLayerBackdrop(onDrawUnderlay = { drawRect(surfaceColor) })
    val tabsBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val isLeftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()
    var tabWidthPx by remember { mutableFloatStateOf(0f) }
    var totalWidthPx by remember { mutableFloatStateOf(0f) }
    val horizontalPaddingPx = with(density) { 4.dp.toPx() }
    val offsetAnimation = remember { Animatable(0f) }
    val rubberBandPx = with(density) { 4.dp.toPx() }
    val panelOffset by remember(rubberBandPx) {
        derivedStateOf {
            if (totalWidthPx == 0f) 0f else {
                val fraction = (offsetAnimation.value / totalWidthPx).fastCoerceIn(-1f, 1f)
                rubberBandPx * fraction.sign * EaseOut.transform(abs(fraction))
            }
        }
    }
    val latestOnSelected by rememberUpdatedState(onSelected)
    var currentIndex by remember { mutableIntStateOf(index) }
    var dragStartIndex by remember { mutableIntStateOf(index) }
    var dragDistance by remember { mutableFloatStateOf(0f) }

    fun commitSelection(target: Int) {
        if (currentIndex == target) return
        currentIndex = target
        latestOnSelected(target)
    }

    fun resetPanelOffset() {
        animationScope.launch { offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f)) }
    }

    val dragAnimation = remember(animationScope, tabsCount, density, isLeftToRight) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = index.toFloat(),
            valueRange = 0f..(tabsCount - 1).toFloat(),
            onDragStarted = { position ->
                onDragStateChange?.invoke(true)
                dragDistance = 0f
                animationScope.launch(start = CoroutineStart.UNDISPATCHED) { offsetAnimation.snapTo(0f) }
                dragStartIndex = if (tabWidthPx > 0f) {
                    val logicalX = if (isLeftToRight) position.x else totalWidthPx - position.x
                    ((logicalX - horizontalPaddingPx) / tabWidthPx).toInt().coerceIn(0, tabsCount - 1)
                } else {
                    currentIndex
                }
                updateValue(dragStartIndex.toFloat())
            },
            onDragStopped = {
                val target = targetValue.fastRoundToInt().coerceIn(0, tabsCount - 1)
                commitSelection(target)
                updateValue(target.toFloat())
                resetPanelOffset()
                onDragStateChange?.invoke(false)
            },
            onDragCancelled = {
                updateValue(currentIndex.toFloat())
                resetPanelOffset()
                onDragStateChange?.invoke(false)
            },
            onDrag = { amount ->
                if (tabWidthPx > 0f && amount.x != 0f) {
                    dragDistance += amount.x
                    val logicalDistance = if (isLeftToRight) dragDistance else -dragDistance
                    updateValue(dragStartIndex + logicalDistance / tabWidthPx)
                    animationScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        offsetAnimation.snapTo(dragDistance)
                    }
                }
            },
        )
    }
    LaunchedEffect(dragAnimation, index) {
        if (currentIndex != index) {
            currentIndex = index
            dragAnimation.animateToValue(index.toFloat())
        } else if (dragAnimation.pressProgress > 0f) {
            // 翻页手势抢占时按压状态可能没来得及释放，回到页面后兜底复位
            dragAnimation.animateToValue(currentIndex.toFloat())
        }
    }
    val interactiveHighlight = remember(dragAnimation, isLeftToRight) {
        InteractiveHighlight({ dragAnimation.pressProgress }) { size ->
            Offset(
                x = if (isLeftToRight) {
                    (dragAnimation.value + 0.5f) * tabWidthPx + panelOffset
                } else {
                    size.width - (dragAnimation.value + 0.5f) * tabWidthPx + panelOffset
                },
                y = size.height / 2f,
            )
        }
    }
    val baseStroke = rememberGravityStroke(IndicatorSpecular, -45f)
    val pillStroke = rememberGravityStroke(IndicatorSpecular, 90f)
    val combinedBackdrop = rememberCombinedBackdrop(sampleBackdrop, tabsBackdrop)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .onSizeChanged { size ->
                totalWidthPx = size.width.toFloat()
                tabWidthPx = ((totalWidthPx - horizontalPaddingPx * 2) / tabsCount).coerceAtLeast(0f)
            }
            .then(if (enabled) dragAnimation.modifier else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        // 玻璃取样源（表面色层，位于玻璃栏下方）
        Box(
            modifier = Modifier
                .matchParentSize()
                .layerBackdrop(sampleBackdrop),
        )

        Row(
            modifier = Modifier
                .selectableGroup()
                .graphicsLayer { translationX = panelOffset }
                .dropShadow(
                    shape = pillShape,
                    shadow = Shadow(
                        radius = 10.dp,
                        color = Color.Black,
                        alpha = if (isDark) 0.2f else 0.1f,
                    ),
                )
                .drawBackdrop(
                    backdrop = sampleBackdrop,
                    shape = { pillShape },
                    effects = {
                        // Reserve room for the lens and the press scale before sampling the blur.
                        padding = maxOf(padding, 40.dp.toPx())
                        vibrancy()
                        blur(GLASS_BLUR_RADIUS.toPx())
                        lens(24.dp.toPx(), 24.dp.toPx())
                    },
                    layerBlock = {
                        // 翻页/离屏重排时 size.width 可能瞬间为 0，用下限宽度兜底，避免按压缩放被算成几十倍
                        val width = size.width.coerceAtLeast(200.dp.toPx())
                        val progress = dragAnimation.pressProgress.coerceIn(0f, 1f)
                        val scale = lerp(1f, 1f + 16.dp.toPx() / width, progress)
                        scaleX = scale
                        scaleY = scale
                    },
                    onDrawSurface = { drawRect(containerColor) },
                    onDrawFront = { drawEdgeStroke(pillShape, baseStroke, alpha = 0.75f) },
                )
                .then(interactiveHighlight.modifier)
                .height(48.dp)
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(LocalContentColor provides tabContentColor) {
                labels.forEachIndexed { i, label ->
                    GlassTabBarItem(
                        label = label,
                        isSelected = currentIndex == i,
                        onActivate = if (enabled) {
                            {
                                commitSelection(i)
                                dragAnimation.animateToValue(i.toFloat())
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }

        CompositionLocalProvider(
            LocalGlassTabScale provides { lerp(1f, 1.2f, dragAnimation.pressProgress) },
            LocalContentColor provides accentColor,
        ) {
            Row(
                modifier = Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .graphicsLayer { translationX = panelOffset }
                    .fillMaxWidth()
                    .drawBackdrop(
                        backdrop = sampleBackdrop,
                        shape = { pillShape },
                        effects = {
                            padding = maxOf(padding, 24.dp.toPx())
                            vibrancy()
                            blur(GLASS_BLUR_RADIUS.toPx())
                            lens(24.dp.toPx(), 24.dp.toPx())
                        },
                        onDrawSurface = { drawRect(containerColor) },
                    )
                    .then(interactiveHighlight.modifier)
                    .height(40.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                labels.forEach { label ->
                    GlassTabBarItem(label = label, isSelected = false, onActivate = null)
                }
            }
        }

        if (tabWidthPx > 0f) {
            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .graphicsLayer {
                        val offset = dragAnimation.value * tabWidthPx
                        translationX = if (isLeftToRight) offset + panelOffset else -offset + panelOffset
                    }
                    .drawBackdrop(
                        backdrop = combinedBackdrop,
                        shape = { pillShape },
                        effects = {
                            val progress = dragAnimation.pressProgress
                            lens(
                                refractionHeight = 10.dp.toPx() * progress,
                                refractionAmount = 14.dp.toPx() * progress,
                                depthEffect = true,
                                chromaticAberration = 0.5f,
                            )
                        },
                        layerBlock = {
                            scaleX = dragAnimation.scaleX
                            scaleY = dragAnimation.scaleY
                            val velocity = dragAnimation.velocity / 10f
                            scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                            scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                        },
                        onDrawSurface = {
                            val progress = dragAnimation.pressProgress
                            drawRect(
                                color = if (isDark) Color.White.copy(alpha = 0.1f)
                                else Color.Black.copy(alpha = 0.1f),
                                alpha = 1f - progress,
                            )
                            drawRect(Color.Black.copy(alpha = 0.03f * progress))
                        },
                        onDrawFront = {
                            drawEdgeStroke(pillShape, pillStroke, alpha = dragAnimation.pressProgress)
                        },
                    )
                    .height(40.dp)
                    .width(with(density) { tabWidthPx.toDp() }),
            )
        }
    }
}

@Composable
private fun RowScope.GlassTabBarItem(
    label: String,
    isSelected: Boolean,
    onActivate: (() -> Unit)?,
) {
    val scale = LocalGlassTabScale.current
    val interaction = if (onActivate != null) {
        Modifier
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                selected = isSelected
                onClick {
                    onActivate()
                    true
                }
            }
            .onKeyEvent { event ->
                when (event.key) {
                    Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
                        if (event.type == KeyEventType.KeyUp) onActivate()
                        true
                    }
                    else -> false
                }
            }
            .focusable()
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .then(interaction)
            .fillMaxHeight()
            .weight(1f)
            .graphicsLayer {
                val value = scale()
                scaleX = value
                scaleY = value
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
@Composable
private fun GlassTabFallback(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val index = selectedIndex.coerceIn(0, labels.lastIndex)
    val pillColor = MiuixTheme.colorScheme.surfaceContainerHigh
    val textColor = MiuixTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { i, label ->
            val selected = i == index
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(if (selected) pillColor else Color.Transparent)
                    .clickable(enabled = enabled) { onSelected(i) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    fontSize = 14.sp,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
