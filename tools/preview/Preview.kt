import fr.priuscockpit.core.*
import java.awt.*
import java.awt.geom.*
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Outil hors application : dessine le compteur en PNG avec le même moteur que l'app. */
class Awt(private val g: Graphics2D, override val width: Float, override val height: Float, fonts: File) : Surface2D {
    private val medium = Font.createFont(Font.TRUETYPE_FONT, File(fonts, "saira_medium.ttf"))
    private val bold = Font.createFont(Font.TRUETYPE_FONT, File(fonts, "saira_bold.ttf"))
    private fun c(i: Int) { g.color = Color(i, true) }
    override fun arc(cx: Float, cy: Float, r: Float, start: Float, sweep: Float, stroke: Float, color: Int, round: Boolean) {
        c(color); g.stroke = BasicStroke(stroke, if (round) BasicStroke.CAP_ROUND else BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
        g.draw(Arc2D.Float(cx - r, cy - r, 2 * r, 2 * r, -start, -sweep, Arc2D.OPEN))
    }
    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, stroke: Float, color: Int) {
        c(color); g.stroke = BasicStroke(stroke, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND); g.draw(Line2D.Float(x1, y1, x2, y2))
    }
    override fun box(x: Float, y: Float, w: Float, h: Float, radius: Float, color: Int) { c(color); g.fill(RoundRectangle2D.Float(x, y, w, h, 2 * radius, 2 * radius)) }
    override fun glow(cx: Float, cy: Float, r: Float, color: Int) {
        g.paint = RadialGradientPaint(cx, cy, r, floatArrayOf(0f, 1f), arrayOf(Color(color, true), Color(color and 0xFFFFFF, true)))
        g.fill(Ellipse2D.Float(cx - r, cy - r, 2 * r, 2 * r))
    }
    override fun text(s: String, x: Float, y: Float, size: Float, color: Int, align: Align, bold: Boolean) {
        c(color); g.font = (if (bold) this.bold else medium).deriveFont(size)
        val w = g.fontMetrics.getStringBounds(s, g).width.toFloat()
        g.drawString(s, when (align) { Align.LEFT -> x; Align.CENTER -> x - w / 2; Align.RIGHT -> x - w }, y)
    }
}

fun main(a: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val fonts = File(a[0]); val out = File(a[1]).apply { mkdirs() }
    val sim = PriusSimulator(); val zones = ZoneTracker(); val blend = BrakeBlend(); val trip = TripRecorder(); val states = mutableListOf<CockpitFrame>()
    for (i in 0..4000) {
        if (i == 2600) sim.overheat = true
        val s = sim.step(0.1, i * 100L); trip.add(s); blend.add(s)
        states += CockpitFrame(s, s.rpm!!.toFloat(), s.speed!!.toFloat(), s.hvPower!!.toFloat(), zones.update(s), zones.totalKw.toFloat(), sim.g, 0.31,
            s.accel!!.toFloat(), (s.brakeRegen!! / 5.12).toFloat(), (s.brakePads!! / 5.12).toFloat(), blend.threshold, s.steering!!.toFloat(), "14:32",
            if (s.hvTempMax!! >= 45) "Batterie hybride : ${s.hvTempMax!!.toInt()} °C" else null, badge = "DÉMO")
    }
    fun save(name: String, w: Int, h: Int, draw: (Surface2D) -> Unit) {
        val im = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); val g = im.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        draw(Awt(g, w.toFloat(), h.toFloat(), fonts)); ImageIO.write(im, "png", File(out, "$name.png"))
    }
    val day = CockpitRenderer(Palette.DAY)
    val ev = states.last { it.zone == DriveZone.ECO && it.state.rpm == 0.0 && it.speed > 25 && it.alert == null }
    val eng = states.filter { it.alert == null && it.state.timeMs > 90_000 }.maxBy { it.rpm }
    val regen = states.last { it.zone == DriveZone.CHARGE && it.speed in 25f..70f && it.alert == null }
    val hot = states.last { it.alert != null && it.speed > 40 }
    save("cockpit-eco", 1852, 842) { day.landscape(it, ev) }
    save("cockpit-power", 1852, 842) { day.landscape(it, eng) }
    save("cockpit-charge", 1852, 842) { day.landscape(it, regen) }
    save("cockpit-alerte", 1852, 842) { day.landscape(it, hot) }
    save("cockpit-freins", 1852, 842) { day.landscape(it, states.filter { f -> f.state.padsActive && f.speed > 25 && f.alert == null }.maxBy { f -> f.brakePads }) }
    save("cockpit-nuit", 1852, 842) { CockpitRenderer(Palette.NIGHT).landscape(it, eng) }
    // Launch control, image par image
    val clock = MotionClock(); val launch = LaunchTracker(); val demo = PriusSimulator(); val z = ZoneTracker()
    for (i in 0..300) { demo.step(0.1, i * 100L) }
    demo.startLaunch()
    val shots = mapOf(3.6 to "launch-attente", 5.3 to "launch-pret", 6.0 to "launch-depart", 11.0 to "launch-course", 17.3 to "launch-resultat")
    for (i in 1..1100) {
        val time = i / 60.0
        val s = demo.step(1 / 60.0, 30_000 + (i * 1000L / 60)); val zone = z.update(s); launch.update(s, demo.g.total)
        blend.add(s); val m = clock.step(1 / 60.0, day.zoneColor(zone), launch.phase, true)
        val name = shots.entries.firstOrNull { kotlin.math.abs(it.key - time) < 0.008 }?.value ?: continue
        val f = CockpitFrame(s, s.rpm!!.toFloat(), s.speed!!.toFloat(), s.hvPower!!.toFloat(), zone, z.totalKw.toFloat(), demo.g, launch.gMax,
            s.accel!!.toFloat(), (s.brakeRegen!! / 5.12).toFloat(), (s.brakePads!! / 5.12).toFloat(), blend.threshold, s.steering!!.toFloat(), "14:32", null, launch.phase, launch.held, launch.elapsed, launch.result, m, "DÉMO")
        save(name, 1852, 842) { day.landscape(it, f) }
    }
    for ((n, b) in listOf("allumage-1" to 0.25f, "allumage-2" to 0.6f)) save(n, 1852, 842) { day.landscape(it, eng.copy(motion = Motion(1f, b))) }
    save("cadran", 800, 800) { day.square(it, eng) }
}
