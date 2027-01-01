package com.luminaauth.oobe

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.rememberLottieComposition
import com.luminaauth.ui.glass.BarBackdropContent
import com.luminaauth.ui.glass.BarBlurHost
import com.luminaauth.ui.glass.BlurredBar
import com.luminaauth.ui.glass.LocalRootBottomBarPadding
import com.luminaauth.ui.icons.MiuixIcons
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

// 与第二页（权限设置）一致的 OOBE actionbar 尺寸
private val OOBE_TOP_BAR_HEIGHT = 98.dp // 50dp 顶部留白 + 40dp 返回按钮 + 8dp 底边距
private val OOBE_ACTIONBAR_TOP = 50.dp
private val OOBE_ACTIONBAR_PADDING_H = 20.dp
private val OOBE_ACTIONBAR_ICON_SIZE = 40.dp

// 页头：齿轮 Lottie + 「基础设置」大标题
private val OOBE_GEAR_TOP = 10.dp
private val OOBE_GEAR_SIZE = 80.dp
private val OOBE_GEAR_BOTTOM_GAP = 8.dp
private val OOBE_TITLE_BOTTOM_GAP = 18.dp // 加上 LazyColumn 的 12dp item 间距后与原标题的 30dp 底边距一致
private val OOBE_HORIZONTAL_PADDING = 16.dp
private val OOBE_CONTENT_BOTTOM_PADDING = 28.dp

/** 大标题顶部滑到顶部模糊栏下边缘时收起为顶部小标题。 */
private val OOBE_COLLAPSE_THRESHOLD = OOBE_GEAR_TOP + OOBE_GEAR_SIZE + OOBE_GEAR_BOTTOM_GAP // 98.dp

/** 顶部小标题从大标题附近滑向 actionbar 标题位置的距离。 */
private val OOBE_TOP_TITLE_ENTER_OFFSET = 24.dp

private const val OOBE_HEADER_KEY = "oobe_basic_settings_header"

/**
 * OOBE 第三页（基础设置）外壳：复用插件生成页的内容，只把页头换成基础设置页头。
 *
 * - 页头包含返回按钮、齿轮 Lottie 动图（只播一次，停在最后一帧）与大标题「基础设置」；
 * - 页面顶部用 miuix 渐进模糊栏（[BlurredBar] + [BarBlurHost]）；
 * - 向上滚动时大标题滑到模糊栏下边缘即收起到顶部 actionbar 标题位置，滑回时还原；
 * - [content] 直接传插件生成页的 LazyListScope 内容，底部固定按钮与弹窗走 [overlay]。
 */
@Composable
internal fun OobePluginGenScaffold(
    onBack: (() -> Unit)?,
    overlay: @Composable () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val collapseThresholdPx = with(density) { OOBE_COLLAPSE_THRESHOLD.toPx() }
    val enterOffsetPx = with(density) { OOBE_TOP_TITLE_ENTER_OFFSET.toPx() }
    val blurEnabled = isRuntimeShaderSupported()

    val collapsed by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 ||
                listState.firstVisibleItemScrollOffset >= collapseThresholdPx
        }
    }
    val topTitleAlpha by animateFloatAsState(
        targetValue = if (collapsed) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "oobeBasicTopTitleAlpha",
    )

    val gearComposition by rememberLottieComposition(
        LottieCompositionSpec.Asset("oobe/basic_settings.json")
    )

    BarBlurHost(enabled = blurEnabled) {
        // OOBE 页面没有自己的 Scaffold，而 miuix GlassDialog / 弹窗依赖 Scaffold 提供的
        // LocalDialogStates 与 MiuixPopupHost；补一层无顶栏 Scaffold，保证一键生成的
        // 账号密码弹窗等能正常显示在页面与底部按钮之上。
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = scheme.surface,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scheme.surface),
        ) {
            BarBackdropContent(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scheme.surface),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .overScrollVertical(),
                        state = listState,
                        contentPadding = PaddingValues(
                            start = OOBE_HORIZONTAL_PADDING,
                            top = OOBE_TOP_BAR_HEIGHT,
                            end = OOBE_HORIZONTAL_PADDING,
                            bottom = OOBE_CONTENT_BOTTOM_PADDING + LocalRootBottomBarPadding.current,
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = OOBE_HEADER_KEY, contentType = "oobe_basic_header") {
                            OobeBasicSettingsHeader(
                                composition = gearComposition,
                                largeTitleAlpha = 1f - topTitleAlpha,
                            )
                        }
                        content()
                    }
                    VerticalScrollBar(
                        adapter = rememberScrollBarAdapter(listState),
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .padding(top = OOBE_TOP_BAR_HEIGHT),
                    )
                    overlay()
                }
            }

            // miuix 顶部模糊栏：返回按钮固定在原位，小标题在大标题滑到模糊栏下沿时移到 actionbar 标题位置
            BlurredBar(topGradient = true) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(OOBE_TOP_BAR_HEIGHT),
                ) {
                    if (onBack != null) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(top = OOBE_ACTIONBAR_TOP, start = OOBE_ACTIONBAR_PADDING_H),
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.size(OOBE_ACTIONBAR_ICON_SIZE),
                            ) {
                                Icon(
                                    imageVector = MiuixIcons.Back,
                                    contentDescription = "返回",
                                    modifier = Modifier.size(24.dp),
                                    tint = scheme.onBackground,
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = OOBE_ACTIONBAR_TOP)
                            .height(OOBE_ACTIONBAR_ICON_SIZE),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "基础设置",
                            modifier = Modifier.graphicsLayer {
                                alpha = topTitleAlpha
                                translationY = (1f - topTitleAlpha) * enterOffsetPx
                            },
                            color = scheme.onBackground,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun OobeBasicSettingsHeader(
    composition: LottieComposition?,
    largeTitleAlpha: Float,
) {
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = OOBE_GEAR_TOP),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LottieAnimation(
            composition = composition,
            iterations = 1,
            modifier = Modifier.size(OOBE_GEAR_SIZE),
        )
        Spacer(Modifier.height(OOBE_GEAR_BOTTOM_GAP))
        Text(
            text = "基础设置",
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 35.dp, end = 35.dp, bottom = OOBE_TITLE_BOTTOM_GAP)
                .graphicsLayer { alpha = largeTitleAlpha },
            style = MiuixTheme.textStyles.title1,
            color = scheme.onBackground,
            textAlign = TextAlign.Center,
        )
    }
}
