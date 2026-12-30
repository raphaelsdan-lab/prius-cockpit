package fr.priuscockpit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import fr.priuscockpit.core.Fill
import fr.priuscockpit.core.Readiness
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration

/** Ouvre la vraie app écran par écran. Échoue si un écran plante, et garde une capture de chacun. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = PriusApp::class)
class ScreensTest {
    private val out = File(System.getProperty("captures") ?: "build/captures").apply { mkdirs() }

    private fun shoot(name: String, qualifiers: String, prepare: (AppModel) -> Unit) {
        // Les images avancent au rythme de l'horloge simulée, sinon une animation sans fin bloque le test.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        RuntimeEnvironment.setQualifiers(qualifiers)
        val model = (RuntimeEnvironment.getApplication() as PriusApp).model
        model.chooseAnimations(false)
        repeat(1700) { model.demoTick() }
        prepare(model)
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        val v = c.get().window.decorView
        assertTrue(v.width > 0 && v.height > 0)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        c.pause().stop().destroy()
    }

    private val tall = "w412dp-h3000dp-port-xhdpi"

    @Test fun cockpit() = shoot("paysage", "w915dp-h412dp-land-xhdpi") {}
    @Test fun dashboard() = shoot("1-compteur", tall) {}
    @Test fun dashboardPhoneSize() = shoot("1-compteur-ecran", "w412dp-h915dp-port-xhdpi") {}
    @Test fun trips() = shoot("2-trajets", tall) { it.tab = 1; it.finishTrip(); repeat(900) { _ -> it.demoTick() } }
    @Test fun tripDetail() = shoot("2-trajet-detail", tall) { it.tab = 1; it.openTrip = it.session.log() }
    @Test fun engine() = shoot("3-moteur", tall) { it.tab = 2 }
    @Test fun battery() = shoot("4-batterie", tall) { it.tab = 3 }
    @Test fun more() = shoot("5-plus", "w412dp-h915dp-port-xhdpi") { it.tab = 4 }
    @Test fun connection() = shoot("5-connexion", tall) { it.tab = 4; it.sub = SubPage.CONNECTION }
    @Test fun diagnostic() = shoot("5-diagnostic", "w412dp-h915dp-port-xhdpi") { it.tab = 4; it.sub = SubPage.DIAGNOSTIC }
    @Test fun diagnosticResult() = shoot("5-diagnostic-resultat", tall) {
        it.tab = 4; it.sub = SubPage.DIAGNOSTIC
        it.diagnostic = DiagnosticResult(listOf("P0171", "P3000"), listOf("P0420"), null, Readiness(true, 2, listOf("Catalyseur", "Sondes à oxygène"), listOf("Vapeurs d'essence")))
    }
    @Test fun cockpitLaunch() = shoot("paysage-launch", "w915dp-h412dp-land-xhdpi") { it.demoLaunch(); repeat(50) { _ -> it.demoTick() } }
    @Test fun withAnimations() = shoot("avec-animations", "w412dp-h915dp-port-xhdpi") { it.chooseAnimations(true); it.tab = 3 }
    @Test fun cockpitWithAnimations() = shoot("paysage-anime", "w915dp-h412dp-land-xhdpi") { it.chooseAnimations(true); it.demoLaunch(); repeat(70) { _ -> it.demoTick() } }
    @Test fun cockpitAlert() = shoot("paysage-alerte-nuit", "w915dp-h412dp-land-xhdpi") { it.chooseNight(true); it.chooseOverheat(true); repeat(420) { _ -> it.demoTick() } }
    @Test fun terminal() = shoot("5-terminal", "w412dp-h915dp-port-xhdpi") { it.tab = 4; it.sub = SubPage.TERMINAL }
    @Test fun settings() = shoot("5-reglages", tall) { it.tab = 4; it.sub = SubPage.SETTINGS }
    @Test fun fills() = shoot("5-pleins", tall) {
        it.tab = 4; it.sub = SubPage.FILLS
        it.addFill(Fill(1_798_000_000_000, 243_100, 28.0, 12.0, 34.0)); it.addFill(Fill(1_798_600_000_000, 243_840, 27.0, 11.5, 33.2))
    }
    @Test @Config(qualifiers = "w360dp-h740dp-port-xhdpi", fontScale = 1.3f) fun smallPhoneBigText() = shoot("petit-ecran-gros-texte", "w360dp-h740dp-port-xhdpi") { it.tab = 1 }
}
