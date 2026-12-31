package com.luminaauth.oobe

import android.graphics.Rect
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminaauth.R
import com.luminaauth.abouteffect.BgEffectBackground
import com.luminaauth.abouteffect.ColorBlendToken
import com.luminaauth.abouteffect.LocalEnableBlur
import com.luminaauth.abouteffect.isInDarkTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import androidx.compose.ui.graphics.BlendMode as ComposeBlendMode
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** HyperCeiler AnimHelper 里 FolmeEase.sinOut 在 Compose 的等价曲线：sin(t·π/2)，快进慢停。 */
private val SinOutEasing = Easing { t -> sin(t * (Math.PI / 2.0)).toFloat() }

/** HyperCeiler AnimHelper 里 FolmeEase.cubicOut 在 Compose 的等价曲线：1-(1-t)^3。 */
private val CubicOutEasing = Easing { t -> 1f - (1f - t) * (1f - t) * (1f - t) }

private val BUTTON_RADIUS = 35.dp

// —— HyperCeiler provision_startup_layout.xml / dimens.xml 原值 ——
/** logo_image：90dp×90dp */
private val LOGO_SLOT_HEIGHT = 90.dp
/** next_layout：padding 4.5dp；provision_next_button_size：70dp；next_arrow：29dp×20dp */
private val NEXT_LAYOUT_PADDING = 4.5.dp
private val NEXT_BUTTON_SIZE = 70.dp
private val NEXT_ARROW_WIDTH = 29.dp
private val NEXT_ARROW_HEIGHT = 20.dp

/**
 * 关于页 Logo 是 100dp 裁剪盒里居中放 245dp 的 ic_launcher_foreground
 * （108 视口，图形占 y 42..80）：可见图形在盒内范围是 22.78dp..100dp，
 * 中心 61.39dp 比盒中心偏下 11.39dp。放进 HyperCeiler 的 90dp logo 槽位时上移这么多，
 * 让可见图形的中心落在槽位中心（= HyperCeiler logo_image 的中心）。
 */
private val LOGO_GLYPH_CENTER_OFFSET = 11.4.dp

/**
 * 按钮圆形 blur 混色，照抄 HyperCeiler StartupFragment：
 * `BlurUtils.setupViewBlur(mNext, true, new int[]{-13750738, -15011328}, new int[]{100, 106})`
 * 颜色 0xFF2E2E2E / 0xFF1AF200；100 = LinearLight、106 = Lab（MIUI 混色模式 id，与 BlurBlendMode 枚举值一致）。
 * 对应 miuix blur shader 的两层 blend：先 LinearLight 再 Lab。
 */
private val NEXT_BUTTON_BLEND = listOf(
    BlendColorEntry(Color(0xFF2E2E2E), BlurBlendMode.LinearLight),
    BlendColorEntry(Color(0xFF1AF200), BlurBlendMode.Lab),
)

/**
 * OOBE 第一页与 [OobeActivity] 之间的共享状态，对应 HyperCeiler StartupFragment 里对
 * mNextLayout / mNext 的显隐控制（hideNextButtonState / restoreNextButtonState / IS_START_ANIMA）。
 */
@Stable
internal class OobeWelcomeState {
    /** 按钮在窗口坐标系中的像素矩形（onGloballyPositioned 写入），PixelCopy 圆形截图与 ScaleUp 转场用。 */
    var buttonBoundsInWindow: Rect = Rect()

    /** 是否隐藏按钮：ScaleUp exitStarted 回调置 true；从第二页返回时先隐藏 505ms。 */
    var buttonHidden by mutableStateOf(false)

    /** 点击锁定：一次点击只触发一次转场，返回第一页时复位（等价 HyperCeiler 的 lastClickTime 防抖）。 */
    var clicked by mutableStateOf(false)

    /** Compose 回退展开动画请求计数：真 ScaleUp 不可用时由 [OobeActivity] 自增触发。 */
    var fallbackExpand by mutableIntStateOf(0)

    /** 页面复位计数：返回第一页时由 [OobeActivity] 自增，把回退展开的动画状态还原。 */
    var resetCounter by mutableIntStateOf(0)
}

