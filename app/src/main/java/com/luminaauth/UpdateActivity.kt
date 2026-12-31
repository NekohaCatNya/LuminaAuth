package com.luminaauth

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.luminaauth.about.AboutUiState
import com.luminaauth.about.DownloadUiState
import com.luminaauth.about.UpdateScreenMiuix
import com.luminaauth.theme.LuminaAuthTheme
import com.luminaauth.ui.glass.BarBlurHost
import com.luminaauth.abouteffect.LocalEnableBlur
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import java.io.File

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

    // 下载进度直接显示在对应卡片内：非 null 表示当前有下载任务
    var downloadState by remember { mutableStateOf<DownloadUiState?>(null) }
    var lastTickTime by remember { mutableLongStateOf(0L) }
    var lastTickDone by remember { mutableLongStateOf(0L) }

    val startUpdateDownload: (UpdateChecker.Release) -> Unit = { release ->
        if (downloadState == null) {
            if (release.sha256.isBlank()) {
                Toast.makeText(context, "更新包缺少 SHA-256 校验信息，已取消下载", Toast.LENGTH_LONG).show()
            } else {
                val dest = File(context.externalCacheDir ?: context.cacheDir, "update.apk")
                val now = System.currentTimeMillis()
                lastTickTime = now
                lastTickDone = 0L
                downloadState = DownloadUiState(
                    releaseUrl = release.apkUrl,
                    done = 0L,
                    total = release.size,
                    speed = 0L,
                )
                runCatching {
                    UpdateChecker.startDownload(
                        url = release.apkUrl,
                        dest = dest,
                        onProgress = { done, total ->
                            if (downloadState?.releaseUrl == release.apkUrl) {
                                val t = System.currentTimeMillis()
                                val dt = t - lastTickTime
                                var speed = downloadState?.speed ?: 0L
                                if (dt >= 500) {
                                    speed = (done - lastTickDone).coerceAtLeast(0L) * 1000L / dt
                                    lastTickTime = t
                                    lastTickDone = done
                                }
                                downloadState = DownloadUiState(
                                    releaseUrl = release.apkUrl,
                                    done = done,
                                    total = if (total > 0L) total else release.size,
                                    speed = speed,
                                )
                            }
                        },
                        onDone = { f ->
                            downloadState = null
                            // 用 Application Context：离开更新页后下载完成仍能拉起安装器
                            UpdateChecker.install(context.applicationContext, f)
                        },
                        onError = { err ->
                            downloadState = null
                            val msg = err.message.orEmpty()
                            val text = when {
                                msg.contains("SHA-256 mismatch") -> "安装包 SHA-256 校验失败，已取消下载"
                                msg.contains("expected SHA-256") -> "更新包缺少 SHA-256 校验信息，已取消下载"
                                else -> "下载失败，请检查网络后重试"
                            }
                            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                        },
                        expectedSize = release.size,
                        expectedSha256 = release.sha256,
                    )
                }.onFailure {
                    downloadState = null
                    Toast.makeText(context, "下载启动失败，请检查网络后重试", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val openUpdate: (UpdateChecker.Release) -> Unit = { release ->
        if (downloadState == null) {
            startUpdateDownload(release)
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
            downloadState = downloadState,
            onBack = onBack,
            onRetryStable = { stableReload++ },
            onRetryPrerelease = { prereleaseReload++ },
            onUpdate = openUpdate,
        )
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
