package fr.priuscockpit.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class Align { LEFT, CENTER, RIGHT }

/**
 * Surface de dessin minimale. L'app l'implémente avec android.graphics.Canvas, l'outil d'aperçu avec Java2D :
 * les captures du README viennent donc exactement du même code que l'app.
 * Angles en degrés, 0 = droite, sens horaire. Couleurs ARGB.
 */
interface Surface2D {
    val width: Float
    val height: Float
    fun arc(cx: Float, cy: Float, r: Float, start: Float, sweep: Float, stroke: Float, color: Int, round: Boolean = false)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, stroke: Float, color: Int)
    fun box(x: Float, y: Float, w: Float, h: Float, radius: Float, color: Int)
    fun glow(cx: Float, cy: Float, r: Float, color: Int)
    /** [y] est la ligne de base. */
    fun text(s: String, x: Float, y: Float, size: Float, color: Int, align: Align = Align.CENTER, bold: Boolean = false)
}

/** Valeurs lissées à afficher, et valeurs lentes prises telles quelles. */
data class CockpitFrame(
    val state: VehicleState,
    val rpm: Float,
    val speed: Float,
    val power: Float,
    val zone: DriveZone = DriveZone.READY,
    /** Puissance totale demandée, en kW. */
    val demandKw: Float = 0f,
    val g: GVector? = null,
    val gPeak: Double = 0.0,
    /** Pédales lissées en % ; [brakeRegen] et [brakePads] s'empilent dans la barre de frein. */
    val accel: Float? = null,
    val brakeRegen: Float? = null,
    val brakePads: Float = 0f,
    /** Appui moyen où les plaquettes prennent le relais, appris sur la voiture. */
    val padThreshold: Double? = null,
    val steering: Float? = null,
    val clock: String? = null,
    val alert: String? = null,
    val launch: LaunchPhase = LaunchPhase.IDLE,
    val launchHeld: Double = 0.0,
    val launchElapsed: Double = 0.0,
    val launchResult: LaunchResult? = null,
    val motion: Motion = Motion(still = true),
    /** Mention en haut à gauche : « DÉMO », « CONNEXION »… */
    val badge: String? = null,
)

data class Palette(
    val ink: Int, val dim: Int, val faint: Int,
    val charge: Int, val ev: Int, val engine: Int, val regen: Int, val warn: Int, val alarm: Int,
) {
    companion object {
        val DAY = Palette(0xFFF4F8FB.toInt(), 0xFF9DB0BD.toInt(), 0xFF22303A.toInt(), 0xFF3D8BFF.toInt(), 0xFF19D3F5.toInt(), 0xFFFF7A1A.toInt(), 0xFF35E07B.toInt(), 0xFFFFC233.toInt(), 0xFFFF3B47.toInt())
        /** Nuit : même lecture, luminosité réduite. */
        val NIGHT = Palette(0xFFB9C2C8.toInt(), 0xFF6F7F8A.toInt(), 0xFF172128.toInt(), 0xFF2A62B5.toInt(), 0xFF128FA6.toInt(), 0xFFB8550F.toInt(), 0xFF249A55.toInt(), 0xFFB98A20.toInt(), 0xFFD0323C.toInt())
    }
}

private fun Int.alpha(a: Float) = (this and 0xFFFFFF) or ((a.coerceIn(0f, 1f) * 255).roundToInt() shl 24)

/** Mélange opaque de deux couleurs : évite les joints visibles entre segments voisins. */
private fun mix(a: Int, b: Int, t: Float): Int {
    fun ch(shift: Int) = ((a shr shift and 255) + ((b shr shift and 255) - (a shr shift and 255)) * t).roundToInt().coerceIn(0, 255) shl shift
    return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
}

class CockpitRenderer(private val p: Palette) {
    companion object {
        const val MAX_RPM = 5000f
        const val RED_FROM = 4500f
        private const val START = 150f
        private const val SWEEP = 240f
        private const val MAX_KW = 21.0
        /** Maintien nécessaire avant « PRÊT », et durée à ne pas dépasser pour ménager la mécanique, en secondes. */
        const val READY_AFTER = 1.5
        const val TOO_LONG = 5.0
        private const val ECO_KW = 20f
        private const val FULL_KW = 60f
        const val KW_TO_HP = 1.35962
    }

