package fr.priuscockpit.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import fr.priuscockpit.AppModel
import fr.priuscockpit.R
import fr.priuscockpit.ScreenLock
import fr.priuscockpit.core.Align
import fr.priuscockpit.core.CockpitFrame
import fr.priuscockpit.core.CockpitRenderer
import fr.priuscockpit.core.Glide
import fr.priuscockpit.core.LaunchPhase
import fr.priuscockpit.core.Motion
import fr.priuscockpit.core.MotionClock
import fr.priuscockpit.core.Smoother
import fr.priuscockpit.core.Surface2D
import fr.priuscockpit.core.VehicleState
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Implémentation Android de la surface de dessin. Réutilise ses objets : aucune allocation notable par image. */
class AndroidSurface(context: Context) : Surface2D {
    lateinit var canvas: Canvas
    override var width = 0f
    override var height = 0f
    private val medium = context.resources.getFont(R.font.saira_medium)
    private val bold = context.resources.getFont(R.font.saira_bold)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var glowKey = floatArrayOf()
    private var glowColor = 0
    private val rect = RectF()

    override fun arc(cx: Float, cy: Float, r: Float, start: Float, sweep: Float, stroke: Float, color: Int, round: Boolean) {
        this.stroke.strokeWidth = stroke
        this.stroke.color = color
        this.stroke.strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.BUTT
        rect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(rect, start, sweep, false, this.stroke)
    }

    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, stroke: Float, color: Int) {
        this.stroke.strokeWidth = stroke
        this.stroke.color = color
        this.stroke.strokeCap = Paint.Cap.BUTT
        canvas.drawLine(x1, y1, x2, y2, this.stroke)
    }

    override fun box(x: Float, y: Float, w: Float, h: Float, radius: Float, color: Int) {
        fill.color = color
        rect.set(x, y, x + w, y + h)
        canvas.drawRoundRect(rect, radius, radius, fill)
    }

    override fun glow(cx: Float, cy: Float, r: Float, color: Int) {
        val key = floatArrayOf(cx, cy, r)
        if (!key.contentEquals(glowKey) || color != glowColor) {
            glowKey = key; glowColor = color
            glowPaint.shader = RadialGradient(cx, cy, r, color, color and 0xFFFFFF, Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, r, glowPaint)
    }

    override fun text(s: String, x: Float, y: Float, size: Float, color: Int, align: Align, bold: Boolean) {
        text.typeface = if (bold) this.bold else medium
        text.textSize = size
        text.color = color
        text.textAlign = when (align) {
            Align.LEFT -> Paint.Align.LEFT; Align.CENTER -> Paint.Align.CENTER; Align.RIGHT -> Paint.Align.RIGHT
        }
        canvas.drawText(s, x, y, text)
    }
}

