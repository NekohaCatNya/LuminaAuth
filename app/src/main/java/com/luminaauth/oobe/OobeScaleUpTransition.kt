package com.luminaauth.oobe

import android.app.Activity
import android.app.ActivityOptions
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.os.Handler
import android.view.PixelCopy
import android.view.View
import java.lang.reflect.Method
import kotlin.math.min

/**
 * HyperCeiler OOBE 的 ScaleUp 展开转场：`ViewUtils.captureRoundedBitmap` +
 * `fan.transition.ActivityOptionsHelper.makeScaleUpAnim`（HyperOS 私有 API）的 Kotlin 移植。
 *
 * 对应 HyperCeiler 2.11.170 里 `fan.transition.ActivityOptionsCompat` 的反射调用目标：
 * - `ActivityOptions.makeScaleUpDown(View, Bitmap, int, int, int, int, float, Handler, Runnable ×4, int)`
 * - `ActivityOptions.makeScaleUpAnimationFromRoundedView(View, Bitmap, int, int, int, int, float, Handler, Runnable ×4)`
 * 两者都是 HyperOS framework 的隐藏方法，普通 SDK 里不存在；
 * 本机若没有（或隐藏 API 被拦），[makeScaleUpAnim] 返回 null，由调用方走 Compose 回退动画。
 */
internal object OobeScaleUpTransition {

    /** ActivityOptionsHelper.ANIM_LAUNCH_ACTIVITY_FROM_ROUNDED_VIEW */
    private const val ANIM_LAUNCH_ACTIVITY_FROM_ROUNDED_VIEW = 102

    private val COMMON_PARAMETER_TYPES: Array<Class<*>> = arrayOf(
        View::class.java,
        Bitmap::class.java,
        Integer.TYPE,
        Integer.TYPE,
        Integer.TYPE,
        Integer.TYPE,
        Float::class.javaPrimitiveType!!,
        Handler::class.java,
        Runnable::class.java,
        Runnable::class.java,
        Runnable::class.java,
        Runnable::class.java,
    )

    private val SCALE_UP_DOWN_PARAMETER_TYPES: Array<Class<*>> = COMMON_PARAMETER_TYPES + Integer.TYPE

    @Volatile
    private var hiddenApiExemptionTried = false

    /** 是否具备 HyperOS 的 ScaleUp 转场能力（ActivityOptionsHelper$ScaleUpAnimationHolder 的等价判断）。 */
    val isSupported: Boolean by lazy {
        methodExists("makeScaleUpDown", SCALE_UP_DOWN_PARAMETER_TYPES) ||
            methodExists("makeScaleUpAnimationFromRoundedView", COMMON_PARAMETER_TYPES) ||
            run {
                ensureHiddenApiExemption()
                methodExists("makeScaleUpDown", SCALE_UP_DOWN_PARAMETER_TYPES) ||
                    methodExists("makeScaleUpAnimationFromRoundedView", COMMON_PARAMETER_TYPES)
            }
    }

