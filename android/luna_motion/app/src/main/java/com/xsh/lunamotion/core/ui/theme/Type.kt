// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunamotion.core.ui.theme
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// UI-SPEC tokens.type + the angle-card numeric style (46px mono → 46sp monospace)
val LunaTypography = Typography(
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 29.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp),
)

/** Big mono numerals for the yaw/pitch card. */
val AngleNumberStyle = TextStyle(
    fontWeight = FontWeight.SemiBold,
    fontSize = 46.sp,
    lineHeight = 53.sp,
    fontFamily = FontFamily.Monospace,
)
