package com.luminaauth.ui.icons

import androidx.compose.ui.graphics.vector.ImageVector
import top.yukonga.miuix.kmp.icon.MiuixIcons as MiuixSymbols
import top.yukonga.miuix.kmp.icon.symbol.Add as symbolAdd
import top.yukonga.miuix.kmp.icon.symbol.ArrowRight as symbolArrowRight
import top.yukonga.miuix.kmp.icon.symbol.Back as symbolBack
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward as symbolChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1 as symbolClose
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen as symbolHomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Info as symbolInfo
import top.yukonga.miuix.kmp.icon.symbol.Link as symbolLink
import top.yukonga.miuix.kmp.icon.symbol.Log1 as symbolLog1
import top.yukonga.miuix.kmp.icon.symbol.Ok as symbolOk
import top.yukonga.miuix.kmp.icon.symbol.Refresh as symbolRefresh
import top.yukonga.miuix.kmp.icon.symbol.Settings as symbolSettings
import top.yukonga.miuix.kmp.icon.symbol.Speaker as symbolSpeaker
import top.yukonga.miuix.kmp.icon.symbol.Theme as symbolTheme
import top.yukonga.miuix.kmp.icon.symbol.Tune as symbolTune
import top.yukonga.miuix.kmp.symbol.toImageVector

/**
 * 应用内统一图标入口。
 *
 * 当前 miuix（rc07）的图标体系已由旧的 `icon.extended`（直接给 ImageVector）迁移到
 * `icon.symbol`（可变形 VariableSymbol，按字重生成轮廓）。这里把工程实际用到的图标
 * 一次性转成 ImageVector 并缓存，调用方仍写 `Icon(imageVector = MiuixIcons.Back, ...)`，
 * 只需把 import 指向本文件：既用上新版 miuix 图标，也不用改动各处调用。
 */
object MiuixIcons {

    private val add: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolAdd.toImageVector() }
    private val back: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolBack.toImageVector() }
    private val chevronForward: Lazy<ImageVector> =
        lazy { MiuixSymbols.Symbol.symbolChevronForward.toImageVector() }
    private val close: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolClose.toImageVector() }
    // 底部 Dock 用：主页（实心小房子）与日志（实心文档）
    private val homeScreen: Lazy<ImageVector> =
        lazy { MiuixSymbols.Symbol.symbolHomeScreen.toImageVector() }
    private val log1: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolLog1.toImageVector() }
    private val info: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolInfo.toImageVector() }
    private val link: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolLink.toImageVector() }
    private val ok: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolOk.toImageVector() }
    private val refresh: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolRefresh.toImageVector() }
    // OOBE 圆形按钮用的右箭头：miuix symbol 是可变字重（150~700，默认 330），这里用 500 加粗一档
    private val arrowRight: Lazy<ImageVector> =
        lazy { MiuixSymbols.Symbol.symbolArrowRight.toImageVector(500f) }
    private val settings: Lazy<ImageVector> =
        lazy { MiuixSymbols.Symbol.symbolSettings.toImageVector() }
    private val speaker: Lazy<ImageVector> =
        lazy { MiuixSymbols.Symbol.symbolSpeaker.toImageVector() }
    private val theme: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolTheme.toImageVector() }
    private val tune: Lazy<ImageVector> = lazy { MiuixSymbols.Symbol.symbolTune.toImageVector() }

    val Add: ImageVector get() = add.value
    val Back: ImageVector get() = back.value
    val ChevronForward: ImageVector get() = chevronForward.value
    val Close: ImageVector get() = close.value
    val HomeScreen: ImageVector get() = homeScreen.value
    val Log1: ImageVector get() = log1.value
    val Info: ImageVector get() = info.value
    val Link: ImageVector get() = link.value
    val Ok: ImageVector get() = ok.value
    val Refresh: ImageVector get() = refresh.value
    val ArrowRight: ImageVector get() = arrowRight.value
    val Settings: ImageVector get() = settings.value
    val Speaker: ImageVector get() = speaker.value
    val Theme: ImageVector get() = theme.value
    val Tune: ImageVector get() = tune.value
}
