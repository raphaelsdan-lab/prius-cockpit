package fr.priuscockpit

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import fr.priuscockpit.ui.CockpitScreen
import fr.priuscockpit.ui.CockpitTheme
import fr.priuscockpit.ui.PortraitApp

class MainActivity : ComponentActivity() {
    private val model get() = (application as PriusApp).model

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent {
            val c = LocalConfiguration.current
            val landscape = c.screenWidthDp > c.screenHeightDp
            LaunchedEffect(model.lock) {
                requestedOrientation = when (model.lock) {
                    ScreenLock.AUTO -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
                    ScreenLock.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    ScreenLock.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            }
            LaunchedEffect(landscape) { immersive(landscape) }
            CockpitTheme(model.night, model.animations && systemAnimations()) { if (landscape) CockpitScreen(model) else PortraitApp(model) }
        }
    }

    /** Respecte le réglage Android « Supprimer les animations ». */
    private fun systemAnimations() = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    override fun onStart() { super.onStart(); model.onForeground() }
    override fun onStop() { model.onBackground(); super.onStop() }

    /** Compteur plein écran, écran maintenu allumé. */
    private fun immersive(on: Boolean) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) {
            bars.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
