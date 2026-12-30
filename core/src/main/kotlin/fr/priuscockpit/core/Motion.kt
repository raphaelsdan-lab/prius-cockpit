package fr.priuscockpit.core

import kotlin.math.exp
import kotlin.math.roundToInt

/** Valeurs d'animation d'une image du compteur. */
data class Motion(
    /** Horloge en secondes, pour les effets qui tournent en boucle. */
    val time: Float = 0f,
    /** Allumage du compteur : 0 au démarrage, 1 une fois terminé. */
    val boot: Float = 1f,
    /** Couleur d'ambiance, fondue d'une zone à l'autre. Null : couleur de la zone sans transition. */
    val accent: Int? = null,
    /** Secondes depuis le dernier changement de phase du launch control. */
    val phaseTime: Float = 99f,
    val still: Boolean = false,
)

/** Fait avancer les animations à chaque image de l'écran. Avec [enabled] à faux, tout s'affiche directement. */
class MotionClock {
    private var time = 0f
    private var boot = 0f
    private var phase = LaunchPhase.IDLE
    private var phaseTime = 99f
    private var rgb: FloatArray? = null

    fun step(dt: Double, target: Int, launch: LaunchPhase, enabled: Boolean): Motion {
        val d = dt.toFloat().coerceIn(0f, 0.1f)
        time = (time + d) % 3600f
        boot = (boot + d / BOOT_SECONDS).coerceAtMost(1f)
        if (launch != phase) { phase = launch; phaseTime = 0f } else phaseTime += d
        val goal = floatArrayOf((target shr 16 and 255).toFloat(), (target shr 8 and 255).toFloat(), (target and 255).toFloat())
        val c = rgb ?: goal.copyOf().also { rgb = it }
        val k = (1 - exp(-d / 0.18f))
        for (i in 0..2) c[i] += (goal[i] - c[i]) * k
        if (!enabled) return Motion(phaseTime = phaseTime, still = true)
        return Motion(time, boot, (0xFF shl 24) or (c[0].roundToInt() shl 16) or (c[1].roundToInt() shl 8) or c[2].roundToInt(), phaseTime)
    }

    private companion object { const val BOOT_SECONDS = 1.6f }
}
