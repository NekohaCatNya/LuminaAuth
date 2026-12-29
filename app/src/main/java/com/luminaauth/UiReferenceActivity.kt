package com.luminaauth

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luminaauth.abouteffect.LocalEnableBlur
import com.luminaauth.about.OpenSourceItem
import com.luminaauth.theme.LuminaAuthTheme
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import androidx.compose.ui.input.nestedscroll.nestedScroll

class UiReferenceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LuminaAuthTheme {
                com.luminaauth.ui.glass.BarBlurHost(
                    enabled = isRuntimeShaderSupported(),
                    liquidGlassEnabled = true,
                ) {
                    CompositionLocalProvider(LocalEnableBlur provides true) {
                        UiReferenceContent(
                            items = listOf(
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
                            ),
                            onBack = { finish() },
                            onOpenLink = { url ->
                                if (url.isNotEmpty()) {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.ui_ref_slide_in_left, R.anim.ui_ref_slide_out_right)
    }
}

@Composable
private fun UiReferenceContent(
    items: List<OpenSourceItem>,
    onBack: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val listState = rememberLazyListState()
    Scaffold(
        containerColor = colorScheme.surface,
        topBar = {
            com.luminaauth.ui.glass.GlassPageTopBar(
                title = "UI 参考",
                scrollBehavior = scrollBehavior,
                onBack = onBack,
            )
        },
        popupHost = { top.yukonga.miuix.kmp.utils.MiuixPopupUtils.MiuixPopupHost() },
    ) { topPadding ->
        com.luminaauth.ui.glass.BarBackdropContent(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .overScrollVertical()
                    .scrollEndHaptic()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = topPadding.calculateTopPadding() + 8.dp,
                    bottom = 32.dp,
                ),
            ) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.defaultColors(colorScheme.surfaceContainer),
                    ) {
                        items.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenLink(item.url) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (item.iconRes != 0) {
                                        Icon(
                                            painter = painterResource(id = item.iconRes),
                                            contentDescription = null,
                                            tint = colorScheme.onSurface,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.size(16.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.name, fontSize = 15.sp, color = colorScheme.onSurface)
                                    Text(
                                        item.description,
                                        fontSize = 12.sp,
                                        color = colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                Text(
                                    text = "›",
                                    fontSize = 20.sp,
                                    color = colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