    fun zoneColor(z: DriveZone) = when (z) {
        DriveZone.CHARGE -> p.charge; DriveZone.ECO -> p.regen; DriveZone.POWER -> p.engine; DriveZone.READY -> p.dim
    }

    /** Cockpit plein écran : l'essentiel seulement. Le reste est dans les pages en portrait. */
    fun landscape(s: Surface2D, f: CockpitFrame) {
        val h = s.height; val w = s.width; val u = h / 420f
        val r = min(h * 0.455f, w * 0.215f); val cx = w / 2; val cy = h * 0.56f
        streaks(s, f, cx, cy, r)
        gauge(s, f, cx, cy, r)

        val st = f.state
        val left = 30 * u; val right = w - left
        val colW = min(cx - r * 1.2f - left, 190 * u)
        readout(s, u, left, 130 * u, colW, "TEMP. MOTEUR", st.coolant, "°C", 20.0, 110.0, if ((st.coolant ?: 90.0) < 60) p.charge else heat(st.coolant, 98.0, 104.0), ease(f.motion.boot))
        readout(s, u, left, 243 * u, colW, "TEMP. BATTERIE", st.hvTempMax, "°C", 10.0, 55.0, heat(st.hvTempMax, 40.0, 45.0), ease(f.motion.boot))
        readout(s, u, left, 356 * u, colW, "CHARGE BATTERIE", st.soc, "%", 40.0, 80.0, barsColor(st.chargeBars), ease(f.motion.boot), st.chargeBars ?: 0)

        val colR = min(colW, 176 * u); val mid = right - colR / 2
        gMeter(s, u, f, mid, 112 * u, 60 * u)
        pedal(s, u, right - colR, colR * 0.22f, "FREIN", f.brakeRegen, f.brakePads, f.padThreshold)
        pedal(s, u, right - colR + colR * 0.32f, colR * 0.22f, "GAZ", f.accel, null, null)
        wheel(s, u, right - colR * 0.19f, 306 * u, colR * 0.19f, f.steering)
        f.clock?.let { s.text(it, right, 34 * u, 24 * u, p.dim, Align.RIGHT, true) }

        val done = f.launchResult
        if (f.alert != null || done != null) {
            // Le bandeau descend depuis le haut quand il apparaît.
            val slide = if (f.alert == null) (1 - ease(f.motion.phaseTime / 0.35f)) * -36 * u else 0f
            val bw = min(w * 0.6f, 470 * u)
            s.box(cx - bw / 2, 3 * u + slide, bw, 31 * u, 15.5f * u, if (f.alert != null) p.alarm else p.regen)
            s.text(f.alert ?: resultText(done!!), cx, 24.5f * u + slide, 17 * u, if (f.alert != null) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(), Align.CENTER, true)
        }
        f.badge?.let { s.text(it, left, 32 * u, 15 * u, p.warn, Align.LEFT, true) }
    }

    /** Cadran seul, centré dans un carré. */
    fun square(s: Surface2D, f: CockpitFrame) =
        gauge(s, f, s.width / 2, s.height * 0.55f, min(s.width, s.height) * 0.425f)

    private fun barsColor(n: Int?) = if (n == null) p.dim else if (n <= 2) p.warn else if (n >= 7) p.regen else p.charge

    /** Les 8 crans de l'écran Toyota. */
    private fun bars(s: Surface2D, u: Float, x: Float, y: Float, w: Float, n: Int, boot: Float) {
        val gap = 3 * u; val one = (w - 7 * gap) / 8
        for (i in 0 until 8) s.box(x + i * (one + gap), y, one, 9 * u, 2.5f * u, if (i < n * boot) barsColor(n) else p.faint)
    }

    private fun heat(v: Double?, warn: Double, alarm: Double) = when {
        v == null -> p.dim; v >= alarm -> p.alarm; v >= warn -> p.warn; else -> p.regen
    }

