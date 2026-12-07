package com.luminaauth.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import java.util.Locale
import kotlin.math.absoluteValue

/**
 * 日志富文本渲染：
 * 时间统一成 [HH:mm:ss.SSS]，类名（模块）按固定色区分，报错行整行标红；
 * 详细日志整体降饱和 + 淡色，和主日志区分开。
 */
private val LOG_TAG_COLORS = mapOf(
    "UI" to Color(0xFF3B82F6),
    "AUTH" to Color(0xFF10B981),
    "NET" to Color(0xFF0EA5E9),
    "NTFY" to Color(0xFF8B5CF6),
    "PROBE" to Color(0xFFF59E0B),
    "MON" to Color(0xFFD97706),
    "EVT" to Color(0xFFEC4899),
    "STATE" to Color(0xFF06B6D4),
    "SVC" to Color(0xFF14B8A6),
    "PLUGIN" to Color(0xFFA855F7),
    "POLL" to Color(0xFF94A3B8),
    "UPD" to Color(0xFF22C55E),
)

private val LOG_TAG_FALLBACK = listOf(
    Color(0xFF6366F1), Color(0xFF0891B2), Color(0xFFEA580C),
    Color(0xFF7C3AED), Color(0xFF059669), Color(0xFFDB2777),
)

/** `[12:34:56.789] AUTH xxx`，同时兼容旧数据里时间不带方括号的写法。 */
private val LOG_LINE_REGEX =
    Regex("^\\[?(\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\]?\\s+([A-Za-z0-9_\\-]+)\\s?(.*)$")

private val LOG_ERROR_HINTS = listOf(
    "err=", "error", "fail", "失败", "异常", "denied", "timeout", "refused", "reject",
)

private fun logTagColor(tag: String): Color =
    LOG_TAG_COLORS[tag.uppercase()]
        ?: LOG_TAG_FALLBACK[tag.hashCode().absoluteValue % LOG_TAG_FALLBACK.size]

private fun logMessageColor(message: String, normal: Color, error: Color): Color {
    val lower = message.lowercase(Locale.ROOT)
    return if (LOG_ERROR_HINTS.any { lower.contains(it) }) error else normal
}

/**
 * 单行日志的着色。日志页按行放进 LazyColumn，只给当前可见的行建 AnnotatedString，
 * 不再一次性排版整份日志。
 */
fun buildLogLine(
    raw: String,
    onSurface: Color,
    secondary: Color,
    errorColor: Color,
    dim: Boolean,
): AnnotatedString = buildAnnotatedString {
    appendLogLine(
        raw = raw,
        timeColor = secondary,
        messageColor = if (dim) onSurface.copy(alpha = 0.62f) else onSurface,
        errorColor = if (dim) errorColor.copy(alpha = 0.85f) else errorColor,
        dim = dim,
    )
}

private fun AnnotatedString.Builder.appendLogLine(
    raw: String,
    timeColor: Color,
    messageColor: Color,
    errorColor: Color,
    dim: Boolean,
) {
    val match = LOG_LINE_REGEX.find(raw)
    if (match == null) {
        withStyle(SpanStyle(color = timeColor.copy(alpha = if (dim) 0.5f else 0.72f))) {
            append(raw)
        }
        return
    }
    val (time, tag, message) = match.destructured
    withStyle(SpanStyle(color = timeColor.copy(alpha = if (dim) 0.6f else 0.9f))) {
        append("[")
        append(time)
        append("]")
    }
    append(' ')
    withStyle(
        SpanStyle(
            color = logTagColor(tag).copy(alpha = if (dim) 0.55f else 1f),
            fontWeight = FontWeight.SemiBold,
        )
    ) {
        append(tag)
    }
    append(' ')
    withStyle(SpanStyle(color = logMessageColor(message, messageColor, errorColor))) {
        append(message)
    }
}

private fun AnnotatedString.Builder.appendLogSection(
    text: String,
    timeColor: Color,
    messageColor: Color,
    errorColor: Color,
    dim: Boolean,
) {
    var first = true
    text.lineSequence().forEach { raw ->
        if (!first) append('\n')
        first = false
        appendLogLine(raw, timeColor, messageColor, errorColor, dim)
    }
}

fun buildLogRichText(
    main: String,
    detail: String,
    onSurface: Color,
    secondary: Color,
    errorColor: Color,
): AnnotatedString = buildAnnotatedString {
    appendLogSection(main, secondary, onSurface, errorColor, dim = false)
    if (detail.isNotBlank()) {
        if (length > 0) append('\n')
        withStyle(SpanStyle(color = secondary.copy(alpha = 0.6f), fontWeight = FontWeight.Medium)) {
            append("──── 详细日志 ────")
        }
        append('\n')
        appendLogSection(
            detail,
            secondary,
            onSurface.copy(alpha = 0.62f),
            errorColor.copy(alpha = 0.85f),
            dim = true,
        )
    }
}
