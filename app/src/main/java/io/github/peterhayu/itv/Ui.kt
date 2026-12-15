package io.github.peterhayu.itv

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The Roku layouts are drawn for 1920x1080 px; a 1080p or 4K TV is 960x540 dp
val Int.px: Dp get() = (this / 2f).dp
val Int.pxSp: TextUnit get() = (this / 2f).sp