/** Compteur animé. Les mesures arrivent ~10 fois par seconde, le lissage redessine à chaque image de l'écran. */
@Composable
fun Gauge(model: AppModel, full: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val surface = remember { AndroidSurface(context) }
    val palette = LocalPalette.current
    val renderer = remember(palette) { CockpitRenderer(palette) }
    val rpm = remember { Smoother(0.12).apply { step(model.state.rpm ?: 0.0, 0.0) } }
    val speed = remember { Smoother(0.18).apply { step(model.state.speed ?: 0.0, 0.0) } }
    val power = remember { Smoother(0.15).apply { step(model.state.hvPower ?: 0.0, 0.0) } }
    val demand = remember { Smoother(0.2).apply { step(model.demandKw.toDouble(), 0.0) } }
    val format = remember { DateTimeFormatter.ofPattern("HH:mm") }
    var clock by remember { mutableStateOf(LocalTime.now().format(format)) }
    val accel = remember { Smoother(0.07) }
    val regen = remember { Smoother(0.09) }
    val pads = remember { Smoother(0.09) }
    val steer = remember { Glide() }
    val clockwork = remember { MotionClock() }
    var motion by remember { mutableStateOf(Motion(still = true)) }
    val animate = LocalAnimate.current
    var frame by remember { mutableLongStateOf(0L) }

    LaunchedEffect(renderer, animate) {
        var last = 0L
        while (true) withFrameNanos { now ->
            val dt = if (last == 0L) 0.0 else (now - last) / 1e9
            last = now
            val s = model.state
            rpm.step(s.rpm ?: 0.0, dt)
            speed.step(s.speed ?: 0.0, dt)
            power.step(s.hvPower ?: 0.0, dt)
            demand.step(model.demandKw.toDouble(), dt)
            accel.step(s.accel ?: 0.0, dt)
            regen.step(s.brakeRegen ?: 0.0, dt)
            pads.step(s.brakePads ?: 0.0, dt)
            steer.step(s.steering ?: 0.0, dt)
            motion = clockwork.step(dt, renderer.zoneColor(model.zone), model.launchPhase, animate)
            frame = now
        }
    }

    LaunchedEffect(Unit) {
        while (true) { clock = LocalTime.now().format(format); delay(5_000) }
    }

    androidx.compose.foundation.Canvas(modifier.semantics { contentDescription = "Compteur : vitesse, régime moteur et mode hybride" }) {
        frame // relit l'horloge : force le dessin à chaque image
        val f = CockpitFrame(
            model.state, rpm.value.toFloat(), speed.value.toFloat(), power.value.toFloat(),
            model.zone, demand.value.toFloat(), model.g, model.gPeak, 
            model.state.accel?.let { accel.value.toFloat() }, model.state.brakeRegen?.let { (regen.value / VehicleState.BRAKE_FULL * 100).toFloat() },
            (pads.value / VehicleState.BRAKE_FULL * 100).toFloat(), model.padThreshold, model.state.steering?.let { steer.value.toFloat() }, clock, model.alert,
            model.launchPhase, model.launchHeld, model.launchElapsed, model.launchResult, motion, model.linkState.badge,
        )
        drawIntoCanvas {
            surface.canvas = it.nativeCanvas
            surface.width = size.width
            surface.height = size.height
            if (full) renderer.landscape(surface, f) else renderer.square(surface, f)
        }
    }
}

@Composable
fun CockpitScreen(model: AppModel) {
    // Petite vibration à l'armement, au « PRÊT » et au départ.
    val view = LocalView.current
    val ready by remember { derivedStateOf { model.launchPhase == LaunchPhase.ARMED && model.state.timeMs >= 0 && model.launchHeld >= CockpitRenderer.READY_AFTER } }
    LaunchedEffect(model.launchPhase, ready) {
        if (model.launchPhase == LaunchPhase.ARMED || model.launchPhase == LaunchPhase.RUNNING) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
    var controls by remember { mutableStateOf(true) }
    LaunchedEffect(controls) { if (controls) { delay(4_000); controls = false } }

    // Même marge des deux côtés, pour que le cadran reste centré malgré la caméra.
    val cutout = WindowInsets.displayCutout.asPaddingValues()
    val side = maxOf(cutout.calculateLeftPadding(LayoutDirection.Ltr), cutout.calculateRightPadding(LayoutDirection.Ltr))
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { controls = !controls } }
            .padding(horizontal = side),
    ) {
        Gauge(model, full = true, modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = if (model.hud) -1f else 1f })
        AnimatedVisibility(
            controls && model.launchPhase == LaunchPhase.IDLE, Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(motion()) + slideInVertically(motion()) { it / 2 }, exit = fadeOut(motion()) + slideOutVertically(motion()) { it / 2 },
        ) {
            Row(
                Modifier.padding(12.dp).background(Color(0xE60D1419), Shapes.large).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BigButton("Menus") { model.chooseLock(ScreenLock.PORTRAIT) }
                BigButton(if (model.lock == ScreenLock.LANDSCAPE) "Rotation auto" else "Bloquer paysage") {
                    model.chooseLock(if (model.lock == ScreenLock.LANDSCAPE) ScreenLock.AUTO else ScreenLock.LANDSCAPE)
                }
                BigButton(if (model.night) "Mode jour" else "Mode nuit") { model.chooseNight(!model.night) }
                if (!model.live) BigButton("Launch") { model.demoLaunch() }
                BigButton(if (model.hud) "Quitter le HUD" else "HUD") { model.hud = !model.hud }
            }
        }
    }
}
