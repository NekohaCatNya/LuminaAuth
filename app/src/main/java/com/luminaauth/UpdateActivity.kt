package com.luminaauth

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.luminaauth.about.AboutUiState
import com.luminaauth.about.UpdateScreenMiuix
import com.luminaauth.abouteffect.ColorBlendToken
import com.luminaauth.abouteffect.LocalEnableBlur
import com.luminaauth.abouteffect.isInDarkTheme
import com.luminaauth.theme.LuminaAuthTheme
import com.luminaauth.ui.glass.BarBlurHost
import com.luminaauth.ui.glass.GlassAlertDialog
import com.luminaauth.ui.glass.LocalBarBlurBackdrop
import com.luminaauth.ui.glass.uiGlassBackdrop
import com.luminaauth.ui.icons.MiuixIcons
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import java.io.File
import java.util.Locale

/**
 * 应用更新页：关于页的「检查更新」入口会跳转到这里。
 * 页面背景与关于页共用同一套动态流光效果，但不显示关于页的 Logo 和品牌文字。
 */
class UpdateActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LuminaAuthTheme {
                BarBlurHost(
                    enabled = isRuntimeShaderSupported(),
                    liquidGlassEnabled = true,
                ) {
                    CompositionLocalProvider(LocalEnableBlur provides true) {
                        UpdateRouteMiuix(onBack = { finish() })
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateRouteMiuix(onBack: () -> Unit) {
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

    var stableState by remember { mutableStateOf<ChannelUi>(ChannelUi.Checking) }
    var prereleaseState by remember { mutableStateOf<ChannelUi>(ChannelUi.Checking) }
    var stableReload by remember { mutableIntStateOf(0) }
    var prereleaseReload by remember { mutableIntStateOf(0) }

    LaunchedEffect(stableReload) {
        stableState = ChannelUi.Checking
        stableState = UpdateChecker.checkChannel(
            context = context,
            currentVersion = currentVersion,
            currentVc = currentVc,
            channel = UpdateChecker.Channel.Stable,
        ).toChannelUi()
    }
    LaunchedEffect(prereleaseReload) {
        prereleaseState = ChannelUi.Checking
        prereleaseState = UpdateChecker.checkChannel(
            context = context,
            currentVersion = currentVersion,
            currentVc = currentVc,
            channel = UpdateChecker.Channel.Prerelease,
        ).toChannelUi()
    }

    var showUpdateDialog by remember { mutableStateOf(false) }
    var dialogRelease by remember { mutableStateOf<UpdateChecker.Release?>(null) }
    var downloadDone by remember { mutableLongStateOf(0L) }
    var downloadTotal by remember { mutableLongStateOf(0L) }
    var downloadSpeed by remember { mutableLongStateOf(0L) }
    var lastTickTime by remember { mutableLongStateOf(0L) }
    var lastTickDone by remember { mutableLongStateOf(0L) }
    var downloadActive by remember { mutableStateOf(false) }
    var downloadError by remember { mutableStateOf<String?>(null) }

    // 卡片里点「更新并安装」后直接开始下载；说明已经在卡片里展开，不再弹更新说明对话框。
    val startUpdateDownload: (UpdateChecker.Release) -> Unit = { release ->
        dialogRelease = release
        downloadError = null
        if (release.sha256.isBlank()) {
            downloadActive = false
            downloadError = "更新包缺少 SHA-256 校验信息，已取消下载"
            showUpdateDialog = true
        } else {
            downloadActive = true
            showUpdateDialog = true
            downloadDone = 0L
            downloadTotal = 0L
            downloadSpeed = 0L
            lastTickTime = System.currentTimeMillis()
            lastTickDone = 0L
            val dest = File(context.externalCacheDir ?: context.cacheDir, "update.apk")
            runCatching {
                UpdateChecker.startDownload(
                    url = release.apkUrl,
                    dest = dest,
                    onProgress = { done, total ->
                        val now = System.currentTimeMillis()
                        val dt = now - lastTickTime
                        if (dt >= 500) {
                            downloadSpeed = (done - lastTickDone).coerceAtLeast(0L) * 1000L / dt
                            lastTickTime = now
                            lastTickDone = done
                        }
                        downloadDone = done
                        downloadTotal = total
                    },
                    onDone = { f ->
                        // 下载完成先收掉进度弹窗，否则安装器返回后会停在 100% 的“更新中”
                        downloadActive = false
                        showUpdateDialog = false
                        // 用 Application Context：收起弹窗后离开更新页，下载完成仍能拉起安装器
                        UpdateChecker.install(context.applicationContext, f)
                    },
                    onError = { err ->
                        downloadActive = false
                        val msg = err.message.orEmpty()
                        downloadError = when {
                            msg.contains("SHA-256 mismatch") -> "安装包 SHA-256 校验失败，已取消下载"
                            msg.contains("expected SHA-256") -> "更新包缺少 SHA-256 校验信息，已取消下载"
                            else -> "下载失败，请检查网络后重试"
                        }
                    },
                    expectedSize = release.size,
                    expectedSha256 = release.sha256,
                )
            }.onFailure {
                downloadActive = false
                downloadError = "下载启动失败，请检查网络后重试"
            }
        }
    }

    val rel = dialogRelease
    val openUpdate: (UpdateChecker.Release) -> Unit = { release ->
        if (downloadActive) {
            // 下载中再次点更新入口时，直接回到进度弹窗。
            showUpdateDialog = true
        } else {
            startUpdateDownload(release)
        }
    }

    // 下载中：全部拦截，只能点左上角向下箭头收起；失败态：允许返回/点空白关闭
    BackHandler(enabled = showUpdateDialog && rel != null) {
        if (!downloadActive) {
            showUpdateDialog = false
        }
    }

    val pkgInfo = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    }
    val aboutUiState = remember(pkgInfo) {
        AboutUiState(
            title = "检查更新",
            appName = "LuminaAuth",
            versionName = "v${pkgInfo?.versionName.orEmpty()} · VersionCode ${pkgInfo?.longVersionCode ?: 0L}",
            infoItems = emptyList(),
            openSourceItems = emptyList(),
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        UpdateScreenMiuix(
            state = aboutUiState,
            stableState = stableState,
            prereleaseState = prereleaseState,
            onBack = onBack,
            onRetryStable = { stableReload++ },
            onRetryPrerelease = { prereleaseReload++ },
            onUpdate = openUpdate,
        )

        // 下载进度 / 下载失败弹窗（更新说明已移到卡片内展开）
        GlassAlertDialog(
            show = showUpdateDialog && rel != null,
            title = null,
            summary = null,
            onDismissRequest = {
                if (!downloadActive) {
                    showUpdateDialog = false
                }
            },
            // 内部动画结束后强制同步外部开关，防止弹窗自己收掉了但 show 还是 true，留下隐形遮罩把页面卡死
            onDismissFinished = { showUpdateDialog = false },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 更新中：在 miuix 自带的返回处理器之后再挂一个高优先级处理器，把侧滑事件吃掉。
                // 否则 DialogContentLayout 的预测返回会直接把弹窗划出屏幕，但 show 仍为 true，留下隐形遮罩卡死页面。
                if (downloadActive) {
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
                    // 更新中保留左上角向下箭头；失败态直接走底部取消/重试按钮
                    if (downloadActive) {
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
                        text = if (downloadActive) "更新中…" else "更新失败",
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(horizontal = if (downloadActive) 48.dp else 16.dp),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                        color = colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(Modifier.height(6.dp))
                if (downloadActive) {
                    Column(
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
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = downloadError ?: "下载失败，请检查网络后重试",
                            fontSize = 13.sp,
                            color = colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TextButton(
                                text = "取消",
                                onClick = { showUpdateDialog = false },
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                text = "重试",
                                onClick = { rel?.let(startUpdateDownload) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

// 每个更新通道的 UI 状态
internal sealed interface ChannelUi {
    data object Checking : ChannelUi
    data class Ready(val release: UpdateChecker.Release, val hasUpdate: Boolean) : ChannelUi
    data object NotFound : ChannelUi
    data object Failed : ChannelUi
}

internal fun UpdateChecker.CheckResult.toChannelUi(): ChannelUi = when (this) {
    is UpdateChecker.CheckResult.Success -> ChannelUi.Ready(release, updateAvailable)
    UpdateChecker.CheckResult.NotFound -> ChannelUi.NotFound
    UpdateChecker.CheckResult.Failed -> ChannelUi.Failed
}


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
