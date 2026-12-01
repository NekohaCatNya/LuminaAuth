package com.luminaauth

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.luminaauth.plugin.FieldType
import com.luminaauth.plugin.IspDef
import com.luminaauth.plugin.Plugin

/**
 * Builds the login form from a plugin's declared field schema.
 */
object SchemaBuilder {
    /** Label of the first missing required field, or null when valid. */
    fun firstMissing(plugin: Plugin, values: Map<String, String>): String? {
        return plugin.fields.firstOrNull { def ->
            def.required && values[def.id].isNullOrBlank()
        }?.label
    }
}

@Composable
fun PluginFields(
    plugin: Plugin,
    values: Map<String, String>,
    onChange: (id: String, value: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        plugin.fields.forEachIndexed { index, field ->
            TextField(
                value = values[field.id] ?: "",
                onValueChange = { onChange(field.id, it) },
                modifier = Modifier.fillMaxWidth(),
                label = field.label,
                visualTransformation = if (field.type == FieldType.PASSWORD) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
            )
            if (index < plugin.fields.lastIndex) Spacer(Modifier.height(8.dp))
        }
    }
}

/**
 * 插件声明的运营商（ISP）选择栏：完全按 plugin.isps 渲染。
 * 插件未声明时整条隐藏；只声明一项时也照常显示（就是当前的唯一身份）。
 */
@Composable
fun PluginIspTabs(
    isps: List<IspDef>,
    selectedId: String,
    onSelect: (String) -> Unit,
    onControlDrag: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (isps.isEmpty()) return
    val surfaceColor = MiuixTheme.colorScheme.surface
    val onSurface = MiuixTheme.colorScheme.onSurface
    val canvasBackdrop = rememberCanvasBackdrop { drawRect(surfaceColor) }
    val selectedIndex = isps.indexOfFirst { it.id == selectedId }.coerceIn(0, isps.lastIndex)
    // LiquidBottomTabs 用 remember(selectedTabIndex) 缓存当前页，这里固定 lambda 身份，
    // 避免拖动过程中重建导致指示块回弹
    val indexProvider = remember(selectedIndex) { { selectedIndex } }
    LiquidBottomTabs(
        selectedTabIndex = indexProvider,
        onTabSelected = { index -> isps.getOrNull(index)?.let { onSelect(it.id) } },
        backdrop = canvasBackdrop,
        tabsCount = isps.size,
        onDragStateChange = onControlDrag,
        modifier = modifier.fillMaxWidth(),
    ) {
        isps.forEach { isp ->
            LiquidBottomTab(onClick = { onSelect(isp.id) }) {
                Text(
                    isp.label,
                    fontSize = 14.sp,
                    color = onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
