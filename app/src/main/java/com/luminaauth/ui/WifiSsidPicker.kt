package com.luminaauth.ui

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.TextButton
import com.luminaauth.ui.icons.MiuixIcons
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import com.luminaauth.ui.glass.GlassAlertDialog
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter

/** 自动刷新周期：12 秒。 */
private const val SCAN_REFRESH_MS = 12_000L
/** 刷新动画至少显示这么久，避免一闪而过看不出在刷新。 */
private const val SCAN_SPINNER_MIN_MS = 320L
private const val SCAN_LIST_MAX_HEIGHT_DP = 300

/**
 * 读取系统缓存的扫描结果。
 * getScanResults 依赖定位权限且系统定位开关必须打开，否则返回空列表；
 * 这里只做读取，不主动 startScan（12 秒一次的频率会被系统限流）。
 */
internal object WifiScanHelper {
    fun scannedSsids(context: Context): List<String> {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return emptyList()
        val results = try {
            wm.scanResults
        } catch (_: Throwable) {
            emptyList()
        }
        return results.asSequence()
            .mapNotNull { it.SSID?.trim() }
            .filter { it.isNotEmpty() && !it.equals("<unknown ssid>", ignoreCase = true) }
            .distinct()
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .toList()
    }
}

/**
 * 扫描到的 WiFi 选择框（Miuix GlassDialog）：
 * 右上角刷新按钮、每 12 秒自动刷新（刷新期间显示 Miuix 加载图标），
 * 列表用 Miuix Checkbox，底部「取消 / 确定」。
 */
@Composable
internal fun WifiSsidPickerDialog(
    show: Boolean,
    existing: List<String>,
    onDismissRequest: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    val context = LocalContext.current
    var scanned by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val picked = remember { mutableStateListOf<String>() }
    val existingSet = remember(existing) { existing.toSet() }
    val listState = rememberLazyListState()

    // 每次重新打开对话框清空勾选；手动刷新（refreshTick 变化）不清空
    LaunchedEffect(show) {
        if (show) picked.clear()
    }

    LaunchedEffect(show, refreshTick) {
        if (!show) return@LaunchedEffect
        // 首次进入 / 手动刷新立刻扫一次，之后每 12 秒自动刷新一次
        while (true) {
            val cycleStartedAt = System.currentTimeMillis()
            loading = true
            scanned = withContext(Dispatchers.IO) { WifiScanHelper.scannedSsids(context) }
            // 选中集合里剔除已经扫不到的 SSID，避免确认时加入过期项；
            // 扫描结果为空（WiFi 关闭/瞬时失败）时不清空，防止勾选被误删
            if (scanned.isNotEmpty()) {
                val visible = scanned.toSet()
                picked.removeAll { it !in visible }
            }
            val elapsed = System.currentTimeMillis() - cycleStartedAt
            if (elapsed < SCAN_SPINNER_MIN_MS) delay(SCAN_SPINNER_MIN_MS - elapsed)
            loading = false
            // 距离下一次自动刷新还差多久（12 秒一个周期，含刷新动画时间）
            val rest = SCAN_REFRESH_MS - (System.currentTimeMillis() - cycleStartedAt)
            if (rest > 0) delay(rest)
        }
    }

    GlassAlertDialog(
        show = show,
        title = "选择 WiFi",
        onDismissRequest = onDismissRequest,
        // 确定/取消后整张卡片向下滑出，而不是瞬间消失
        slideDownOnDismiss = true,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (scanned.isEmpty()) "扫描结果" else "扫描到 ${scanned.size} 个",
                    fontSize = 12.sp,
                    color = colorScheme.onSurfaceContainerVariant,
                )
                Spacer(Modifier.weight(1f))
                // 列表右上角刷新按钮：miuix IconButton 自带按压反馈，刷新中换成加载图标
                IconButton(
                    onClick = { if (!loading) refreshTick++ },
                    modifier = Modifier.size(36.dp),
                    enabled = !loading,
                ) {
                    if (loading) {
                        InfiniteProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = colorScheme.primary,
                        )
                    } else {
                        Icon(
                            MiuixIcons.Refresh,
                            contentDescription = "刷新",
                            tint = colorScheme.onSurfaceContainerVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = SCAN_LIST_MAX_HEIGHT_DP.dp),
            ) {
                if (scanned.isEmpty() && !loading) {
                    Text(
                        "没有扫描到 WiFi。\n请确认已开启 WiFi、定位开关，并授予定位权限。",
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceContainerVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                LazyColumn(state = listState, modifier = Modifier.fillMaxWidth()) {
                    items(scanned, key = { it }) { ssid ->
                        val added = ssid in existingSet
                        val checked = added || picked.contains(ssid)
                        val interaction = remember { MutableInteractionSource() }
                        val pressed by interaction.collectIsPressedAsState()
                        // 按下去是圆角高亮，不是方角 ripple
                        val pressBg by animateColorAsState(
                            targetValue = if (pressed && !added) {
                                colorScheme.primary.copy(alpha = 0.10f)
                            } else {
                                Color.Transparent
                            },
                            animationSpec = tween(120),
                            label = "ssidPress",
                        )
                        val pressScale by animateFloatAsState(
                            targetValue = if (pressed && !added) 0.985f else 1f,
                            animationSpec = tween(120),
                            label = "ssidScale",
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 2.dp, vertical = 2.dp)
                                .graphicsLayer {
                                    scaleX = pressScale
                                    scaleY = pressScale
                                }
                                .clip(RoundedCornerShape(12.dp))
                                .background(pressBg)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                    enabled = !added,
                                ) {
                                    if (picked.contains(ssid)) picked.remove(ssid) else picked.add(ssid)
                                }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                state = if (checked) ToggleableState.On else ToggleableState.Off,
                                onClick = null,
                                enabled = !added,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                ssid,
                                fontSize = 14.sp,
                                color = colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (added) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "已添加",
                                    fontSize = 11.sp,
                                    color = colorScheme.onSurfaceContainerVariant,
                                )
                            }
                        }
                    }
                }
                VerticalScrollBar(
                    adapter = rememberScrollBarAdapter(listState),
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight(),
                )
            }

            Spacer(Modifier.size(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = onDismissRequest,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "确定",
                    onClick = { onConfirm(picked.toList()) },
                    enabled = picked.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
