package com.luminaauth

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import com.luminaauth.abouteffect.LocalEnableBlur
import com.luminaauth.about.AboutScreenMiuix
import com.luminaauth.about.AboutScreenActions
import com.luminaauth.about.AboutUiState
import com.luminaauth.about.InfoItem
import com.luminaauth.about.OpenSourceItem
import com.luminaauth.theme.LuminaAuthTheme

class AboutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LuminaAuthTheme {
                com.luminaauth.ui.glass.BarBlurHost(
                    enabled = top.yukonga.miuix.kmp.material.isRuntimeShaderSupported(),
                    liquidGlassEnabled = true,
                ) {
                CompositionLocalProvider(LocalEnableBlur provides true) {
                    val pkgInfo = packageManager.getPackageInfo(packageName, 0)
                    val appInfo = packageManager.getApplicationInfo(packageName, 0)
                    val realVersionCode = pkgInfo.longVersionCode
                    val realVersionName = pkgInfo.versionName
                    val minSdk = appInfo.minSdkVersion
                    val compileSdk = BuildConfig.COMPILE_SDK
                    val state = AboutUiState(
                        title = "关于应用",
                        appName = "LuminaAuth",
                        versionName = "v$realVersionName · VersionCode $realVersionCode",
                        infoItems = listOf(
                            InfoItem("版本", "v$realVersionName (vc$realVersionCode)"),
                            InfoItem("最低 API", "API $minSdk"),
                            InfoItem("编译 API", "API $compileSdk"),
                            InfoItem("技术栈", "Compose + Miuix"),
                            InfoItem("提权方式", "Root / Shizuku"),
                            InfoItem("开源协议", "GPL-3.0-or-later"),
                        ),
                        openSourceItems = listOf(
                            OpenSourceItem(
                                "Compose-MIUIX",
                                "界面的卡片、按钮与滑动条都由它提供",
                                "https://github.com/compose-miuix-ui/miuix",
                                R.drawable.ic_miuix
                            ),
                            OpenSourceItem(
                                "Shizuku",
                                "免 Root 提权，让后台服务跑在系统权限下",
                                "https://github.com/RikkaApps/Shizuku",
                                R.drawable.ic_shizuku
                            )
                        ),
                        uiReferenceItems = listOf(
                            OpenSourceItem(
                                "SukiSU Nova",
                                "液态玻璃分段栏、导航栏与设置项界面参考",
                                "https://sukisu.org/",
                                R.drawable.ic_palette
                            ),
                            OpenSourceItem(
                                "HyperIsland",
                                "Miuix 玻璃材质、顶栏模糊与页面动效参考",
                                "https://github.com/1812z/HyperIsland",
                                R.drawable.ic_palette
                            )
                        )
                    )
                    val actions = AboutScreenActions(
                        onBack = { finish() },
                        onOpenUiReference = {
                            startActivity(Intent(this@AboutActivity, UiReferenceActivity::class.java))
                            @Suppress("DEPRECATION")
                            overridePendingTransition(R.anim.ui_ref_slide_in_right, R.anim.ui_ref_slide_out_left)
                        },
                        onOpenLink = { url ->
                            if (url.isNotEmpty()) {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        }
                    )
                    AboutScreenMiuix(state = state, actions = actions)
                }
                }
            }
        }
    }
}
