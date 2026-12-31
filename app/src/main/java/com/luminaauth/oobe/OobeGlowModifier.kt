package com.luminaauth.oobe

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.ceil

/** HyperCeiler RenderViewLayout.attachView(mGlowEffectView, 0.2f, …) 里的子 View 缩放比例。 */
private const val GLOW_CHILD_SCALE = 0.2f

/**
 * HyperCeiler `GlowController` + `RenderViewLayout` 的 Compose 等价实现。
 *
 * - 时间：`mTime += delta * mTimeDirection`，0 → 120 后反向，回到 2 再反向（tickPingPong 原样逻辑）。
 * - 画布：HyperCeiler 把着色 View 只布局成父容器 20% 大小（`ceil(w * 0.2f)`），
 *   `scaleX/scaleY = 1 / 0.2f = 5` 放大铺满整屏，`uResolution` 写的是这个 20% 的内部尺寸；
 *   这里同样先按内部尺寸 [record] 一层再放大 5 倍画出。
 */
internal fun Modifier.oobeGlowDraw(
    painter: OobeGlowPainter,
    admission: Boolean,
    circleYOffset: () -> Float,
): Modifier = this then OobeGlowElement(painter, admission, circleYOffset)

private data class OobeGlowElement(
    val painter: OobeGlowPainter,
    val admission: Boolean,
    val circleYOffset: () -> Float,
) : ModifierNodeElement<OobeGlowNode>() {

    override fun create(): OobeGlowNode = OobeGlowNode(painter, admission, circleYOffset)

    override fun update(node: OobeGlowNode) {
        node.update(painter, admission, circleYOffset)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class OobeGlowNode(
    private var painter: OobeGlowPainter,
    private var admission: Boolean,
    private var circleYOffset: () -> Float,
) : Modifier.Node(), DrawModifierNode {

    private var animationJob: Job? = null
    private var animTime = 0f
    private var timeDirection = 1f
    private var glowLayer: GraphicsLayer? = null

    override fun onAttach() {
        startAnimation()
    }

    override fun onDetach() {
        animationJob?.cancel()
        animationJob = null
        glowLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        glowLayer = null
    }

    fun update(
        painter: OobeGlowPainter,
        admission: Boolean,
        circleYOffset: () -> Float,
    ) {
        this.painter = painter
        this.admission = admission
        this.circleYOffset = circleYOffset
        invalidateDraw()
    }

    private fun startAnimation() {
        animationJob?.cancel()
        animTime = 0f
        timeDirection = 1f
        animationJob = coroutineScope.launch {
            var last = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                val delta = (now - last) / 1_000_000_000f
                last = now
                // GlowController.tickPingPong
                animTime += delta * timeDirection
                if (timeDirection > 0f) {
                    if (animTime >= 120f) timeDirection = -1f
                } else if (animTime <= 2f) {
                    timeDirection = 1f
                }
                invalidateDraw()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val width = size.width
        val height = size.height
        if (width > 0f && height > 0f) {
            // RenderViewLayout.onLayout：ceil(getWidth() * mChildScale) × ceil(getHeight() * mChildScale)
            val internalWidth = ceil(width * GLOW_CHILD_SCALE)
            val internalHeight = ceil(height * GLOW_CHILD_SCALE)

            painter.setAnimTime(animTime)
            painter.setResolution(internalWidth, internalHeight)
            painter.setCircleYOffset(circleYOffset())
            painter.setAdmission(admission)

            val layer = glowLayer
                ?: requireGraphicsContext().createGraphicsLayer().also { glowLayer = it }
            layer.record(size = IntSize(internalWidth.toInt(), internalHeight.toInt())) {
                drawRect(painter.brush)
            }

            // 子 View 居中布局后 scale = 1 / 0.2f 放大（RenderViewLayout.onLayout 的 setScaleX/Y）
            val upScale = 1f / GLOW_CHILD_SCALE
            withTransform({
                translate(
                    width / 2f - internalWidth * upScale / 2f,
                    height / 2f - internalHeight * upScale / 2f,
                )
                scale(upScale, upScale, pivot = Offset.Zero)
            }) {
                drawLayer(layer)
            }
        }
        drawContent()
    }
}
