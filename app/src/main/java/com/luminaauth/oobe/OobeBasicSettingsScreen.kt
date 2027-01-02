package com.luminaauth.oobe

import androidx.compose.runtime.Composable
import com.luminaauth.ui.PluginGenPage

/**
 * OOBE 第三页（基础设置）。
 *
 * 页头保持 HyperOS 4「基础设置」样式（返回按钮 + Compose 自绘齿轮动图 + 「基础设置」大标题，顶部 miuix 模糊，
 * 标题上滑收起为顶部标题），「基础设置」标题以下复用完整的插件生成页面逻辑与内容。
 * 底部「跳过 / 继续」按钮栏由 [OobeSecondActivity] 传入，两键都进入第四页（设置完毕）。
 */
@Composable
internal fun OobeBasicSettingsScreen(
    onBack: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    PluginGenPage(
        onPluginSaved = {},
        onBack = onBack,
        bottomBar = bottomBar,
        oobeBasicSettings = true,
    )
}
