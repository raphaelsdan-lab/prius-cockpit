package fr.priuscockpit.core

import kotlin.math.hypot
import kotlin.math.sqrt

/** Accélération en G. [long] > 0 en accélérant, < 0 au freinage. [lat] > 0 vers la droite (virage à droite). */
data class GVector(val long: Double = 0.0, val lat: Double = 0.0) {
    val total: Double get() = hypot(long, lat)
}

/**
 * Calcule les G de la voiture avec l'accéléromètre du téléphone posé sur son support, écran vers le conducteur.
 * Entrée : axes de l'écran (x à droite, y en haut, z vers le conducteur), en m/s².
 * La position de repos est réapprise à chaque arrêt, dès que le téléphone ne bouge plus : on peut donc le poser,
 * le tourner ou l'incliner autrement sans rien toucher dans l'app.
 */
class GForceEstimator(private val samples: Int = 75, private val tauSeconds: Double = 0.15) {
    private val window = Array(samples) { DoubleArray(3) }
    private var filled = 0
    private var next = 0
    private var rest: DoubleArray? = null
    private lateinit var forward: DoubleArray
    private lateinit var right: DoubleArray
    private var longF = Smoother(tauSeconds)
    private var latF = Smoother(tauSeconds)
    private var offFor = 0.0

    val calibrated: Boolean get() = rest != null
    /** Vrai si la dernière mesure a appris une position nettement différente : le maximum affiché n'a plus de sens. */
    var moved = false; private set

    fun recalibrate() { rest = null; filled = 0; next = 0 }

    /** [stopped] : la voiture est à l'arrêt. Renvoie null tant que la position de repos n'est pas connue. */
    fun add(x: Double, y: Double, z: Double, dtSeconds: Double, stopped: Boolean): GVector? {
        moved = false
        if (stopped) {
            window[next][0] = x; window[next][1] = y; window[next][2] = z
            next = (next + 1) % samples
            if (filled < samples) filled++
            if (filled == samples && next % (samples / 3).coerceAtLeast(1) == 0) learnIfStill()
        } else { filled = 0; next = 0 }

        val r = rest ?: return null
        val a = doubleArrayOf(x - r[0], y - r[1], z - r[2])
        val g = GVector(longF.step(dot(a, forward) / G, dtSeconds), latF.step(dot(a, right) / G, dtSeconds))
        // À l'arrêt, un écart qui dure vient du téléphone qu'on a bougé, pas de la voiture.
        offFor = if (stopped && g.total > 0.12) offFor + dtSeconds else 0.0
        return if (offFor > 0.6) null else g
    }

    private fun learnIfStill() {
        val mean = DoubleArray(3) { k -> window.sumOf { it[k] } / samples }
        val spread = (0..2).maxOf { k -> sqrt(window.sumOf { (it[k] - mean[k]) * (it[k] - mean[k]) } / samples) }
        val norm = sqrt(dot(mean, mean))
        if (spread > 0.35 || norm !in 9.0..10.6) return
        val old = rest
        val changed = old == null || dot(old, mean) / (norm * sqrt(dot(old, old))) < 0.9962 // plus de 5 degrés
        val up = DoubleArray(3) { mean[it] / norm }
        // « Devant » = dos du téléphone s'il est debout, haut de l'écran s'il est à plat ; on retire la partie verticale.
        val ahead = doubleArrayOf(0.0, 1.0, -1.0)
        val k = dot(ahead, up)
        val f = DoubleArray(3) { ahead[it] - k * up[it] }
        val fn = sqrt(dot(f, f))
        if (fn < 0.1) return
        forward = DoubleArray(3) { f[it] / fn }
        right = doubleArrayOf(
            forward[1] * up[2] - forward[2] * up[1],
            forward[2] * up[0] - forward[0] * up[2],
            forward[0] * up[1] - forward[1] * up[0],
        )
        rest = mean
        if (changed) { moved = true; longF = Smoother(tauSeconds); latF = Smoother(tauSeconds); offFor = 0.0 }
    }

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private companion object { const val G = 9.80665 }
}