/**
 * OOBE 第一页（欢迎页）。
 *
 * 背景：HyperCeiler OOBE 的 glow.glsl 流光光晕（[OobeGlowModifier] + [OobeGlowPainter]），
 * 首次进入时带 admission 光圈（uShowCircle）从字标位置扩散 + 遮罩揭开，之后是持续流动的流光背景；
 * 不支持 RuntimeShader 的系统退回关于页的 `BgEffectBackground`。
 * Logo 与软件名称沿用关于页的 `textureBlur` 混色（backdrop 接在流光背景上）。
 * 整页不可上下左右滚动；竖向布局照抄 HyperCeiler provision_startup_layout.xml 的
 * 权重 [30][logo 90dp][40（字标贴顶 + 按钮贴底）][20]，各项的上下位置与 HyperCeiler OOBE 一致。
 * 圆形按钮照抄 HyperCeiler 的 blur 分支（70dp 圆形 textureBlur + provision_icon_arrow 箭头）。
 *
 * 动画照 HyperCeiler OOBE（library/provision）：
 * 1. 入场：AnimHelper.startPageLogoAnim / startPageBtnAnim（仅 firstBoot）
 * 2. 点击按钮：真 ScaleUp（PixelCopy 圆形截图 + ActivityOptions）由 [OobeActivity] 发起；
 *    不可用时由 fallbackExpand 触发这里的 Compose 圆形放大回退动画。
 */