    private fun gauge(s: Surface2D, f: CockpitFrame, cx: Float, cy: Float, r: Float) {
        val zone = f.zone; val m = f.motion
        val armed = f.launch == LaunchPhase.ARMED
        val color = if (armed) launchColor(f) else m.accent ?: zoneColor(zone)
        val pulse = if (armed && !m.still) 0.5f + 0.5f * sin(m.time * 9f) else 0f
        val over = f.rpm >= RED_FROM
        s.glow(cx, cy, r * 1.02f, (if (over) p.alarm else color).alpha(0.22f + 0.22f * pulse))

        // Piste, zone rouge et graduations
        val band = r * 0.115f; val rb = r * 0.93f
        s.arc(cx, cy, rb, START, SWEEP, band, p.faint)
        val redStart = START + SWEEP * RED_FROM / MAX_RPM
        s.arc(cx, cy, rb, redStart, START + SWEEP - redStart, band, p.alarm.alpha(0.45f))
        for (i in 0..50) {
            if (i / 50f > m.boot * 1.8f) break // allumage : les graduations apparaissent une à une
            val a = START + SWEEP * i / 50f; val major = i % 10 == 0
            val c = if (i >= 45) p.alarm else if (major) p.ink else p.dim.alpha(0.55f)
            val r1 = r * 0.845f; val r2 = r * if (major) 0.775f else if (i % 5 == 0) 0.795f else 0.815f
            ray(s, cx, cy, a, r1, r2, r * if (major) 0.018f else 0.008f, c)
            if (major) { val (x, y) = polar(cx, cy, a, r * 0.68f); s.text("${i / 10}", x, y + r * 0.04f, r * 0.115f, c, Align.CENTER, true) }
        }

        // Progression : dégradé par segments, halo et pointe
        // Allumage : l'aiguille balaie tout le cadran puis revient à sa vraie valeur
        val real = (f.rpm / MAX_RPM).coerceIn(0f, 1f)
        val sweep = if (m.boot >= 1f) real else if (m.boot < 0.55f) ease(m.boot / 0.55f) else 1f + (real - 1f) * ease((m.boot - 0.55f) / 0.45f)
        val end = SWEEP * sweep
        if (end > 0.5f) {
            val hot = if (over || m.boot < 1f && sweep > RED_FROM / MAX_RPM) p.alarm else color
            s.arc(cx, cy, rb, START, end, band * 2.1f, hot.alpha(0.10f))
            s.arc(cx, cy, rb, START, end, band * 1.5f, hot.alpha(0.16f))
            var a = 0f
            while (a < end) {
                val seg = min(3f, end - a)
                s.arc(cx, cy, rb, START + a, seg + 0.25f, band, mix(p.faint, hot, 0.3f + 0.7f * (a + seg) / end))
                a += 3f
            }
            ray(s, cx, cy, START + end, r * 1.01f, r * 0.72f, r * 0.05f, hot.alpha(0.35f))
            ray(s, cx, cy, START + end, r * 1.01f, r * 0.72f, r * 0.022f, p.ink)
        }

        // Jauges latérales : recharge à gauche, puissance demandée à droite (verte jusqu'à POWER, puis orange)
        val ro = r * 1.1f; val ow = r * 0.05f; val span = 76f
        s.arc(cx, cy, ro, 142f, span, ow, mix(p.faint, p.charge, 0.18f))
        s.arc(cx, cy, ro, 0f, span / 2, ow, mix(p.faint, p.regen, 0.18f))
        s.arc(cx, cy, ro, -span / 2, span / 2, ow, mix(p.faint, p.engine, 0.22f))
        val charge = (-f.power / MAX_KW).coerceIn(0.0, 1.0).toFloat() * span
        if (charge > 1f) s.arc(cx, cy, ro, 142f, charge, ow, p.charge)
        val eco = (f.demandKw / ECO_KW).coerceIn(0f, 1f) * span / 2
        if (eco > 0.7f) s.arc(cx, cy, ro, 38f - eco, eco, ow, p.regen)
        val pow = ((f.demandKw - ECO_KW) / (FULL_KW - ECO_KW)).coerceIn(0f, 1f) * span / 2
        if (pow > 0.7f) s.arc(cx, cy, ro, -pow, pow, ow, p.engine)

        // Un reflet circule sur la jauge active, dans le sens de l'énergie
        if (!m.still) {
            val run = (m.time * 0.9f) % 1f
            if (charge > 6f) s.arc(cx, cy, ro, 142f + run * (charge - 5f), 5f, ow, 0xFFFFFFFF.toInt().alpha(0.7f * sin(run * PI).toFloat()))
            val filled = eco + (if (pow > 0) pow else 0f)
            if (filled > 6f) s.arc(cx, cy, ro, 38f - run * (filled - 5f) - 5f, 5f, ow, 0xFFFFFFFF.toInt().alpha(0.7f * sin(run * PI).toFloat()))
        }
        // Onde de choc au départ
        if (f.launch == LaunchPhase.RUNNING && m.phaseTime < 1.1f && !m.still) for (k in 0..2) {
            val t = (m.phaseTime - k * 0.14f) / 0.8f
            if (t in 0f..1f) s.arc(cx, cy, r * (0.4f + 1.5f * ease(t)), 0f, 360f, r * 0.05f * (1 - t) + 1f, p.regen.alpha(0.8f * (1 - t)))
        }
        if (armed) { staging(s, f, cx, cy, r, color, pulse); return }

        // Vitesse et mode
        s.text(f.state.speed?.let { "${f.speed.roundToInt()}" } ?: "--", cx, cy + r * 0.19f, r * 0.64f, p.ink, Align.CENTER, true)
        val go = f.launch == LaunchPhase.RUNNING && m.phaseTime < 0.9f
        s.text(if (go) "GO !" else "km/h", cx, cy + r * if (go) 0.395f else 0.36f, r * if (go) 0.19f else 0.125f, if (go) p.regen else p.dim, Align.CENTER, go)
        val pw = r * 0.82f; val ph = r * 0.2f; val py = cy + r * 0.46f
        s.box(cx - pw / 2, py, pw, ph, ph / 2, color.alpha(0.20f))
        val label = if (f.launch == LaunchPhase.RUNNING) "%.1f s".format(java.util.Locale.FRANCE, f.launchElapsed) else zone.label
        s.text(label, cx, py + ph * 0.72f, r * 0.14f, if (zone == DriveZone.READY) p.ink else color, Align.CENTER, true)
        if (f.state.mode == DriveMode.EV || (f.state.mode == DriveMode.REGEN && f.state.rpm == 0.0))
            s.text("EV", cx, cy - r * 0.39f, r * 0.15f, p.regen, Align.CENTER, true)
        else s.text(f.state.rpm?.let { "${(f.rpm / 10).roundToInt() * 10} tr/min" } ?: "-- tr/min", cx, cy - r * 0.40f, r * 0.115f, p.dim)
    }

