package com.luminaauth.oobe

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import kotlin.math.sin

/** FolmeEase.sinOut 在 Compose 的等价曲线：sin(t·π/2)，快进慢停（与第一页一致）。 */
private val SinOutEasing = Easing { t -> sin(t * (Math.PI / 2.0)).toFloat() }

/** FolmeEase.quartOut 在 Compose 的等价曲线：1-(1-t)^4。 */
private val QuartOutEasing = Easing { t -> 1f - (1f - t) * (1f - t) * (1f - t) * (1f - t) }

// —— HyperCeiler provision_congratulation_layout.xml（ReChronoRain/HyperCeiler main）+ dimens.xml 原值 ——
/** logo_image：90dp×90dp（与第一页同一槽位） */
private val LOGO_SLOT_HEIGHT = 90.dp
/** 入场动画：mLogoImageWrapper 从 translationY 100dp → 0 上移淡入（FolmeEase.quartOut(1500L)） */
private val ENTER_TRANSLATION_Y = 100.dp
private const val ENTER_DURATION_MS = 1500
/** startBtnAnim：延迟 1000ms 后 alpha 0→1（FolmeEase.sinOut(450L)），2000ms 后可点 */
private const val BUTTON_DELAY_MS = 1000
private const val BUTTON_FADE_MS = 450
private const val BUTTON_ENABLE_DELAY_MS = 2000
/** 点「开始使用」：logo 区与按钮一起 alpha 1→0、scale 1→0.8（FolmeEase.sinOut(360L)） */
private const val EXIT_DURATION_MS = 360
private const val EXIT_SCALE = 0.8f
/** next_container：距底 44dp、左右 20dp；next：50dp 高，最宽 336dp（角 16dp） */
private val NEXT_CONTAINER_MARGIN_BOTTOM = 44.dp
private val NEXT_CONTAINER_PADDING_H = 20.dp
private val NEXT_HEIGHT = 50.dp
private val NEXT_MAX_WIDTH = 336.dp
private val NEXT_CORNER = 16.dp
/** system_state_text：marginTop 30dp、24sp、#BF000000、mipro-regular */
private val STATE_TEXT_MARGIN_TOP = 30.dp
private val STATE_TEXT_COLOR = Color(0xBF000000)
/** 与第一页相同的 Logo 图形中心补偿（100dp 盒内 245dp foreground 可见图形偏下 11.39dp） */
private val LOGO_GLYPH_CENTER_OFFSET = 11.4.dp

/**
 * 按钮 btn_bg 混色，照抄 CongratulationFragment.setupBlurBackground：
 * `setupViewBlur(mNext, true, new int[]{-12763843, -15021056}, new int[]{100, 106})`
 * 颜色 0xFF3D3D3D / 0xFF1ACC00；100 = LinearLight、106 = Lab。
 */
private val FINISH_BUTTON_BLEND = listOf(
    BlendColorEntry(Color(0xFF3D3D3D), BlurBlendMode.LinearLight),
    BlendColorEntry(Color(0xFF1ACC00), BlurBlendMode.Lab),
)

/**
 * 「设置完毕」文字混色，照抄 CongratulationFragment：
 * `setupViewBlur(mSystemStateText, true, new int[]{-869915098, -1724697805}, new int[]{19, 3})`
 * 颜色 0xCC262626 / 0x99333333；19 = ColorBurn、3 = SrcOver。
 */
private val FINISH_STATE_TEXT_BLEND = listOf(
    BlendColorEntry(Color(0xCC262626), BlurBlendMode.ColorBurn),
    BlendColorEntry(Color(0x99333333), BlurBlendMode.SrcOver),
)

