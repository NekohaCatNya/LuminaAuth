package com.luminaauth.oobe

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Brush
import top.yukonga.miuix.kmp.material.RuntimeShader
import top.yukonga.miuix.kmp.material.asBrush

/**
 * HyperCeiler `provision/renderengine/GlowPainter` 的 Kotlin 移植。
 *
 * 用 [RuntimeShader] 加载 [OOBE_GLOW_FRAG]，并在构造时把 GlowPainter 字段里的
 * 全部静态 uniform 原样写入（数值逐项照抄，一个不差）；每帧只更新 `uTime` / `uResolution`，
 * 以及入场时的 `uShowCircle`（needAdmission）和光圈中心 `uCircleYOffset`。
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class OobeGlowPainter {

    private val runtimeShader: RuntimeShader = RuntimeShader(OOBE_GLOW_FRAG).also(::initStaticUniforms)

    val brush: Brush get() = runtimeShader.asBrush()

    private fun initStaticUniforms(shader: RuntimeShader) {
        // Base Layer (Color)
        shader.setFloatUniform("uScale2", 0.82f)
        shader.setFloatUniform("uSpeed2", 0.49f)
        shader.setFloatUniform("uColorInMin", 0.3f)
        shader.setFloatUniform("uColorInMax", 1.0f)
        shader.setFloatUniform("uColorOutMin", 0.3f)
        shader.setFloatUniform("uColorOutMax", 0.86f)
        shader.setFloatUniform("uColorMidPoint", 0.47f)
        shader.setFloatUniform("uUseOklab", 1.0f)
        shader.setFloatUniform("uColorBlack", floatArrayOf(0.961f, 0.157f, 0.157f))
        shader.setFloatUniform("uColorMid", floatArrayOf(0.604f, 0.659f, 0.961f))
        shader.setFloatUniform("uColorWhite", floatArrayOf(0.302f, 0.29f, 0.843f))
        // Second Layer (Grayscale)
        shader.setFloatUniform("uScale", 1.3f)
        shader.setFloatUniform("uSpeed", 0.4f)
        shader.setFloatUniform("uBrightnessInMin", 0.25f)
        shader.setFloatUniform("uBrightnessInMax", 1.0f)
        shader.setFloatUniform("uBrightnessOutMin", 0.25f)
        shader.setFloatUniform("uBrightnessOutMax", 1.0f)
        // Circle（入场光圈）
        shader.setFloatUniform("uShowCircle", 1.0f)
        shader.setFloatUniform("uCircleThickness", 0.4f)
        shader.setFloatUniform("uCircleFinalRadius", 1.0f)
        shader.setFloatUniform("uCircleYOffset", 0.1f)
        shader.setFloatUniform("uCircleSpeed", 0.9f)
        shader.setFloatUniform("uCircleColorFreq", 1.0f)
        shader.setFloatUniform("uCircleColorSpeed", 0.0f)
        shader.setFloatUniform("uCircleEasing", 1.4f)
        shader.setFloatUniform("uCircleAnimationOffset", 0.0f)
        // Mask
        shader.setFloatUniform("uMaskDelay", 0.3f)
        shader.setFloatUniform("uMaskThickness", 0.3f)
        // Blend
        shader.setFloatUniform("uCircleScreenBlend", 1.0f)
        shader.setFloatUniform("uCircleAddBlend", 0.04f)
        shader.setFloatUniform("uCircleColorOffset", 0.25f)
        // Distort / Stripe
        shader.setFloatUniform("uCircleUVDistort", 0.0f)
        shader.setFloatUniform("uColorToDistortWidthRatio", 0.6f)
        shader.setFloatUniform("uDistortStartTime", 0.2f)
        shader.setFloatUniform("uDistortEndTime", 0.3f)
        shader.setFloatUniform("uDistortStart", 0.0f)
        shader.setFloatUniform("uDistortEnd", 1.0f)
        shader.setFloatUniform("uStripeFrequency", 0.0f)
        shader.setFloatUniform("uStripeStrengthX", 0.0f)
        shader.setFloatUniform("uStripeStrengthY", 0.0f)
        shader.setFloatUniform("uStripeUVDistort", 0.0f)
    }

    fun setAnimTime(value: Float) {
        runtimeShader.setFloatUniform("uTime", value)
    }

    fun setResolution(width: Float, height: Float) {
        runtimeShader.setFloatUniform("uResolution", width, height)
    }

    fun setCircleYOffset(value: Float) {
        runtimeShader.setFloatUniform("uCircleYOffset", value)
    }

    /** 对应 GlowPainter.needAdmission：true 播入场光圈，false 只保留流动的流光背景。 */
    fun setAdmission(need: Boolean) {
        runtimeShader.setFloatUniform("uShowCircle", if (need) 1.0f else 0.0f)
    }
}
