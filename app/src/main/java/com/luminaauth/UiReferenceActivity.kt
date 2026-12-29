package com.luminaauth

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.luminaauth.abouteffect.LocalEnableBlur
import com.luminaauth.about.OpenSourceItem
import com.luminaauth.theme.LuminaAuthTheme
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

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
                    Card {
                        items.forEach { item ->
                            BasicComponent(
                                title = item.name,
                                summary = item.description,
                                startAction = {
                                    Box(modifier = Modifier.size(28.dp)) {
                                        Icon(
                                            painter = painterResource(id = item.iconRes),
                                            contentDescription = null,
                                            tint = colorScheme.onSurface,
                                            modifier = Modifier
                                                .padding(3.dp)
                                                .fillMaxSize(),
                                        )
                                    }
                                },
                                endActions = {
                                    Icon(
                                        imageVector = MiuixIcons.Basic.ArrowRight,
                                        contentDescription = null,
                                        modifier = Modifier.size(width = 10.dp, height = 16.dp),
                                        tint = colorScheme.onSurfaceVariantActions,
                                    )
                                },
                                onClick = { onOpenLink(item.url) },
                            )
                        }
                    }
                }
            }
        }
    }
}
