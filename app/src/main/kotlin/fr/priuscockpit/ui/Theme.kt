package fr.priuscockpit.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import fr.priuscockpit.R
import fr.priuscockpit.core.Palette

val Saira = FontFamily(Font(R.font.saira_medium, FontWeight.Medium), Font(R.font.saira_bold, FontWeight.Bold))
/** Faux si les animations sont coupées dans l'app ou dans Android. */
val LocalAnimate = staticCompositionLocalOf { true }
val LocalPalette = staticCompositionLocalOf { Palette.DAY }

val Palette.inkC get() = Color(ink)
val Palette.dimC get() = Color(dim)
val Palette.lineC get() = Color(faint)
val Palette.chargeC get() = Color(charge)
val Palette.evC get() = Color(ev)
val Palette.engineC get() = Color(engine)
val Palette.regenC get() = Color(regen)
val Palette.warnC get() = Color(warn)
val Palette.alarmC get() = Color(alarm)
val Panel = Color(0xFF0D1419)

/** Durée d'animation habituelle, ou changement immédiat si les animations sont coupées. */
@Composable
fun <T> motion(ms: Int = 260): FiniteAnimationSpec<T> = if (LocalAnimate.current) tween(ms) else snap()

@Composable
fun CockpitTheme(night: Boolean, animate: Boolean, content: @Composable () -> Unit) {
    val p = if (night) Palette.NIGHT else Palette.DAY
    val scheme = darkColorScheme(
        primary = p.chargeC, onPrimary = Color.Black, background = Color.Black, onBackground = p.inkC,
        surface = Color.Black, onSurface = p.inkC, surfaceVariant = Panel, onSurfaceVariant = p.dimC,
        outline = p.dimC, error = p.alarmC,
    )
    CompositionLocalProvider(LocalPalette provides p, LocalAnimate provides animate) { MaterialTheme(colorScheme = scheme, content = content) }
}
