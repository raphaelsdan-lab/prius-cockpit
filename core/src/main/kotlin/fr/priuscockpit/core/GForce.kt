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
 * La position de repos est apprise voiture arrêtée, ce qui corrige l'inclinaison du support.
 */
class GForceEstimator(private val samples: Int = 50, private val tauSeconds: Double = 0.15) {
    private var count = 0
    private val sum = DoubleArray(3)
    private var rest: DoubleArray? = null
    private lateinit var forward: DoubleArray
    private lateinit var right: DoubleArray
    private val longF = Smoother(tauSeconds)
    private val latF = Smoother(tauSeconds)

    val calibrated: Boolean get() = rest != null

    fun recalibrate() { rest = null; count = 0; sum.fill(0.0) }

    /** Null pendant l'apprentissage de la position de repos. */
    fun add(x: Double, y: Double, z: Double, dtSeconds: Double): GVector? {
        val r = rest
        if (r == null) {
            sum[0] += x; sum[1] += y; sum[2] += z
            if (++count >= samples) learn(DoubleArray(3) { sum[it] / count })
            return null
        }
        val a = doubleArrayOf(x - r[0], y - r[1], z - r[2])
        return GVector(longF.step(dot(a, forward) / G, dtSeconds), latF.step(dot(a, right) / G, dtSeconds))
    }

    private fun learn(gravity: DoubleArray) {
        val n = sqrt(dot(gravity, gravity))
        if (n < 5) { recalibrate(); return }
        val up = DoubleArray(3) { gravity[it] / n }
        // « Devant » = dos du téléphone s'il est debout, haut de l'écran s'il est à plat ; on retire la partie verticale.
        val ahead = doubleArrayOf(0.0, 1.0, -1.0)
        val k = dot(ahead, up)
        val f = DoubleArray(3) { ahead[it] - k * up[it] }
        val fn = sqrt(dot(f, f))
        if (fn < 0.1) { recalibrate(); return }
        forward = DoubleArray(3) { f[it] / fn }
        right = doubleArrayOf(
            forward[1] * up[2] - forward[2] * up[1],
            forward[2] * up[0] - forward[0] * up[2],
            forward[0] * up[1] - forward[1] * up[0],
        )
        rest = gravity
    }

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private companion object { const val G = 9.80665 }
}
