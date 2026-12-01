package com.hhst.youtubelite.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object SettingsTokens {
    const val BODY_SIZE = 14
    const val BODY_LINE = 20
    const val DETAIL_SIZE = 12
    const val DETAIL_LINE = 18
    const val TITLE_SIZE = 20
    const val TITLE_LINE = 26
    val RowHeight = 48.dp
    val IconSize = 24.dp
    val PageInset = 16.dp
}

@Composable
fun settingsAppBarHeight() = with(LocalDensity.current) {
    maxOf(SettingsTokens.RowHeight, SettingsTokens.TITLE_LINE.sp.toDp() + 20.dp)
}
