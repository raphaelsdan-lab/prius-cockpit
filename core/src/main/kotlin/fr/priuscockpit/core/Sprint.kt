package fr.priuscockpit.core

/**
 * Chrono automatique entre deux vitesses. [from] = 0 : départ arrêté.
 * L'instant de passage est interpolé entre deux mesures, car la voiture n'est lue que quelques fois par seconde.
 */
class SprintTimer(val from: Double, val to: Double) {
    var best: Double? = null; private set
    var last: Double? = null; private set
    private var start: Double? = null
    private var prevT = 0.0
    private var prevV: Double? = null
    private var top = 0.0

    fun add(timeMs: Long, speed: Double?) {
        val t = timeMs / 1000.0
        val p = prevV
        if (speed == null || (p != null && t - prevT > 2)) { start = null; prevV = speed; prevT = t; return }
        if (p != null) {
            if (p <= from && speed > from) { start = cross(from, p, speed, t); top = speed }
            top = maxOf(top, speed)
            val s = start
            if (s != null) {
                if (speed <= from || speed < top - 5) start = null // l'accélération est abandonnée
                else if (speed >= to) {
                    val d = cross(to, p, speed, t) - s
                    last = d; best = minOf(best ?: d, d); start = null
                }
            }
        }
        prevV = speed; prevT = t
    }

    private fun cross(v: Double, v0: Double, v1: Double, t: Double) = prevT + (t - prevT) * ((v - v0) / (v1 - v0)).coerceIn(0.0, 1.0)
}