/**
 * OOBE 第四页（最后一页「设置完毕」）。
 *
 * 照 ReChronoRain/HyperCeiler main 的 `CongratulationFragment` + `provision_congratulation_layout.xml` 复刻：
 * - 背景：与第一页同一套 glow.glsl 流光光晕（`attachView(mGlowEffectView, 0.2f, …)` + `GlowController.start(false)`，
 *   不播 admission 入场光圈）；不支持 RuntimeShader 时退回关于页 `BgEffectBackground`。
 * - 竖向布局照抄 LinearLayout 权重：space_top weight 18 → logo_content weight 40（顶部居中 logo_image_wrapper：
 *   90dp logo → 20dp → 字标 → 30dp → 24sp「设置完毕」；底部 next_container：距底 44dp、左右 20dp，
 *   50dp 高、最宽 336dp 的 16dp 圆角按钮「开始使用」）→ space_bottom weight 0.2。
 * - Logo、字标混色沿用关于页/第一页的 `textureBlur`（LogoBlend_Light 三色与 setupLogoBlur 原值一致）；
 *   「设置完毕」文字用原版两色混色；按钮 blur 分支用两色混色，不支持 RenderEffect 时退回原版
 *   `provision_next_btn_background`（16dp 圆角、60% 黑）。
 * - 入场动画：startLogoAnim（alpha 0→1、translationY 100dp→0，quartOut 1500ms）→ startBtnAnim
 *   （延迟 1000ms，alpha 0→1，sinOut 450ms；2000ms 后按钮可点）。
 * - 点「开始使用」：startPageAnim（logo 区与按钮一起 alpha→0、scale→0.8，sinOut 360ms），随后进主界面。
 */
@Composable
internal fun OobeFinishScreen(
    modifier: Modifier = Modifier,
    onStart: () -> Unit = {},
) {
    val enableBlur = LocalEnableBlur.current
    // 按钮是否走 HyperCeiler 的 blur 分支（setupViewBlur + provision_next_btn_background）；
    // 不支持 RenderEffect 时走 lite：#99000000 的 16dp 圆角矩形
    val useBlurButton = enableBlur && remember { isRenderEffectSupported() }
    val isInDark = isInDarkTheme()
    val glowSupported = remember { isRuntimeShaderSupported() }
    // 关于页的流光背景只作为不支持 glow 时的回退（与第一页相同的判定）
    val effectBackground = remember(enableBlur) {
        glowSupported && enableBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
    }
    val logoBlend = remember(isInDark) {
        if (isInDark) ColorBlendToken.LogoBlend_Dark else ColorBlendToken.LogoBlend_Light
    }
    val backdrop = rememberLayerBackdrop()

    // —— 入场动画状态（CongratulationFragment.startLogoAnim / startBtnAnim）
    val enter = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }
    val buttonAlpha = remember { Animatable(0f) }
    var buttonEnabled by remember { mutableStateOf(false) }
    var exiting by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        // startLogoAnim：mLogoImageWrapper alpha 0→1、translationY 100dp→0，FolmeEase.quartOut(1500L)
        launch { enter.animateTo(1f, tween(durationMillis = ENTER_DURATION_MS, easing = QuartOutEasing)) }
        // startBtnAnim：延迟 1000ms 后 alpha 0→1，FolmeEase.sinOut(450L)
        launch {
            delay(BUTTON_DELAY_MS.toLong())
            buttonAlpha.animateTo(1f, tween(durationMillis = BUTTON_FADE_MS, easing = SinOutEasing))
        }
        // postDelayed(2000L) 后按钮才可点
        launch {
            delay(BUTTON_ENABLE_DELAY_MS.toLong())
            buttonEnabled = true
        }
    }

    // startPageAnim：点「开始使用」后 logo 区与按钮一起 alpha→0、scale→0.8，动画结束后进主界面
    LaunchedEffect(exiting) {
        if (!exiting) return@LaunchedEffect
        exit.animateTo(1f, tween(durationMillis = EXIT_DURATION_MS, easing = SinOutEasing))
        onStart()
    }

    val finishContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // space_top：weight 18
            Spacer(Modifier.weight(18f))

            // logo_content RelativeLayout：weight 40
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(40f),
            ) {
                // logo_image_wrapper（LinearLayout gravity=center_horizontal, vertical）：
                // logo_image 90dp → text_logo_image（距上 20dp）→ system_state_text（距上 30dp）
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .graphicsLayer {
                            // startLogoAnim：alpha 0→1、translationY 100dp→0；点按钮后 alpha→0、scale→0.8
                            alpha = enter.value * (1f - exit.value)
                            translationY = (1f - enter.value) * ENTER_TRANSLATION_Y.toPx()
                            val s = 1f - (1f - EXIT_SCALE) * exit.value
                            scaleX = s
                            scaleY = s
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // logo_image：90dp 槽位（与第一页同一套：100dp 裁剪盒 + 245dp foreground + textureBlur）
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
                                // 必须 requiredSize：外层 90dp 槽位会把 size(100.dp) 的高度压成 90dp
                                .requiredSize(100.dp)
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

                    // text_logo_image（320dp×45.28dp，marginTop 20dp）：用第一页同一套字标（app 名称 35sp 粗体），
                    // padding 按字体自带行距折算（20 + 2.74 - 7.7 ≈ 15dp）+ 第一页同款底部 5dp
                    Text(
                        modifier = Modifier
                            .padding(top = 15.dp, bottom = 5.dp)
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
                        text = stringResource(R.string.app_name),
                        color = colorScheme.onBackground,
                        fontWeight = FontWeight.Bold,
                        fontSize = 35.sp,
                    )

                    // system_state_text：marginTop 30dp、24sp、#BF000000、mipro-regular
                    Text(
                        modifier = Modifier
                            .padding(top = STATE_TEXT_MARGIN_TOP)
                            .then(
                                if (enableBlur) {
                                    Modifier.textureBlur(
                                        backdrop = backdrop,
                                        shape = RoundedCornerShape(0.dp),
                                        blurRadius = 150f,
                                        colors = BlurColors(blendColors = FINISH_STATE_TEXT_BLEND),
                                        contentBlendMode = ComposeBlendMode.DstIn,
                                        enabled = true,
                                    )
                                } else Modifier
                            ),
                        text = "设置完毕",
                        color = STATE_TEXT_COLOR,
                        fontWeight = FontWeight.Normal,
                        fontSize = 24.sp,
                    )
                }

                // next_container：alignParentBottom、marginBottom 44dp、paddingHorizontal 20dp
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(
                            start = NEXT_CONTAINER_PADDING_H,
                            end = NEXT_CONTAINER_PADDING_H,
                            bottom = NEXT_CONTAINER_MARGIN_BOTTOM,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    OobeFinishButton(
                        useBlur = useBlurButton,
                        backdrop = backdrop,
                        enabled = buttonEnabled && !exiting,
                        onClick = { if (buttonEnabled && !exiting) exiting = true },
                        modifier = Modifier.graphicsLayer {
                            // startBtnAnim：alpha 0→1；点按钮后 alpha→0、scale→0.8
                            alpha = buttonAlpha.value * (1f - exit.value)
                            val s = 1f - (1f - EXIT_SCALE) * exit.value
                            scaleX = s
                            scaleY = s
                        },
                    )
                }
            }

            // space_bottom：weight 0.2
            Spacer(Modifier.weight(0.2f))
        }
    }

    // 正常路径：HyperCeiler OOBE 的流光光晕背景（glow.glsl），不播 admission 入场光圈；着色器构造失败时退回关于页背景
    val glowPainter = remember(glowSupported) {
        if (glowSupported) runCatching { OobeGlowPainter() }.getOrNull() else null
    }

    if (glowPainter != null) {
        Box(modifier = modifier.fillMaxSize()) {
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(backdrop)
                    .oobeGlowDraw(
                        painter = glowPainter,
                        admission = false,
                        circleYOffset = { 0f },
                    )
            )
            finishContent()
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
            Box(modifier = Modifier.fillMaxSize()) {
                finishContent()
            }
        }
    }
}