@Composable
internal fun OobeWelcomeScreen(
    state: OobeWelcomeState,
    firstBoot: Boolean,
    modifier: Modifier = Modifier,
    onNextClick: (Rect, Int) -> Unit = { _, _ -> },
    onFallbackExpandFinished: () -> Unit = {},
) {
    val enableBlur = LocalEnableBlur.current
    // 按钮是否走 HyperCeiler 的 blur 分支（MiuiBlurUtils.setViewBlurMode(3) + 两个 blender color）；
    // 不支持 RenderEffect 时走 lite 分支（provision_next_lite，60% 黑圆 + 内嵌白箭头）
    val useBlurButton = enableBlur && remember { isRenderEffectSupported() }
    val isInDark = isInDarkTheme()
    val glowSupported = remember { isRuntimeShaderSupported() }
    // 关于页的流光背景只作为不支持 glow 时的回退（与 vc314 相同的判定）
    val effectBackground = remember(enableBlur) {
        glowSupported && enableBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
    }
    // HyperCeiler getAnimForeGroundColor：模糊开启 #00ffffff，关闭 #99000000
    val foregroundColor = if (glowSupported && enableBlur) 0x00FFFFFF else 0x99000000.toInt()
    val logoBlend = remember(isInDark) {
        if (isInDark) ColorBlendToken.LogoBlend_Dark else ColorBlendToken.LogoBlend_Light
    }
    val backdrop = rememberLayerBackdrop()

    val density = LocalDensity.current
    val buttonRadiusPx = with(density) { BUTTON_RADIUS.toPx() }

    // —— 入场动画状态（HyperCeiler startPageLogoAnim / startPageBtnAnim 初值；非首次进入直接是终态）
    val logoScale = remember { Animatable(if (firstBoot) 0.5f else 1f) }
    val logoAlpha = remember { Animatable(if (firstBoot) 0f else 1f) }
    val titleScale = remember { Animatable(if (firstBoot) 0.5f else 1f) }
    val titleAlpha = remember { Animatable(if (firstBoot) 0f else 1f) }
    val buttonScale = remember { Animatable(if (firstBoot) 0.9f else 1f) }
    val buttonAlpha = remember { Animatable(if (firstBoot) 0f else 1f) }

    // —— Compose 回退展开（ScaleUp 不可用）状态
    val expand = remember { Animatable(0f) }
    val heroAlpha = remember { Animatable(1f) }
    var expanding by remember { mutableStateOf(false) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var buttonCenter by remember { mutableStateOf(Offset.Zero) }

    // 按钮圆形放大到盖住整屏需要的倍率：按钮中心到最远屏幕角的距离 / 按钮半径
    val coverScale = remember(rootSize, buttonCenter, buttonRadiusPx) {
        if (rootSize.width == 0 || rootSize.height == 0 || buttonCenter == Offset.Zero) {
            1f
        } else {
            val dx = max(buttonCenter.x, rootSize.width - buttonCenter.x)
            val dy = max(buttonCenter.y, rootSize.height - buttonCenter.y)
            hypot(dx.toDouble(), dy.toDouble()).toFloat() / buttonRadiusPx * 1.05f
        }
    }

    // 流光光晕的入场光圈圆心：GlowController.setCircleYOffsetWithView(mLogoImageWrapper, mRenderViewLayout)
    var circleYOffset by remember { mutableFloatStateOf(0.1f) }

    // 入场动画：等价于 StartupFragment.onWindowFocusChanged(hasFocus=true) 首次触发的那一组
    LaunchedEffect(firstBoot) {
        if (!firstBoot) return@LaunchedEffect
        // startPageLogoAnim（Logo 与字标各跑一遍）：
        // scale 0.5 → 0.95 sinOut(440ms) → 1.0 cubicOut(700ms)；alpha 0 → 1，延迟 60ms
        launch {
            launch {
                logoScale.animateTo(0.95f, tween(durationMillis = 440, easing = SinOutEasing))
                logoScale.animateTo(1f, tween(durationMillis = 700, easing = CubicOutEasing))
            }
            launch {
                titleScale.animateTo(0.95f, tween(durationMillis = 440, easing = SinOutEasing))
                titleScale.animateTo(1f, tween(durationMillis = 700, easing = CubicOutEasing))
            }
            launch {
                delay(60)
                logoAlpha.animateTo(1f, tween(durationMillis = 300, easing = CubicOutEasing))
            }
            launch {
                delay(60)
                titleAlpha.animateTo(1f, tween(durationMillis = 300, easing = CubicOutEasing))
            }
        }
        // startPageBtnAnim：延迟 1340ms，alpha 0 → 1、scale 0.9 → 1，cubicOut(450ms)
        launch {
            delay(1340)
            launch { buttonAlpha.animateTo(1f, tween(durationMillis = 450, easing = CubicOutEasing)) }
            buttonScale.animateTo(1f, tween(durationMillis = 450, easing = CubicOutEasing))
        }
    }

    // 回退展开动画：真 ScaleUp 不可用时由 Activity 自增 fallbackExpand 触发
    LaunchedEffect(state.fallbackExpand) {
        if (state.fallbackExpand == 0) return@LaunchedEffect
        expanding = true
        expand.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 520, easing = CubicOutEasing),
        )
        heroAlpha.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = 180, easing = CubicOutEasing),
        )
        onFallbackExpandFinished()
    }

    // 从第二页返回后复位回退展开状态（真 ScaleUp 路径下这些值本来就是初值，无副作用）
    LaunchedEffect(state.resetCounter) {
        if (state.resetCounter > 0) {
            expand.snapTo(0f)
            heroAlpha.snapTo(1f)
            expanding = false
        }
    }

    val welcomeContent: @Composable BoxScope.() -> Unit = {
        // 布局照 HyperCeiler provision_startup_layout.xml 的竖向 LinearLayout：
        //   [weight 30 的占位 RelativeLayout]
        //   [logo_image 90dp×90dp，水平居中]
        //   [weight 40 的 RelativeLayout：顶部居中 text_logo_image（logo_image_wrapper，距顶 20dp）；
        //    底部居中 next_layout（padding 4.5dp，内含 70dp 圆按钮 + 居中的 29×20dp 箭头）]
        //   [weight 20 的 Space]
        // 整页从屏幕最顶（状态栏后面）开始分段，与 HyperCeiler edge-to-edge 的坐标系一致，不再加 statusBarsPadding。
        Column(
            modifier = Modifier
                .fillMaxSize()
                // 展开时第一页内容整体淡出（与圆形放大同步）
                .graphicsLayer { alpha = 1f - expand.value },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(30f))

            // logo_image 槽位（90dp）：我们的 Logo 仍用关于页那套 100dp 裁剪盒 + 245dp textureBlur 图，
            // 上移 LOGO_GLYPH_CENTER_OFFSET 让可见图形中心对齐槽位中心
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(LOGO_SLOT_HEIGHT),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .offset(y = -LOGO_GLYPH_CENTER_OFFSET)
                        // 必须 requiredSize：外层 90dp 槽位会把 size(100.dp) 的高度压成 90dp，Logo 就被压扁了
                        .requiredSize(100.dp)
                        .graphicsLayer {
                            scaleX = logoScale.value
                            scaleY = logoScale.value
                            alpha = logoAlpha.value
                        }
                        .clipToBounds(),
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
            }

            // weight 40 的 RelativeLayout：字标贴顶、按钮贴底
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(40f),
            ) {
                Text(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        // HyperCeiler text_logo_image 距该行顶部 20dp，其 vector 顶部还留白 4.3/71（折合 2.74dp）；
                        // 我们的 35sp Text 自带约 7.7dp 顶部行距，padding 取 20 + 2.74 - 7.7 ≈ 15dp 让字形顶端落在同一高度
                        .padding(top = 15.dp, bottom = 5.dp)
                        .graphicsLayer {
                            scaleX = titleScale.value
                            scaleY = titleScale.value
                            alpha = titleAlpha.value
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
                        )
                        .onGloballyPositioned { coordinates ->
                            // (rootHeight / 2 - 字标中心 y) / rootHeight，对应 setCircleYOffsetWithView
                            val rootHeight = rootSize.height
                            if (rootHeight > 0) {
                                val centerY = coordinates.positionInRoot().y + coordinates.size.height / 2f
                                circleYOffset = ((rootHeight / 2f) - centerY) / rootHeight
                            }
                        },
                    text = stringResource(R.string.app_name),
                    color = colorScheme.onBackground,
                    fontWeight = FontWeight.Bold,
                    fontSize = 35.sp,
                )

                // next_layout：alignParentBottom + padding 4.5dp
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(NEXT_LAYOUT_PADDING),
                ) {
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                // 回退展开时把按钮（圆形截图）整体放大到盖满屏幕，Hero 层
                                val grow = if (expanding) 1f + (coverScale - 1f) * expand.value else 1f
                                val s = buttonScale.value * grow
                                val visible = if (state.buttonHidden) 0f else 1f
                                scaleX = s
                                scaleY = s
                                alpha = buttonAlpha.value * heroAlpha.value * visible
                            }
                            .onGloballyPositioned { coordinates ->
                                val bounds = coordinates.boundsInWindow()
                                state.buttonBoundsInWindow = Rect(
                                    bounds.left.roundToInt(),
                                    bounds.top.roundToInt(),
                                    bounds.right.roundToInt(),
                                    bounds.bottom.roundToInt(),
                                )
                                val pos = coordinates.positionInRoot()
                                buttonCenter = Offset(
                                    pos.x + coordinates.size.width / 2f,
                                    pos.y + coordinates.size.height / 2f,
                                )
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                // StartupFragment.mNextClickListener：点击后抓圆形位图 → makeScaleUpAnim → 带 options 启动第二页
                                if (!state.clicked && !state.buttonHidden && buttonAlpha.value >= 1f) {
                                    state.clicked = true
                                    onNextClick(Rect(state.buttonBoundsInWindow), foregroundColor)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        OobeNextButton(useBlur = useBlurButton, backdrop = backdrop)
                    }
                }
            }

            Spacer(Modifier.weight(20f))
        }
    }

    // 正常路径：HyperCeiler OOBE 的流光光晕背景（glow.glsl）；着色器构造失败时退回关于页背景
    val glowPainter = remember(glowSupported) {
        if (glowSupported) runCatching { OobeGlowPainter() }.getOrNull() else null
    }

    if (glowPainter != null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onSizeChanged { rootSize = it },
        ) {
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(backdrop)
                    .oobeGlowDraw(
                        painter = glowPainter,
                        admission = firstBoot,
                        circleYOffset = { circleYOffset },
                    )
            )
            welcomeContent()
        }
    } else {
        BgEffectBackground(
            dynamicBackground = effectBackground,
            modifier = modifier.fillMaxSize(),
            bgModifier = Modifier.layerBackdrop(backdrop),
            isFullSize = true,
            effectBackground = effectBackground,
            alpha = { 1f },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { rootSize = it },
            ) {
                welcomeContent()
            }
        }
    }
}