    private fun cold(f: CockpitFrame) = (f.state.coolant ?: 90.0) < 60
    private fun launchColor(f: CockpitFrame) =
        if (f.launchHeld >= TOO_LONG) p.alarm else if (cold(f)) p.warn else if (f.launchHeld >= READY_AFTER) p.regen else p.engine

    private fun resultText(r: LaunchResult): String {
        fun t(v: Double) = "%.1f s".format(java.util.Locale.FRANCE, v)
        return listOfNotNull(r.to100?.let { "0 à 100 en ${t(it)}" }, r.to50?.let { "0 à 50 en ${t(it)}" }, "%.2f G".format(java.util.Locale.FRANCE, r.gMax)).joinToString("   ·   ")
    }

    /** Écran de départ, à la place de la vitesse : feux qui s'allument puis passent au vert. */
    private fun staging(s: Surface2D, f: CockpitFrame, cx: Float, cy: Float, r: Float, color: Int, pulse: Float) {
        val held = f.launchHeld
        val ready = held >= READY_AFTER; val tooLong = held >= TOO_LONG
        val pop = if (f.motion.still) 1f else 0.7f + 0.3f * ease(f.motion.phaseTime / 0.25f)
        s.text("${(f.rpm / 10).roundToInt() * 10} tr/min", cx, cy - r * 0.40f, r * 0.13f, p.ink, Align.CENTER, true)
        s.text("LAUNCH", cx, cy + r * 0.02f, r * 0.3f * pop, p.ink, Align.CENTER, true)
        s.text("CONTROL", cx, cy + r * 0.19f, r * 0.18f * pop, color, Align.CENTER, true)
        val lit = ((held / READY_AFTER) * 5).toInt().coerceIn(0, 5)
        for (i in 0 until 5) {
            val d = r * 0.12f; val x = cx + (i - 2) * r * 0.19f; val y = cy + r * 0.35f
            if (i < lit) s.glow(x, y, d * (1.3f + 0.4f * pulse), color.alpha(0.55f))
            s.box(x - d / 2, y - d / 2, d, d, d / 2, if (i < lit) color else p.faint)
        }
        val pw = r * 1.02f; val ph = r * 0.2f; val py = cy + r * 0.49f
        s.box(cx - pw / 2, py, pw, ph, ph / 2, if (ready) color.alpha(0.65f + 0.35f * pulse) else color.alpha(0.2f))
        s.text(if (tooLong) "TROP LONG" else if (cold(f)) "MOTEUR FROID" else if (ready) "PRÊT" else "ATTENDS", cx, py + ph * 0.72f, r * 0.14f, if (ready) 0xFF000000.toInt() else color, Align.CENTER, true)
    }

