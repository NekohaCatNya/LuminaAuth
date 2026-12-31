package com.luminaauth.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.luminaauth.R
import top.yukonga.miuix.kmp.theme.TextStyles
import top.yukonga.miuix.kmp.theme.defaultTextStyles

/**
 * 全应用统一字体：MiSans（小米官方字体，免费商用）。
 * 四个字重分别对应 Normal(400) / Medium(500) / SemiBold(600) / Bold(700)。
 */
val MiSansFontFamily: FontFamily = FontFamily(
    Font(R.font.misans_regular, FontWeight.Normal),
    Font(R.font.misans_medium, FontWeight.Medium),
    Font(R.font.misans_semibold, FontWeight.SemiBold),
    Font(R.font.misans_bold, FontWeight.Bold),
)

/**
 * 把 Miuix 自带的一套文字样式整体替换为 MiSans 字族，其余字号 / 行高 / 字重保持不变。
 */
fun miSansTextStyles(): TextStyles {
    val base = defaultTextStyles()
    return base.copy(
        main = base.main.copy(fontFamily = MiSansFontFamily),
        paragraph = base.paragraph.copy(fontFamily = MiSansFontFamily),
        body1 = base.body1.copy(fontFamily = MiSansFontFamily),
        body2 = base.body2.copy(fontFamily = MiSansFontFamily),
        button = base.button.copy(fontFamily = MiSansFontFamily),
        footnote1 = base.footnote1.copy(fontFamily = MiSansFontFamily),
        footnote2 = base.footnote2.copy(fontFamily = MiSansFontFamily),
        headline1 = base.headline1.copy(fontFamily = MiSansFontFamily),
        headline2 = base.headline2.copy(fontFamily = MiSansFontFamily),
        subtitle = base.subtitle.copy(fontFamily = MiSansFontFamily),
        title1 = base.title1.copy(fontFamily = MiSansFontFamily),
        title2 = base.title2.copy(fontFamily = MiSansFontFamily),
        title3 = base.title3.copy(fontFamily = MiSansFontFamily),
        title4 = base.title4.copy(fontFamily = MiSansFontFamily),
    )
}