    /**
     * ViewUtils.captureRoundedBitmap：用 PixelCopy 抓窗口里 [rectInWindow] 这块区域，
     * 成功后裁成一个正圆位图（cropBitmapToCircle）回调；失败回调 null。
     */
    fun captureCircularBitmap(
        activity: Activity,
        rectInWindow: Rect,
        handler: Handler,
        onReady: (Bitmap?) -> Unit,
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            onReady(null)
            return
        }
        val width = rectInWindow.width()
        val height = rectInWindow.height()
        if (width <= 0 || height <= 0) {
            onReady(null)
            return
        }
        val bitmap = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (bitmap == null) {
            onReady(null)
            return
        }
        runCatching {
            PixelCopy.request(
                activity.window,
                rectInWindow,
                bitmap,
                { result ->
                    if (result == PixelCopy.SUCCESS) {
                        onReady(cropBitmapToCircle(bitmap))
                    } else {
                        bitmap.recycle()
                        onReady(null)
                    }
                },
                handler,
            )
        }.onFailure {
            bitmap.recycle()
            onReady(null)
        }
    }

    /** ViewUtils.cropBitmapToCircle：取 min(w, h) 正方形，drawCircle + SRC_IN 裁圆。 */
    private fun cropBitmapToCircle(source: Bitmap): Bitmap {
        val size = min(source.width, source.height)
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val bounds = Rect(0, 0, size, size)
        canvas.drawARGB(0, 0, 0, 0)
        val radius = size / 2.0f
        canvas.drawCircle(radius, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(source, null, bounds, paint)
        paint.xfermode = null
        source.recycle()
        return output
    }

    /**
     * ActivityOptionsHelper.makeScaleUpAnim(…, 102) 的等价实现：
     * 先试 `makeScaleUpDown`（带 type=102），没有再试 `makeScaleUpAnimationFromRoundedView`。
     *
     * 参数与 HyperCeiler StartupFragment.buildPickPageAnimation 的调用完全一致：
     * source=被点的按钮（Compose 下传按钮所在的窗口内容 View）、bitmap=圆形截图、
     * locationX/Y=按钮窗口坐标、radius=按钮宽度/2、foregroundColor=模糊开启 #00ffffff / 关闭 #99000000、
     * scale=1.0f、四个回调（exitStarted / exitFinished / reenterStarted / reenterFinished）。
     */
    fun makeScaleUpAnim(
        source: View,
        bitmap: Bitmap,
        locationX: Int,
        locationY: Int,
        radius: Int,
        foregroundColor: Int,
        handler: Handler,
        exitStarted: Runnable?,
        exitFinished: Runnable?,
        reenterStarted: Runnable?,
        reenterFinished: Runnable?,
    ): ActivityOptions? {
        if (radius <= 0) return null
        val commonArguments: Array<Any?> = arrayOf(
            source,
            bitmap,
            locationX,
            locationY,
            radius,
            foregroundColor,
            1.0f,
            handler,
            exitStarted,
            exitFinished,
            reenterStarted,
            reenterFinished,
        )
        return invokeScaleUp(
            "makeScaleUpDown",
            SCALE_UP_DOWN_PARAMETER_TYPES,
            commonArguments + ANIM_LAUNCH_ACTIVITY_FROM_ROUNDED_VIEW,
        ) ?: invokeScaleUp(
            "makeScaleUpAnimationFromRoundedView",
            COMMON_PARAMETER_TYPES,
            commonArguments,
        )
    }

    private fun invokeScaleUp(
        name: String,
        parameterTypes: Array<Class<*>>,
        arguments: Array<out Any?>,
    ): ActivityOptions? {
        invokeDeclared(name, parameterTypes, arguments)?.let { return it }
        if (!hiddenApiExemptionTried) {
            ensureHiddenApiExemption()
            return invokeDeclared(name, parameterTypes, arguments)
        }
        return null
    }

    private fun invokeDeclared(
        name: String,
        parameterTypes: Array<Class<*>>,
        arguments: Array<out Any?>,
    ): ActivityOptions? = runCatching {
        ActivityOptions::class.java
            .getDeclaredMethod(name, *parameterTypes)
            .apply { isAccessible = true }
            .invoke(null, *arguments) as? ActivityOptions
    }.getOrNull()

    private fun methodExists(name: String, parameterTypes: Array<Class<*>>): Boolean = runCatching {
        ActivityOptions::class.java.getMethod(name, *parameterTypes)
    }.isSuccess

    /**
     * 隐藏 API 豁免（VMRuntime.setHiddenApiExemptions("L")）。
     * HyperCeiler 依赖 LSPosed 注入的 HiddenApiBypass；LuminaAuth 是普通应用，这里先直接反射，
     * 被拦时再试一次经典豁免，仍不行就返回 null 走回退动画。
     */
    private fun ensureHiddenApiExemption() {
        if (hiddenApiExemptionTried) return
        hiddenApiExemptionTried = true
        runCatching {
            val classArrayClass: Class<*> = arrayOf<Class<*>>().javaClass
            val stringArrayClass: Class<*> = arrayOf<String>().javaClass
            val forName = Class::class.java.getDeclaredMethod("forName", String::class.java)
            val getDeclaredMethod = Class::class.java.getDeclaredMethod(
                "getDeclaredMethod",
                String::class.java,
                classArrayClass,
            )
            val vmRuntimeClass = forName.invoke(null, "dalvik.system.VMRuntime") as Class<*>
            val getRuntime = getDeclaredMethod.invoke(vmRuntimeClass, "getRuntime", null) as Method
            val setHiddenApiExemptions = getDeclaredMethod.invoke(
                vmRuntimeClass,
                "setHiddenApiExemptions",
                arrayOf<Class<*>>(stringArrayClass),
            ) as Method
            val vmRuntime = getRuntime.invoke(null)
            setHiddenApiExemptions.invoke(vmRuntime, arrayOf("L"))
        }
    }
}
