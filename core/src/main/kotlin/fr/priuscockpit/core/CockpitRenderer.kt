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
    val alert: String? = null,
    val demo: Boolean = false,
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
        const val KW_TO_HP = 1.35962
    }

    fun zoneColor(z: DriveZone) = when (z) {
        DriveZone.CHARGE -> p.charge; DriveZone.ECO -> p.regen; DriveZone.POWER -> p.engine; DriveZone.READY -> p.dim
    }

    /** Cockpit plein écran : l'essentiel seulement. Le reste est dans les pages en portrait. */
    fun landscape(s: Surface2D, f: CockpitFrame) {
        val h = s.height; val w = s.width; val u = h / 420f
        val r = min(h * 0.475f, w * 0.225f); val cx = w / 2; val cy = h * 0.565f
        gauge(s, f, cx, cy, r)

        val st = f.state
        val left = 30 * u; val right = w - left
        val colW = min(cx - r * 1.16f - left, 210 * u)
        val top = 178 * u; val bottom = 312 * u
        readout(s, u, left, top, colW, false, "TEMP. MOTEUR", st.coolant, "°C", 20.0, 110.0, if ((st.coolant ?: 90.0) < 60) p.ev else heat(st.coolant, 98.0, 104.0))
        readout(s, u, left, bottom, colW, false, "TEMP. BATTERIE", st.hvTempMax, "°C", 10.0, 55.0, heat(st.hvTempMax, 40.0, 45.0))
        readout(s, u, right, top, colW, true, "CHARGE BATTERIE", st.soc, "%", 40.0, 80.0, if ((st.soc ?: 60.0) < 45) p.warn else p.charge)
        val hp = if (st.hvPower == null) null else f.power * KW_TO_HP
        readout(s, u, right, bottom, colW, true, if (f.power < -1) "RECHARGE" else "PUISSANCE ÉLEC.", hp?.let { abs(it) }, "ch", 0.0, MAX_KW * KW_TO_HP, if (f.power < 0) p.charge else p.engine)

        if (f.alert != null) {
            val bw = min(w * 0.6f, 430 * u)
            s.box(cx - bw / 2, 3 * u, bw, 31 * u, 15.5f * u, p.alarm)
            s.text(f.alert, cx, 24.5f * u, 17 * u, 0xFFFFFFFF.toInt(), Align.CENTER, true)
        }
        if (f.demo) s.text("DÉMO", left, 32 * u, 15 * u, p.warn, Align.LEFT, true)
    }

    /** Cadran seul, centré dans un carré. */
    fun square(s: Surface2D, f: CockpitFrame) =
        gauge(s, f, s.width / 2, s.height * 0.56f, min(s.width, s.height) * 0.46f)

    private fun heat(v: Double?, warn: Double, alarm: Double) = when {
        v == null -> p.dim; v >= alarm -> p.alarm; v >= warn -> p.warn; else -> p.regen
    }

    private fun gauge(s: Surface2D, f: CockpitFrame, cx: Float, cy: Float, r: Float) {
        val zone = f.zone; val color = zoneColor(zone)
        val over = f.rpm >= RED_FROM
        s.glow(cx, cy, r * 1.02f, (if (over) p.alarm else color).alpha(0.22f))

        // Piste, zone rouge et graduations
        val band = r * 0.115f; val rb = r * 0.93f
        s.arc(cx, cy, rb, START, SWEEP, band, p.faint)
        val redStart = START + SWEEP * RED_FROM / MAX_RPM
        s.arc(cx, cy, rb, redStart, START + SWEEP - redStart, band, p.alarm.alpha(0.45f))
        for (i in 0..50) {
            val a = START + SWEEP * i / 50f; val major = i % 10 == 0
            val c = if (i >= 45) p.alarm else if (major) p.ink else p.dim.alpha(0.55f)
            val r1 = r * 0.845f; val r2 = r * if (major) 0.775f else if (i % 5 == 0) 0.795f else 0.815f
            ray(s, cx, cy, a, r1, r2, r * if (major) 0.018f else 0.008f, c)
            if (major) { val (x, y) = polar(cx, cy, a, r * 0.68f); s.text("${i / 10}", x, y + r * 0.04f, r * 0.115f, c, Align.CENTER, true) }
        }

        // Progression : dégradé par segments, halo et pointe
        val end = SWEEP * (f.rpm / MAX_RPM).coerceIn(0f, 1f)
        if (end > 0.5f) {
            val hot = if (over) p.alarm else color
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

        // Vitesse et mode
        s.text(f.state.speed?.let { "${f.speed.roundToInt()}" } ?: "--", cx, cy + r * 0.19f, r * 0.64f, p.ink, Align.CENTER, true)
        s.text("km/h", cx, cy + r * 0.36f, r * 0.125f, p.dim)
        val pw = r * 0.82f; val ph = r * 0.2f; val py = cy + r * 0.46f
        s.box(cx - pw / 2, py, pw, ph, ph / 2, color.alpha(0.20f))
        s.text(zone.label, cx, py + ph * 0.72f, r * 0.14f, if (zone == DriveZone.READY) p.ink else color, Align.CENTER, true)
        if (f.state.mode == DriveMode.EV || (f.state.mode == DriveMode.REGEN && f.state.rpm == 0.0))
            s.text("EV", cx, cy - r * 0.39f, r * 0.15f, p.regen, Align.CENTER, true)
        else s.text(f.state.rpm?.let { "${(f.rpm / 10).roundToInt() * 10} tr/min" } ?: "-- tr/min", cx, cy - r * 0.40f, r * 0.115f, p.dim)
    }

    private fun readout(
        s: Surface2D, u: Float, x: Float, y: Float, w: Float, rightAligned: Boolean, label: String, value: Double?,
        unit: String, lo: Double, hi: Double, color: Int,
    ) {
        val al = if (rightAligned) Align.RIGHT else Align.LEFT
        s.text(label, x, y - 50 * u, 16 * u, p.dim, al)
        val alerting = color == p.alarm || color == p.warn
        s.text("${value?.roundToInt() ?: "--"} $unit", x, y, 50 * u, if (value == null) p.dim else if (alerting) color else p.ink, al, true)
        val by = y + 13 * u; val bh = 5 * u
        s.box(if (rightAligned) x - w else x, by, w, bh, bh / 2, p.faint)
        if (value != null) {
            val frac = ((value - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat()
            if (frac > 0.02f) s.box(if (rightAligned) x - w * frac else x, by, w * frac, bh, bh / 2, color)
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
