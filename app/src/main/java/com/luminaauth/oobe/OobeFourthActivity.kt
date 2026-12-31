package com.luminaauth.oobe

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import com.luminaauth.MainActivity
import com.luminaauth.PrefUtils
import com.luminaauth.abouteffect.LocalEnableBlur
import com.luminaauth.theme.LuminaAuthTheme

/**
 * OOBE 第四页（最后一页「设置完毕」）承载 Activity。
 *
 * 页面内容见 [OobeFinishScreen]：照 ReChronoRain/HyperCeiler main 的 CongratulationFragment +
 * provision_congratulation_layout.xml 复刻——流光背景 + Logo + 字标 + 24sp「设置完毕」+ 底部 16dp 圆角
 * 「开始使用」按钮；入场 Logo 区上移淡入、按钮延迟淡入，点「开始使用」整体缩小淡出后完成引导进入主界面。
 */
class OobeFourthActivity : ComponentActivity() {

    /** 已经完成引导（防连点重复跳主界面） */
    private var oobeFinished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LuminaAuthTheme(forceLight = true) {
                CompositionLocalProvider(LocalEnableBlur provides true) {
                    OobeFinishScreen(onStart = { finishOobe() })
                }
            }
        }
    }

    /** 完成引导：记下首次引导已完成，清掉 OOBE 栈后进主界面（等价 HyperCeiler startHome）。 */
    private fun finishOobe() {
        if (oobeFinished) return
        oobeFinished = true
        PrefUtils.setFirstRunDone(this, true)
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
        )
        finish()
    }
}
