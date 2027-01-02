package com.luminaauth.oobe

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.luminaauth.abouteffect.LocalEnableBlur
import com.luminaauth.theme.LuminaAuthTheme
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

// 与第二页（权限设置）底部按钮保持同一套尺寸：按钮高 50dp、距底 44dp、左右 12dp、间距 12dp
private val OOBE_BOTTOM_BUTTON_HEIGHT = 50.dp
private val OOBE_BOTTOM_MARGIN_BOTTOM = 44.dp

/** 第二页（权限设置）与第三页（基础设置）的 pager 页序号 */
private const val PAGE_PERMISSION = 0
private const val PAGE_BASIC_SETTINGS = 1

/**
 * OOBE 第二页（权限设置）与第三页（基础设置）共用的承载 Activity。
 *
 * 两页放在同一个 Activity 里，和高级设置页一样用 [HorizontalPager] 承载左右翻页（可滑动、可点按钮翻页）：
 * - 第二页 [OobePermissionScreen]：照 HyperCeiler provision 权限设置页布局的 4 项权限清单
 *   （定位 / 通知 / 电池优化 / 自启动），顶部换成 HyperOS 4 OOBE 的Compose 自绘小锁动图；
 *   点返回（左上角箭头 / 系统返回）回到第一页；点「继续」（必须权限齐全）或「跳过」翻到第三页。
 * - 第三页 [OobeBasicSettingsScreen]：保留 HyperOS 4 OOBE 的「基础设置」页头（Compose 自绘齿轮动图 + 大标题 +
 *   顶部 miuix 模糊/折叠标题），标题以下复用插件生成页面内容；底部保留「跳过 / 继续」按钮栏
 *   （[OobeBottomBar]），两键都进入第四页（设置完毕）。
 */
class OobeSecondActivity : ComponentActivity() {

    /** 正在去第四页（防「跳过 / 继续」连点开出两个第四页），onResume 时复位（第四页返回后可再次进入） */
    private var launchingFourth = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LuminaAuthTheme(forceLight = true) {
                CompositionLocalProvider(LocalEnableBlur provides true) {
                    val pagerState = rememberPagerState(pageCount = { 2 })
                    val coroutineScope = rememberCoroutineScope()
                    // 第三页系统返回翻回第二页（与之前独立 Activity 时的回退行为一致）；第二页返回仍交给系统 finish
                    BackHandler(enabled = pagerState.currentPage == PAGE_BASIC_SETTINGS) {
                        coroutineScope.launch { pagerState.animateScrollToPage(PAGE_PERMISSION) }
                    }
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                    ) { page ->
                        when (page) {
                            PAGE_PERMISSION -> OobePermissionScreen(
                                onBack = { finish() },
                                onFinish = {
                                    coroutineScope.launch {
                                        pagerState.animateScrollToPage(PAGE_BASIC_SETTINGS)
                                    }
                                },
                            )
                            else -> OobeBasicSettingsScreen(
                                onBack = {
                                    coroutineScope.launch {
                                        pagerState.animateScrollToPage(PAGE_PERMISSION)
                                    }
                                },
                                bottomBar = {
                                    OobeBottomBar(
                                        onSkip = { startFourthPage() },
                                        onContinue = { startFourthPage() },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        launchingFourth = false
    }

    /** 进入 OOBE 第四页（最后一页「设置完毕」）。 */
    private fun startFourthPage() {
        if (launchingFourth || isFinishing || isDestroyed) return
        launchingFourth = true
        startActivity(Intent(this, OobeFourthActivity::class.java))
    }
}

/** OOBE 第三页底部按钮栏：「跳过」在左（miuix TextButton）、「继续」在右（miuix 主色 Button），等宽，压在列表底部。 */
@Composable
private fun OobeBottomBar(
    onSkip: () -> Unit,
    onContinue: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 先铺底色再避让导航栏：按钮栏不透明，滚动的列表内容不会从按钮后面透出来
            .background(scheme.surface)
            .navigationBarsPadding()
            .padding(start = 12.dp, end = 12.dp, bottom = OOBE_BOTTOM_MARGIN_BOTTOM),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            text = "跳过",
            onClick = onSkip,
            modifier = Modifier
                .weight(1f)
                .height(OOBE_BOTTOM_BUTTON_HEIGHT),
        )
        Button(
            onClick = onContinue,
            modifier = Modifier
                .weight(1f)
                .height(OOBE_BOTTOM_BUTTON_HEIGHT),
            colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            Text("继续")
        }
    }
}
