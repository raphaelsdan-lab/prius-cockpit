package fr.priuscockpit.core

/**
 * Lit la voiture en continu, à plusieurs cadences : conduite à chaque tour, le reste intercalé une demande à la fois.
 * Un capteur muet n'arrête jamais la lecture : il est mis de côté puis réessayé plus tard.
 */
class LiveReader(
    private val link: ElmLink, private val clock: () -> Long, private val invertCurrent: Boolean = false, private val withSteering: Boolean = true,
    /** Reçoit chaque réponse brute, pour le journal de conduite. */
    private val onRaw: (String, List<Int>) -> Unit = { _, _ -> },
) {
    private class Task(val every: Long, val run: suspend () -> Boolean) { var next = 0L; var fails = 0 }
    private class Timed(val value: Double, val at: Long)

    private val std = mutableMapOf<StdPid, Timed>()
    private val ext = mutableMapOf<String, Timed>()
    private val profile = ProfileLoader.prius2().groupBy { it.header to it.request }
    private var atrv: Timed? = null
    private var batch = true
    private var batchMisses = 0
    private var fast = listOf<StdPid>()
    private var tasks = listOf<Task>()
    private var core = listOf<Task>()
    private var round = 0
    private val split = PowerSplit()
    /** Demandes pour lesquelles on sait combien de trames attendre, et essais ratés. */
    private val frames = mutableMapOf<String, Int>()
    private val misses = mutableMapOf<String, Int>()
    private var angle: Timed? = null
    var supported: Set<Int> = emptySet(); private set

    /** Demande à la voiture quels capteurs standards existent, pour ne pas perdre de temps sur les absents. */
    suspend fun prepare() {
        val found = mutableSetOf<Int>()
        for (base in listOf("00", "20", "40")) {
            if (base != "00" && base.toInt(16) !in found) break
            val r = link.read("7E0", "01$base") as? ElmReply.Data ?: break
            r.messages.forEach { found += StdPid.supported(it.data) }
        }
        supported = found
        fun keep(vararg p: StdPid) = p.filter { found.isEmpty() || it.pid in found }
        fast = keep(StdPid.RPM, StdPid.SPEED, StdPid.LOAD, StdPid.MAF)
        val medium = keep(StdPid.STFT1, StdPid.LTFT1, StdPid.FUEL_STATUS, StdPid.THROTTLE, StdPid.TIMING)
        val slow = keep(StdPid.COOLANT, StdPid.INTAKE, StdPid.MODULE_VOLTAGE, StdPid.AMBIENT)
        // Un seul calculateur (7E2) donne régime, vitesse, frein et accélérateur : on y reste le plus possible,
        // car changer de calculateur coûte une commande de plus à chaque fois.
        core = listOf(Task(0) { extended("7E2", "21C3") }, Task(0) { extended("7E2", "21C4") })
        tasks = listOf(
            Task(1_000) { standard(fast) },
            Task(1_800) { extended("7E3", "21CE") },
            Task(2_500) { standard(medium) },
            Task(6_000) { standard(slow) },
            Task(8_000) { extended("7E3", "21CF") },
            Task(45_000) { extended("7E3", "21D0") },
            Task(15_000) { voltage() },
        )
    }

    /** Pendant un départ chronométré : ne lit que la conduite, pour chronométrer plus finement. */
    var turbo = false

    private val wheel = Task(0) { steering() }
    private val bars = ChargeBars()
    /** Code brut du nombre de crans que la voiture envoie à son écran. Null tant qu'il n'a pas été lu. */
    var screenCode: Int? = null; private set
    private var screenAt = -60_000L

    /** Ce message ne passe que toutes les 0,6 s : on ne l'écoute qu'à l'arrêt, pour ne pas figer le compteur en roulant. */
    private suspend fun screen() {
        screenAt = clock()
        val m = link.listen("529", 750).lastOrNull { it.size >= 4 } ?: return
        onRaw("529", m)
        screenCode = m[3] and 7
    }

    /** Un tour de lecture : la conduite, puis au plus une autre demande, la plus en retard. */
    suspend fun cycle(): VehicleState {
        core.forEach { attempt(it) }
        if (ext["mg2_rpm"].let { it == null || clock() - it.at > 1_500 }) standard(fast) // repli si le calculateur hybride se tait
        // Volant : souvent en manœuvre, où il bouge beaucoup, moins souvent sur route.
        if (withSteering && !turbo && wheel.next <= clock()) {
            attempt(wheel)
            if (wheel.fails < 3) wheel.next = clock() + if ((value("mg2_rpm", 1_500) ?: 0.0).let { kotlin.math.abs(it) } < 900) 120 else 500
        }
        if (!turbo && value("mg2_rpm", 1_500)?.let { kotlin.math.abs(it) < 15 } == true && clock() - screenAt > 20_000) screen()
        if (!turbo && ++round % 2 == 0) {
            val now = clock()
            tasks.filter { it.next <= now }.minByOrNull { it.next }?.let { attempt(it) }
        }
        return snapshot()
    }

    private suspend fun attempt(t: Task) {
        if (t.next > clock()) return
        t.fails = if (t.run()) 0 else t.fails + 1
        t.next = clock() + if (t.fails >= 3) 30_000 else t.every
    }

    private suspend fun standard(pids: List<StdPid>): Boolean {
        if (pids.isEmpty()) return true
        if (batch) {
            val got = ask(pids)
            if (got.keys.containsAll(pids)) { batchMisses = 0; return true }
            // Certains calculateurs refusent les demandes groupées : on repasse alors une par une.
            if (++batchMisses >= 3) batch = false
            return got.isNotEmpty()
        }
        return pids.count { ask(listOf(it)).isNotEmpty() } > 0
    }

    private suspend fun ask(pids: List<StdPid>): Map<StdPid, Double> {
        val r = link.read("7E0", "01" + pids.joinToString("") { "%02X".format(it.pid) }) as? ElmReply.Data ?: return emptyMap()
        val at = clock()
        return r.messages.fold(emptyMap<StdPid, Double>()) { a, m -> a + StdPid.decodeMode01(m.data) }
            .also { got ->
                got.forEach { (k, v) -> std[k] = Timed(v, at) }
                r.messages.forEach { onRaw("01", it.data) }
                val v = got[StdPid.SPEED]; val m = value("mg2_rpm", 400)
                if (v != null && m != null) split.calibrateSpeed(v, m)
            }
    }

    /** Le capteur d'angle diffuse un nombre signé sur 12 bits, 1,5 degré par pas, positif vers la gauche. */
    private suspend fun steering(): Boolean {
        val d = link.listen("025", 30).lastOrNull { it.size >= 2 } ?: return false
        angle = Timed(steeringAngle(d[0], d[1]), clock())
        return true
    }

    private suspend fun extended(ecu: String, request: String): Boolean {
        // Annoncer le nombre de trames évite à l'adaptateur d'attendre une suite qui ne viendra pas.
        val count = frames[request]?.takeIf { (misses[request] ?: 0) < 2 }
        val r = link.read(ecu, if (count != null) request + "%X".format(count) else request) as? ElmReply.Data
        if (r == null) { if (count != null) misses[request] = (misses[request] ?: 0) + 1; return false }
        val at = clock(); var any = false
        for (m in r.messages) {
            onRaw(request, m.data)
            if (request !in frames) (if (m.data.size <= 7) 1 else 1 + (m.data.size - 6 + 6) / 7).let { if (it <= 15) frames[request] = it }
            for (pid in profile[ecu to request].orEmpty()) pid.decode(m)?.let { ext[pid.id] = Timed(it, at); any = true }
        }
        if (request == "21CE") calibrateBattery()
        return any
    }

    private fun value(id: String, ms: Long) = ext[id]?.takeIf { clock() - it.at <= ms }?.value
    private fun motorsKw(): Double? {
        val a = value("mg1_rpm", 1_500) ?: return null; val b = value("mg1_nm", 1_500) ?: return null
        val c = value("mg2_rpm", 1_500) ?: return null; val d = value("mg2_nm", 1_500) ?: return null
        return split.motorsKw(a, b, c, d)
    }
    private fun measuredKw(): Double? {
        val amps = value("hv_current", 6_000) ?: return null
        val volts = (1..14).map { value("hv_block_%02d".format(it), 6_000) ?: return null }.sum()
        return (if (invertCurrent) -amps else amps) * volts / 1000
    }
    private fun calibrateBattery() { split.calibrateBattery(measuredKw() ?: return, motorsKw() ?: return) }

    private suspend fun voltage(): Boolean {
        val t = (link.read("7E0", "ATRV") as? ElmReply.Text)?.text ?: return false
        val v = Regex("(\\d+[.,]\\d+)").find(t)?.value?.replace(',', '.')?.toDoubleOrNull() ?: return false
        atrv = Timed(v, clock())
        return true
    }

    private fun snapshot(): VehicleState {
        val now = clock()
        fun Timed?.fresh(ms: Long) = this?.takeIf { now - it.at <= ms }?.value
        fun s(p: StdPid, ms: Long) = std[p].fresh(ms)
        fun e(id: String, ms: Long) = ext[id].fresh(ms)
        val blocks = (1..14).mapNotNull { e("hv_block_%02d".format(it), 8_000) }.takeIf { it.size == 14 }.orEmpty()
        val regen = e("regen_nm", 2_500); val master = e("master_nm", 2_500)
        val mg1 = e("mg1_rpm", 1_500); val mg2 = e("mg2_rpm", 1_500); val mg1Nm = e("mg1_nm", 1_500)
        val rpm = if (mg1 != null && mg2 != null) split.engineRpm(mg1, mg2) else s(StdPid.RPM, 3_000)
        return VehicleState(
            timeMs = now,
            rpm = rpm, speed = mg2?.let(split::speed) ?: s(StdPid.SPEED, 3_000),
            engineKw = if (mg1Nm != null && rpm != null) split.engineKw(mg1Nm, rpm) else null,
            load = s(StdPid.LOAD, 4_000), maf = if (rpm == 0.0) 0.0 else s(StdPid.MAF, 4_000),
            coolant = s(StdPid.COOLANT, 30_000), intake = s(StdPid.INTAKE, 30_000),
            stft = s(StdPid.STFT1, 10_000), ltft = s(StdPid.LTFT1, 10_000),
            loop = s(StdPid.FUEL_STATUS, 10_000)?.let { LoopStatus.of(it.toInt()) } ?: LoopStatus.UNKNOWN,
            volts12 = s(StdPid.MODULE_VOLTAGE, 30_000) ?: atrv.fresh(40_000),
            soc = e("hv_soc", 10_000),
            hvPower = motorsKw()?.takeIf { measuredKw() != null }?.let(split::batteryKw) ?: measuredKw(),
            resistances = (1..14).mapNotNull { e("hv_res_%02d".format(it), 120_000) }.takeIf { it.size == 14 }.orEmpty(),
            hvTemps = (1..3).mapNotNull { e("hv_tb$it", 40_000) },
            blocks = blocks,
            chargeBars = e("hv_soc", 10_000)?.let(bars::update),
            fanLevel = e("hv_fan_level", 40_000)?.toInt(),
            accel = e("accelerator", 2_500),
            brakeRegen = regen,
            brakePads = if (regen != null && master != null) (-master - regen).coerceAtLeast(0.0) else null,
            steering = angle.fresh(2_500),
            driveTemps = listOf("motor1", "motor2", "inverter1", "inverter2").mapNotNull { e(it, 5_000) }.takeIf { it.size == 4 }.orEmpty(),
        )
    }

    companion object {
        fun steeringAngle(a: Int, b: Int): Double {
            val raw = ((a and 0x0F) shl 8) or b
            return -(if (raw >= 0x800) raw - 0x1000 else raw) * 1.5
        }
    }
}