/**
 * 圆形下一步按钮，照抄 HyperCeiler provision 的 blur 分支（StartupFragment.onViewCreated）：
 * - 70dp 白圆（provision_next.xml）只是 MIUI blur 的遮罩，这里用 miuix `textureBlur` 的 `shape = CircleShape` 代替；
 * - 混色 `BlurUtils.setupViewBlur(mNext, true, {0xFF2E2E2E, 0xFF1AF200}, {100, 106})` → [NEXT_BUTTON_BLEND]；
 * - 箭头单独一层：29dp×20dp 的 `provision_icon_arrow.xml`（31×22 viewport，居中 Fit）。
 * 不支持 RenderEffect / 模糊关闭时走 lite 分支 `provision_next_lite.xml`（70dp，60% 黑圆 + 内嵌白箭头）。
 */
@Composable
private fun OobeNextButton(useBlur: Boolean, backdrop: LayerBackdrop) {
    if (useBlur) {
        Box(
            modifier = Modifier
                .size(NEXT_BUTTON_SIZE)
                .textureBlur(
                    backdrop = backdrop,
                    shape = CircleShape,
                    blurRadius = 150f,
                    colors = BlurColors(blendColors = NEXT_BUTTON_BLEND),
                    enabled = true,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(id = R.drawable.provision_icon_arrow),
                contentDescription = null,
                modifier = Modifier.size(NEXT_ARROW_WIDTH, NEXT_ARROW_HEIGHT),
            )
        }
    } else {
        Image(
            painter = painterResource(id = R.drawable.provision_next_lite),
            contentDescription = null,
            modifier = Modifier.size(NEXT_BUTTON_SIZE),
        )
    }
}
