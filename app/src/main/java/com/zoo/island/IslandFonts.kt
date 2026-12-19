package com.zoo.island

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.zoo.R

/**
 * Typography, exactly as the HTML defines it:
 * headings / labels / buttons Inter SemiBold (600),
 * body Inter Regular (400), numbers and addresses
 * JetBrains Mono Medium (500).
 */
val IslandSans = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

val IslandMono = FontFamily(
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
)
