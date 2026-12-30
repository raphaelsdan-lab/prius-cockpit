package fr.priuscockpit.core

enum class LaunchPhase { IDLE, ARMED, RUNNING, DONE }

data class LaunchResult(val to50: Double?, val to100: Double?, val gMax: Double, val holdRpm: Int)

/**
 * Reconnaît un départ « frein + accélérateur » : voiture à l'arrêt et moteur maintenu bien au-dessus du ralenti.
 * Si les deux pédales sont lisibles, elles suffisent. Sinon la détection se fait sur le régime et la vitesse.
 * L'app observe et chronomètre seulement : elle ne commande rien dans la voiture.
 */
class LaunchTracker(var minRpm: Double = 1800.0) {
    var phase = LaunchPhase.IDLE; private set
    /** Heure de début de la phase en cours. */
    var sinceMs = 0L; private set
    var holdRpm = 0.0; private set
    var to50: Double? = null; private set
    var to100: Double? = null; private set
    var gMax = 0.0; private set

    private var now = 0L
    private var highSince: Long? = null
    private var lowSince: Long? = null
    private var startMs = 0L
    private var prevMs = 0L
    private var prevV = 0.0
    private var top = 0.0

    /** Secondes depuis le départ, pendant la phase RUNNING. */
    val elapsed: Double get() = if (phase == LaunchPhase.RUNNING) (now - startMs) / 1000.0 else 0.0
    /** Secondes de maintien frein + accélérateur, pendant la phase ARMED. */
    val held: Double get() = if (phase == LaunchPhase.ARMED) (now - sinceMs) / 1000.0 else 0.0
    val result: LaunchResult? get() = if (phase == LaunchPhase.DONE) LaunchResult(to50, to100, gMax, holdRpm.toInt()) else null

    fun update(s: VehicleState, g: Double): LaunchPhase {
        now = s.timeMs
        val v = s.speed; val rpm = s.rpm
        val pedals = (s.accel ?: 0.0) >= 25 && (s.brakePercent ?: 0.0) >= 5
        if (v == null || rpm == null) { if (phase != LaunchPhase.DONE) go(LaunchPhase.IDLE); highSince = null; prevV = 0.0; prevMs = now; return phase }
        when (phase) {
            LaunchPhase.IDLE -> {
                highSince = if (v == 0.0 && (rpm >= minRpm || pedals)) highSince ?: now else null
                highSince?.let { if (now - it >= 300) { go(LaunchPhase.ARMED); holdRpm = rpm; lowSince = null } }
            }
            LaunchPhase.ARMED -> when {
                v > 0 -> {
                    startMs = prevMs; top = v; to50 = null; to100 = null; gMax = g
                    go(LaunchPhase.RUNNING)
                    cross(v)
                }
                rpm < minRpm - 300 && !pedals -> {
                    // Le régime peut fléchir un instant au lâcher du frein : on attend avant d'annuler.
                    val low = lowSince ?: now.also { lowSince = it }
                    if (now - low > 1_200) go(LaunchPhase.IDLE)
                }
                else -> { lowSince = null; holdRpm = maxOf(holdRpm, rpm) }
            }
            LaunchPhase.RUNNING -> {
                top = maxOf(top, v); gMax = maxOf(gMax, g)
                cross(v)
                if (to100 != null) go(LaunchPhase.DONE)
                else if (v == 0.0 || v < top - 5 || elapsed > 30) go(if (to50 != null) LaunchPhase.DONE else LaunchPhase.IDLE)
            }
            LaunchPhase.DONE -> if (now - sinceMs > 8_000) go(LaunchPhase.IDLE)
        }
        prevV = v; prevMs = now
        return phase
    }

    private fun cross(v: Double) {
        fun at(target: Double) = if (prevV < target && v >= target)
            (prevMs + (now - prevMs) * (target - prevV) / (v - prevV) - startMs) / 1000 else null
        if (to50 == null) to50 = at(50.0)
        if (to100 == null) to100 = at(100.0)
    }

    private fun go(p: LaunchPhase) { if (p != phase) { phase = p; sinceMs = now; highSince = null } }
}
