package fr.priuscockpit.core

/** Min / moyenne / max d'un capteur. */
class RangeStat {
    var min: Double? = null; private set
    var max: Double? = null; private set
    private var sum = 0.0
    private var count = 0
    val avg: Double? get() = if (count == 0) null else sum / count

    fun add(v: Double?) {
        if (v == null) return
        min = minOf(min ?: v, v); max = maxOf(max ?: v, v); sum += v; count++
    }
}

data class TripSummary(
    val distanceKm: Double, val durationS: Double, val movingS: Double, val stoppedS: Double,
    /** Moyenne sans les arrêts. */
    val avgMovingKmh: Double?,
    /** Moyenne avec les arrêts. */
    val avgTotalKmh: Double?,
    val maxKmh: Double?,
    /** Plus petite vitesse relevée en roulant, arrêts exclus. */
    val minMovingKmh: Double?,
    val evKm: Double, val evS: Double, val engineStarts: Int, val idleS: Double,
    /** Temps sans donnée exploitable (coupure Bluetooth). Exclu des moyennes. */
    val gapS: Double,
    /** Énergie rendue à la batterie HT en freinant ou en ralentissant, et énergie qu'elle a fournie, en kWh. */
    val recoveredKwh: Double = 0.0,
    val suppliedKwh: Double = 0.0,
    /** Part de l'énergie de freinage récupérée sans user les plaquettes, en %. */
    val electricBraking: Double? = null,
) {
    val evShare: Double? get() = if (distanceKm < 0.01) null else evKm / distanceKm * 100
}

/**
 * Calcule les statistiques au fil de l'eau.
 * Un échantillon est « en mouvement » si sa vitesse dépasse strictement [movingAbove] km/h.
 */
class TripRecorder(private val movingAbove: Double = 2.0, private val maxGapMs: Long = 3_000) {
    private var last: VehicleState? = null
    private var distance = 0.0; private var evDistance = 0.0
    private var moving = 0.0; private var stopped = 0.0; private var ev = 0.0; private var idle = 0.0; private var gap = 0.0
    private var movingDistance = 0.0
    private var starts = 0
    private var regenWork = 0.0; private var padWork = 0.0
    private var recovered = 0.0; private var supplied = 0.0
    private var engineOn: Boolean? = null
    private var maxSpeed: Double? = null
    private var minSpeed: Double? = null

    val coolant = RangeStat(); val intake = RangeStat(); val hvTemp = RangeStat()
    val rpm = RangeStat(); val load = RangeStat(); val speed = RangeStat(); val soc = RangeStat(); val hvPower = RangeStat()
    val blockDelta = RangeStat()
    val ltft = RangeStat(); val stft = RangeStat(); val volts12 = RangeStat()

    fun add(s: VehicleState) {
        val prev = last
        if (prev != null && s.timeMs <= prev.timeMs) return
        coolant.add(s.coolant); intake.add(s.intake); hvTemp.add(s.hvTempMax)
        ltft.add(s.ltft); stft.add(s.stft); volts12.add(s.volts12)

        rpm.add(s.rpm); load.add(s.load); speed.add(s.speed); soc.add(s.soc); hvPower.add(s.hvPower); blockDelta.add(s.blockDelta)

        s.rpm?.let { rpm ->
            val on = rpm > 0
            if (on && engineOn == false) starts++
            engineOn = on
        }
        s.speed?.let { v ->
            maxSpeed = maxOf(maxSpeed ?: v, v)
            if (v > movingAbove) minSpeed = minOf(minSpeed ?: v, v)
        }
        last = s
        if (prev == null) return

        val dt = (s.timeMs - prev.timeMs) / 1000.0
        if (s.timeMs - prev.timeMs <= maxGapMs && s.hvPower != null) {
            // Seul le freinage compte comme récupération : une recharge par le moteur thermique n'en est pas une.
            if (s.mode == DriveMode.REGEN) recovered -= s.hvPower * dt / 3600
            else if (s.hvPower > 0) supplied += s.hvPower * dt / 3600
        }
        if (s.timeMs - prev.timeMs <= maxGapMs && s.brakeRegen != null && s.brakePads != null) {
            val turn = (s.speed ?: 0.0) * dt // proportionnel à la rotation des roues
            regenWork += s.brakeRegen * turn
            if (s.padsActive) padWork += s.brakePads * turn
        }
        val v0 = prev.speed; val v1 = s.speed
        if (v0 == null || v1 == null || s.timeMs - prev.timeMs > maxGapMs) { gap += dt; return }

        val km = (v0 + v1) / 2 * dt / 3600
        distance += km
        if (v1 > movingAbove) {
            moving += dt; movingDistance += km
            if (s.rpm == 0.0) { ev += dt; evDistance += km }
        } else {
            stopped += dt
            if ((s.rpm ?: 0.0) > 0) idle += dt
        }
    }

    fun summary(): TripSummary {
        val measured = moving + stopped
        return TripSummary(
            distance, measured + gap, moving, stopped,
            if (moving > 0) movingDistance / moving * 3600 else null,
            if (measured > 0) distance / measured * 3600 else null,
            maxSpeed, minSpeed, evDistance, ev, starts, idle, gap, recovered, supplied,
            if (regenWork + padWork > 0) regenWork / (regenWork + padWork) * 100 else null,
        )
    }
}
