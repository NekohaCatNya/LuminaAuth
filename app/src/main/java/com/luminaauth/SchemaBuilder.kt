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
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.TextField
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
    val selectedIndex = isps.indexOfFirst { it.id == selectedId }.coerceIn(0, isps.lastIndex)
    val labels = remember(isps) { isps.map { it.label } }
    // 与底部 Dock 同款的液态玻璃分段栏；不支持 RuntimeShader 时由组件内部降级
    com.luminaauth.ui.glass.LiquidGlassTabBar(
        labels = labels,
        selectedIndex = selectedIndex,
        onSelected = { index -> isps.getOrNull(index)?.let { onSelect(it.id) } },
        onDragStateChange = onControlDrag,
        modifier = modifier,
    )
}
