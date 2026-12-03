package com.luminaauth.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.glass.GlassDialog

private const val DIALOG_SLIDE_OUT_MS = 240

/**
 * 官方 miuix GlassDialog 的统一薄封装：
 * 外观、圆角、高光、动效全部来自 miuix-glass，不在本地自绘。
 *
 * [slideDownOnDismiss] = true 时，关闭前先把整张卡片向下滑出屏幕再销毁，
 * 用于「确定/取消后向下滑出」这类交互；默认走 miuix 自带的淡出+缩放。
 */
@Composable
internal fun GlassAlertDialog(
    show: Boolean,
    title: String? = null,
    summary: String? = null,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit = {},
    slideDownOnDismiss: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 先让 Dock 下沉，再弹对话框：避免玻璃 Dock 压在对话框上
    var composed by remember { mutableStateOf(false) }
    val slideOffset = remember { Animatable(0f) }
    // 滑出距离按屏幕高度算，保证不同分辨率都能完整移出屏幕（而不是写死像素值）
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val slideDistance = with(density) {
        (configuration.screenHeightDp.dp + 200.dp).toPx()
    }

    LaunchedEffect(show) {
        if (show) {
            DockVisibility.update(true)
            delay(260)
            slideOffset.snapTo(0f)
            composed = true
        } else {
            if (composed) {
                if (slideDownOnDismiss) {
                    slideOffset.animateTo(
                        slideDistance,
                        animationSpec = tween(DIALOG_SLIDE_OUT_MS, easing = FastOutLinearInEasing),
                    )
                }
                composed = false
                onDismissFinished()
            }
            // 无论是否播放过滑出，收起时都要把 Dock 放回来
            DockVisibility.update(false)
        }
    }

    if (!composed) return

    GlassDialog(
        // 始终以 show=true 组合：关闭动画由本封装接管（先滑出再销毁），
        // 否则 miuix 自带的淡出会与滑出叠加
        show = true,
        title = title,
        summary = summary,
        backdrop = uiGlassBackdrop(),
        modifier = Modifier.graphicsLayer { translationY = slideOffset.value },
        onDismissRequest = onDismissRequest,
        // 统一由本封装在滑出结束后回调，避免 miuix 退场动画重复触发一次
        onDismissFinished = {},
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}