    /** Traits de vitesse derrière le cadran : ils convergent pendant l'attente et fusent au départ. */
    private fun streaks(s: Surface2D, f: CockpitFrame, cx: Float, cy: Float, r: Float) {
        val m = f.motion
        if (m.still || (f.launch != LaunchPhase.ARMED && f.launch != LaunchPhase.RUNNING)) return
        val armed = f.launch == LaunchPhase.ARMED
        val color = if (armed) launchColor(f) else p.regen
        val fade = (m.phaseTime / 0.4f).coerceIn(0f, 1f)
        val rate = if (armed) 0.55f else 0.9f + f.speed / 70f
        val far = s.width * 0.56f
        for (i in 0 until 46) {
            val a = i * 137.508f % 360f // angle d'or : répartition régulière sans motif visible
            val t = (m.time * rate * (0.7f + 0.6f * ((i * 73 % 100) / 100f)) + (i * 37 % 100) / 100f) % 1f
            val d = if (armed) 1 - t else t
            val r1 = r * 1.2f + (far - r * 1.2f) * d * d
            val len = r * (if (armed) 0.12f else 0.2f + f.speed / 160f) * (0.4f + d)
            ray(s, cx, cy, a, r1, r1 + len, r * 0.012f * (0.6f + d), color.alpha(0.36f * fade * sin(t * PI).toFloat()))
        }
    }

    private fun ease(t: Float): Float { val x = 1 - t.coerceIn(0f, 1f); return 1 - x * x * x }

    /** La bille montre la force ressentie : vers l'avant au freinage, vers l'extérieur en virage. Cercles à 0,25 et 0,5 G. */
    private fun gMeter(s: Surface2D, u: Float, f: CockpitFrame, x: Float, y: Float, r: Float) {
        s.arc(x, y, r, 0f, 360f, 2 * u, p.faint)
        s.arc(x, y, r / 2, 0f, 360f, 1.5f * u, p.faint)
        s.line(x - r, y, x + r, y, 1.5f * u, p.faint)
        s.line(x, y - r, x, y + r, 1.5f * u, p.faint)
        val g = f.g
        if (g != null) {
            val k = r / 0.5f / maxOf(1.0, g.total / 0.5).toFloat()
            val bx = x - (g.lat * k).toFloat(); val by = y - (-g.long * k).toFloat()
            val c = if (g.total >= 0.4) p.alarm else if (g.total >= 0.25) p.warn else p.ink
            s.line(x, y, bx, by, 3 * u, c.alpha(0.5f))
            s.box(bx - 8 * u, by - 8 * u, 16 * u, 16 * u, 8 * u, c)
        }
        s.text(g?.let { "%.2f G".format(java.util.Locale.FRANCE, it.total) } ?: "Calibrage", x, y + r + 27 * u, 23 * u, if (g == null) p.dim else p.ink, Align.CENTER, true)
        s.text("max %.2f".format(java.util.Locale.FRANCE, f.gPeak), x, y + r + 44 * u, 14 * u, p.dim)
    }

