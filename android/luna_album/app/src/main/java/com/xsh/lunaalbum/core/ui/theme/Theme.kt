// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.ui.theme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val LunaColors = darkColorScheme(
    primary = Primary,
    onPrimary = OnPrimary,
    surface = Surface,
    onSurface = TextPrimary,
    background = Background,
    onBackground = TextPrimary,
    onSurfaceVariant = TextSecondary,
    outline = Divider,
    error = Error,
)

/** Dark-only theme; tokens mirror ui-design.html (UI-SPEC single source). */
@Composable
fun LunaAlbumTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = LunaColors, typography = LunaTypography, content = content)
}
