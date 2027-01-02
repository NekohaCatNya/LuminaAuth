package com.luminaauth.oobe

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.lifecycleScope
import com.luminaauth.abouteffect.LocalEnableBlur
import com.luminaauth.theme.LuminaAuthTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 应用内首次启动引导（OOBE）承载 Activity —— 第一页（欢迎页）。
 *
 * 点击圆形按钮后的“展开”照 HyperCeiler StartupFragment 走真 API：
 * 1. `ViewUtils.captureRoundedBitmap`：PixelCopy 抓按钮所在窗口区域 → 裁成圆形位图
 *    （[OobeScaleUpTransition.captureCircularBitmap]）
 * 2. `ActivityOptionsHelper.makeScaleUpAnim`：反射 HyperOS 隐藏方法
 *    `ActivityOptions.makeScaleUpDown` / `makeScaleUpAnimationFromRoundedView`
 *    （[OobeScaleUpTransition.makeScaleUpAnim]）
 * 3. `startActivity(Intent, options.toBundle())`：第二页带着 ActivityOptions 启动，由系统播 ScaleUp 展开
 * 4. 从第二页返回：onResume 里先隐藏按钮，505ms 后恢复（StartupFragment.syncNextButtonState）
 *
 * 真 API 不可用（非 HyperOS / 方法不存在 / 被隐藏 API 拦截 / PixelCopy 失败）时，
 * 退回 Compose 版圆形放大动画，再不带转场启动第二页。
 */
class OobeActivity : ComponentActivity() {

    private val welcomeState = OobeWelcomeState()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 本次 OobeActivity 是否新开（对应 HyperCeiler Utils.isFirstBoot：首次进入才播入场动画与 admission 光圈） */
    private var firstBoot = true

    /** HyperCeiler Utils.IS_START_ANIMA：带着 ScaleUp 转场去了第二页，返回时按钮要隐藏 505ms */
    private var startAnimaActive = false

    /** 点击后到第二页启动前挡住重复点击 */
    private var launching = false

    private val restoreNextButtonRunnable = Runnable {
        // HyperCeiler mRestoreNextButtonRunnable：restoreNextButtonState() + Utils.IS_START_ANIMA = false
        startAnimaActive = false
        welcomeState.buttonHidden = false
        welcomeState.clicked = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 与 HyperCeiler OOBE 一样整页铺到状态栏/导航栏后面（权重布局按整屏高度分段，坐标才对得上）
        enableEdgeToEdge()
        firstBoot = savedInstanceState == null
        setContent {
            LuminaAuthTheme(forceLight = true) {
                CompositionLocalProvider(LocalEnableBlur provides true) {
                    OobeWelcomeScreen(
                        state = welcomeState,
                        firstBoot = firstBoot,
                        onNextClick = ::onNextClick,
                        onFallbackExpandFinished = ::startSecondPageWithoutAnim,
                    )
                }
            }
        }
        // 第一页停留时后台预热第二页权限状态：第二页首帧直接读内存快照，避免在主线程同步查系统服务/反射。
        // 首次进入时等入场动画跑一小段再查，避免和第一页首帧的流光/模糊抢资源。
        lifecycleScope.launch {
            delay(if (firstBoot) 350L else 0L)
            OobePermissionCache.refresh(applicationContext)
        }
    }

    override fun onResume() {
        super.onResume()
        launching = false
        mainHandler.removeCallbacks(restoreNextButtonRunnable)
        if (startAnimaActive) {
            // StartupFragment.onResume → syncNextButtonState()：
            // 返回转场（ScaleDown）期间先隐藏按钮，505ms 后恢复
            welcomeState.buttonHidden = true
            mainHandler.postDelayed(restoreNextButtonRunnable, 505L)
        } else {
            welcomeState.buttonHidden = false
            welcomeState.clicked = false
            welcomeState.resetCounter++
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(restoreNextButtonRunnable)
        super.onDestroy()
    }

    /**
     * 点击圆形按钮（StartupFragment.mNextClickListener + enterLanguagePickPage）：
     * 先抓按钮的圆形位图，再用 ScaleUp API 生成 ActivityOptions，带 options 启动第二页。
     */
    private fun onNextClick(rectInWindow: Rect, foregroundColor: Int) {
        if (launching || isFinishing || isDestroyed) return
        launching = true

        if (!OobeScaleUpTransition.isSupported) {
            // 本机没有 HyperOS 的 ScaleUp API（ActivityOptionsHelper 的 isSupportScaleUpDown 为 false）：
            // 不截图，直接走 Compose 版圆形放大回退动画
            welcomeState.fallbackExpand++
            return
        }

        OobeScaleUpTransition.captureCircularBitmap(this, rectInWindow, mainHandler) { bitmap ->
            if (isFinishing || isDestroyed) {
                bitmap?.recycle()
                return@captureCircularBitmap
            }
            val options = bitmap?.let { captured ->
                OobeScaleUpTransition.makeScaleUpAnim(
                    source = findViewById<View>(android.R.id.content) ?: window.decorView,
                    bitmap = captured,
                    locationX = rectInWindow.left,
                    locationY = rectInWindow.top,
                    // StartupFragment.buildPickPageAnimationContext：(width - paddingLeft - paddingRight) / 2
                    radius = rectInWindow.width() / 2,
                    foregroundColor = foregroundColor,
                    handler = mainHandler,
                    exitStarted = Runnable {
                        // buildExitStartedCallback：转场开始先把按钮藏掉
                        welcomeState.buttonHidden = true
                    },
                    exitFinished = Runnable {
                        // buildExitFinishCallback：转场结束恢复（返回时 onResume 的 syncNextButtonState 会再隐藏 505ms）
                        welcomeState.buttonHidden = false
                    },
                    reenterStarted = null,
                    reenterFinished = null,
                )
            }
            if (options != null) {
                startAnimaActive = true
                startActivity(Intent(this, OobeSecondActivity::class.java), options.toBundle())
            } else {
                // HyperCeiler：scale-up 动画不可用时 IS_START_ANIMA = false，直接进下一页；
                // 这里先播 Compose 版圆形放大回退动画，结束后再 startSecondPageWithoutAnim()
                bitmap?.recycle()
                welcomeState.fallbackExpand++
            }
        }
    }

    /** 回退路径：Compose 圆形放大动画播完后，不带转场启动第二页（等价 activity.enterCurrentState(null)）。 */
    private fun startSecondPageWithoutAnim() {
        if (isFinishing || isDestroyed) return
        startAnimaActive = false
        startActivity(Intent(this, OobeSecondActivity::class.java))
    }
}
