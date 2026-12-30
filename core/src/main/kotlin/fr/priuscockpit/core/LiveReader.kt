package fr.priuscockpit.core

/**
 * Lit la voiture en continu, à plusieurs cadences : conduite à chaque tour, le reste intercalé une demande à la fois.
 * Un capteur muet n'arrête jamais la lecture : il est mis de côté puis réessayé plus tard.
 */
class LiveReader(private val link: ElmLink, private val clock: () -> Long, private val invertCurrent: Boolean = false) {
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
        tasks = listOf(
            Task(700) { extended("21CE") },
            Task(1_500) { standard(medium) },
            Task(4_000) { standard(slow) },
            Task(5_000) { extended("21CF") },
            Task(10_000) { voltage() },
        )
    }

    /** Pendant un départ chronométré : ne lit que la conduite, pour chronométrer plus finement. */
    var turbo = false

    /** Un tour de lecture : la conduite, puis la demande la plus en retard. */
    suspend fun cycle(): VehicleState {
        standard(fast)
        if (turbo) return snapshot()
        val now = clock()
        tasks.filter { it.next <= now }.minByOrNull { it.next }?.let { t ->
            val ok = t.run()
            t.fails = if (ok) 0 else t.fails + 1
            t.next = clock() + if (t.fails >= 3) 30_000 else t.every
        }
        return snapshot()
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
            .also { it.forEach { (k, v) -> std[k] = Timed(v, at) } }
    }

    private suspend fun extended(request: String): Boolean {
        val r = link.read("7E3", request) as? ElmReply.Data ?: return false
        val at = clock(); var any = false
        for (pid in profile["7E3" to request].orEmpty()) for (m in r.messages) pid.decode(m)?.let { ext[pid.id] = Timed(it, at); any = true }
        return any
    }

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
        val amps = e("hv_current", 5_000)?.let { if (invertCurrent) -it else it }
        return VehicleState(
            timeMs = now,
            rpm = s(StdPid.RPM, 3_000), speed = s(StdPid.SPEED, 3_000), load = s(StdPid.LOAD, 3_000), maf = s(StdPid.MAF, 3_000),
            coolant = s(StdPid.COOLANT, 30_000), intake = s(StdPid.INTAKE, 30_000),
            stft = s(StdPid.STFT1, 10_000), ltft = s(StdPid.LTFT1, 10_000),
            loop = s(StdPid.FUEL_STATUS, 10_000)?.let { LoopStatus.of(it.toInt()) } ?: LoopStatus.UNKNOWN,
            volts12 = s(StdPid.MODULE_VOLTAGE, 30_000) ?: atrv.fresh(40_000),
            soc = e("hv_soc", 10_000),
            hvPower = if (amps != null && blocks.isNotEmpty()) amps * blocks.sum() / 1000 else null,
            hvTemps = (1..3).mapNotNull { e("hv_tb$it", 40_000) },
            blocks = blocks,
            fanLevel = e("hv_fan_level", 40_000)?.toInt(),
        )
    }
}