/**
 * 底部「开始使用」按钮，照抄 CongratulationFragment 的 mNext：
 * - next：match_parent × 50dp、maxWidth 336dp（外层 next_container 左右 20dp）；
 * - blur 分支：`setupViewBlur(mNext, true, {-12763843, -15021056}, {100, 106})` + `provision_next_btn_background`
 *   → 16dp 圆角 textureBlur 混色 [FINISH_BUTTON_BLEND]；
 * - lite 分支（无 RenderEffect / 模糊关闭）：`provision_next_btn_background` 原值（16dp 圆角、#99000000）；
 * - 文字「开始使用」17sp、白色、居中。
 */
@Composable
private fun OobeFinishButton(
    useBlur: Boolean,
    backdrop: LayerBackdrop,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .widthIn(max = NEXT_MAX_WIDTH)
            .fillMaxWidth()
            .height(NEXT_HEIGHT)
            .then(
                if (useBlur) {
                    Modifier.textureBlur(
                        backdrop = backdrop,
                        shape = RoundedCornerShape(NEXT_CORNER),
                        blurRadius = 150f,
                        colors = BlurColors(blendColors = FINISH_BUTTON_BLEND),
                        enabled = true,
                    )
                } else {
                    Modifier.background(Color(0x99000000), RoundedCornerShape(NEXT_CORNER))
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
            text = "开始使用",
            color = Color.White,
            fontSize = 17.sp,
        )
    }
}