    /** Barre verticale façon télémétrie de jeu de course. Pour le frein : bleu = électrique, rouge = plaquettes. */
    private fun pedal(s: Surface2D, u: Float, x: Float, w: Float, label: String, value: Float?, pads: Float?, threshold: Double?) {
        val top = 262 * u; val h = 108 * u; val bottom = top + h; val radius = 5 * u
        s.box(x, top, w, h, radius, p.faint)
        val total = (value ?: 0f) + (pads ?: 0f)
        val full = (h * (total / 100f).coerceIn(0f, 1f))
        val base = if (pads == null) p.regen else p.charge
        if (full > 1f) s.box(x, bottom - full, w, full, min(radius, full / 2), if ((pads ?: 0f) > 0.5f) p.alarm else base)
        val blue = h * ((value ?: 0f) / 100f).coerceIn(0f, 1f)
        if ((pads ?: 0f) > 0.5f && blue > 1f) s.box(x, bottom - blue, w, blue, min(radius, blue / 2), base)
        if (threshold != null) {
            val y = bottom - h * (threshold / 100).coerceIn(0.0, 1.0).toFloat()
            s.line(x - 4 * u, y, x + w + 4 * u, y, 2 * u, p.ink)
        }
        val padsOn = (pads ?: 0f) > 2.3f
        s.text(if (value == null) "--" else "${total.roundToInt()}", x + w / 2, top - 7 * u, 22 * u, if (value == null) p.dim else p.ink, Align.CENTER, true)
        val name = if (pads == null || total < 1f) label else if (padsOn) "DISQUES" else "ÉLEC."
        s.text(name, x + w / 2, bottom + 17 * u, 13 * u, if (name == label) p.dim else if (padsOn) p.alarm else p.charge, Align.CENTER, name != label)
    }

    /** Petit volant qui tourne comme le vrai. */
    private fun wheel(s: Surface2D, u: Float, x: Float, y: Float, r: Float, angle: Float?) {
        val c = if (angle == null) p.faint else p.ink
        s.arc(x, y, r, 0f, 360f, 5 * u, c)
        val a = angle ?: 0f
        for (spoke in floatArrayOf(0f, 180f, 90f)) ray(s, x, y, spoke + a, r * 0.25f, r * 0.95f, 5 * u, c)
        s.arc(x, y, r * 0.18f, 0f, 360f, r * 0.2f, c)
        s.arc(x, y, r, a - 98f, 16f, 6 * u, if (angle == null) p.faint else p.engine) // repère du haut
        s.text(angle?.let { "${abs(it).roundToInt()}°" } ?: "--", x, y + r + 27 * u, 22 * u, if (angle == null) p.dim else p.ink, Align.CENTER, true)
        s.text("VOLANT", x, 387 * u, 13 * u, p.dim)
    }

    private fun readout(s: Surface2D, u: Float, x: Float, y: Float, w: Float, label: String, value: Double?, unit: String, lo: Double, hi: Double, color: Int, boot: Float, cells: Int = -1) {
        s.text(label, x, y - 43 * u, 15 * u, p.dim, Align.LEFT)
        val alerting = color == p.alarm || color == p.warn
        s.text("${value?.roundToInt() ?: "--"} $unit", x, y, 44 * u, if (value == null) p.dim else if (alerting) color else p.ink, Align.LEFT, true)
        if (cells >= 0) { bars(s, u, x, y + 11 * u, w, cells, boot); return }
        val by = y + 12 * u; val bh = 6 * u
        s.box(x, by, w, bh, bh / 2, p.faint)
        if (value != null) {
            val frac = ((value - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat()
            if (frac > 0.03f) s.box(x, by, w * frac * boot, bh, bh / 2, color)
        }
    }

    private fun polar(cx: Float, cy: Float, deg: Float, r: Float): Pair<Float, Float> {
        val a = deg * PI / 180
        return (cx + r * cos(a)).toFloat() to (cy + r * sin(a)).toFloat()
    }

    private fun ray(s: Surface2D, cx: Float, cy: Float, deg: Float, r1: Float, r2: Float, w: Float, c: Int) {
        val (x1, y1) = polar(cx, cy, deg, r1); val (x2, y2) = polar(cx, cy, deg, r2)
        s.line(x1, y1, x2, y2, w, c)
    }
}
