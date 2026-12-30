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
    val tripKm: Double = 0.0,
    val evShare: Double? = null,
    val usualTrim: Double? = null,
    val alert: String? = null,
    val demo: Boolean = false,
)

data class Palette(
    val ink: Int, val dim: Int, val faint: Int,
    val ev: Int, val engine: Int, val regen: Int, val warn: Int, val alarm: Int,
) {
    companion object {
        val DAY = Palette(0xFFF4F8FB.toInt(), 0xFF9DB0BD.toInt(), 0xFF22303A.toInt(), 0xFF19D3F5.toInt(), 0xFFFF7A1A.toInt(), 0xFF35E07B.toInt(), 0xFFFFC233.toInt(), 0xFFFF3B47.toInt())
        /** Nuit : même lecture, luminosité réduite. */
        val NIGHT = Palette(0xFFB9C2C8.toInt(), 0xFF6F7F8A.toInt(), 0xFF172128.toInt(), 0xFF128FA6.toInt(), 0xFFB8550F.toInt(), 0xFF249A55.toInt(), 0xFFB98A20.toInt(), 0xFFD0323C.toInt())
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
        private const val MAX_KW = 21f
    }

    fun modeColor(m: DriveMode) = when (m) {
        DriveMode.EV -> p.ev; DriveMode.ENGINE -> p.engine; DriveMode.REGEN -> p.regen; DriveMode.STOP -> p.dim
    }

    /** Cockpit complet, format paysage. */
    fun landscape(s: Surface2D, f: CockpitFrame) {
        val h = s.height; val w = s.width; val u = h / 420f
        val r = min(h * 0.44f, w * 0.215f); val cx = w / 2; val cy = h * 0.525f
        gauge(s, f, cx, cy, r)

        val st = f.state
        val colW = cx - r * 1.34f - 28 * u
        val left = 28 * u; val right = w - left
        val rows = FloatArray(4) { (98f + 88f * it) * u }
        readout(s, u, left, rows[0], colW, false, "CHARGE HT", st.soc, "%", 0, 40.0, 80.0, p.ev)
        readout(s, u, left, rows[1], colW, false, "TEMP. BATTERIE HT", st.hvTempMax, "°C", 0, 10.0, 55.0, heat(st.hvTempMax, 40.0, 45.0))
        readout(s, u, left, rows[2], colW, false, "PUISSANCE HT", f.power.toDouble().takeIf { st.hvPower != null }, "kW", 0, 0.0, 21.0, if (f.power < 0) p.regen else p.engine, true)
        readout(s, u, left, rows[3], colW, false, "VENTILATEUR HT", st.fanLevel?.toDouble(), "/ 6", 0, 0.0, 6.0, p.ev)
        val trim = if (st.ltft != null) st.ltft + (st.stft ?: 0.0) else null
        val trimColor = when (trim?.let { FuelTrimMonitor.level(it, f.usualTrim) }) { AlertLevel.RED -> p.alarm; AlertLevel.ORANGE -> p.warn; else -> p.regen }
        readout(s, u, right, rows[0], colW, true, "EAU MOTEUR", st.coolant, "°C", 0, 20.0, 110.0, if ((st.coolant ?: 90.0) < 60) p.ev else heat(st.coolant, 98.0, 104.0))
        readout(s, u, right, rows[1], colW, true, "AIR ADMISSION", st.intake, "°C", 0, -10.0, 60.0, p.ev)
        readout(s, u, right, rows[2], colW, true, "CIRCUIT 12 V", st.volts12, "V", 1, 11.0, 15.0, if ((st.volts12 ?: 14.0) < 12.0) p.alarm else p.regen)
        readout(s, u, right, rows[3], colW, true, "CORRECTION E85", trim, "%", 0, 0.0, 35.0, trimColor, true)

        if (f.alert != null) {
            val bw = min(w * 0.6f, 430 * u)
            s.box(cx - bw / 2, 3 * u, bw, 31 * u, 15.5f * u, p.alarm)
            s.text(f.alert, cx, 24.5f * u, 17 * u, 0xFFFFFFFF.toInt(), Align.CENTER, true)
        }
        if (f.demo) s.text("DÉMO", left, 32 * u, 15 * u, p.warn, Align.LEFT, true)
    }

    /** Cadran seul, centré dans un carré. */
    fun square(s: Surface2D, f: CockpitFrame) =
        gauge(s, f, s.width / 2, s.height * 0.53f, min(s.width, s.height) * 0.395f)

    private fun heat(v: Double?, warn: Double, alarm: Double) = when {
        v == null -> p.dim; v >= alarm -> p.alarm; v >= warn -> p.warn; else -> p.regen
    }

    private fun gauge(s: Surface2D, f: CockpitFrame, cx: Float, cy: Float, r: Float) {
        val mode = f.state.mode; val color = modeColor(mode)
        val over = f.rpm >= RED_FROM
        s.glow(cx, cy, r * 1.25f, (if (over) p.alarm else color).alpha(0.22f))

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
            val hot = if (over) p.alarm else p.engine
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

        // Arcs extérieurs : puissance HT à gauche (haut = décharge, bas = recharge), charge batterie à droite
        val ro = r * 1.12f; val ow = r * 0.045f
        s.arc(cx, cy, ro, 146f, 68f, ow, p.faint)
        val ps = 34f * (f.power / MAX_KW).coerceIn(-1f, 1f)
        if (abs(ps) > 0.3f) s.arc(cx, cy, ro, if (ps < 0) 180f + ps else 180f, abs(ps), ow, if (ps < 0) p.regen else p.engine)
        ray(s, cx, cy, 180f, ro + ow * 0.9f, ro - ow * 0.9f, r * 0.012f, p.ink)
        s.arc(cx, cy, ro, -34f, 68f, ow, p.faint)
        f.state.soc?.let {
            val q = 68f * ((it - 40) / 40).coerceIn(0.0, 1.0).toFloat()
            s.arc(cx, cy, ro, 34f - q, q, ow, if (it < 45) p.warn else p.ev)
        }

        // Vitesse et mode
        s.text(f.state.speed?.let { "${f.speed.roundToInt()}" } ?: "--", cx, cy + r * 0.19f, r * 0.64f, p.ink, Align.CENTER, true)
        s.text("km/h", cx, cy + r * 0.36f, r * 0.125f, p.dim)
        val pw = r * 0.82f; val ph = r * 0.2f; val py = cy + r * 0.46f
        s.box(cx - pw / 2, py, pw, ph, ph / 2, color.alpha(0.20f))
        s.text(mode.label, cx, py + ph * 0.72f, r * 0.14f, if (mode == DriveMode.STOP) p.ink else color, Align.CENTER, true)
        s.text(f.state.rpm?.let { "${(f.rpm / 10).roundToInt() * 10} tr/min" } ?: "-- tr/min", cx, cy - r * 0.40f, r * 0.115f, p.dim)
        val trip = "%.1f km".format(java.util.Locale.FRANCE, f.tripKm) + (f.evShare?.let { "  ·  ${it.roundToInt()} % EV" } ?: "")
        s.text(trip, cx, cy + r * 0.84f, r * 0.115f, p.dim)
    }

    private fun readout(
        s: Surface2D, u: Float, x: Float, y: Float, w: Float, rightAligned: Boolean, label: String, value: Double?,
        unit: String, decimals: Int, lo: Double, hi: Double, color: Int, signed: Boolean = false,
    ) {
        val al = if (rightAligned) Align.RIGHT else Align.LEFT
        s.text(label, x, y - 34 * u, 13 * u, p.dim, al)
        val number = value?.let {
            val t = "%.${decimals}f".format(java.util.Locale.FRANCE, abs(it))
            val zero = t.all { c -> c == '0' || c == ',' }
            (if (zero) "" else if (it < 0) "\u2212" else if (signed) "+" else "") + t
        } ?: "--"
        s.text("$number $unit", x, y, 33 * u, if (value == null) p.dim else if (color == p.alarm || color == p.warn) color else p.ink, al, true)
        val by = y + 9 * u; val bh = 4 * u
        s.box(if (rightAligned) x - w else x, by, w, bh, bh / 2, p.faint)
        if (value != null) {
            val frac = (((if (lo == 0.0) abs(value) else value) - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat()
            if (frac > 0.01f) s.box(if (rightAligned) x - w * frac else x, by, w * frac, bh, bh / 2, color)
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
