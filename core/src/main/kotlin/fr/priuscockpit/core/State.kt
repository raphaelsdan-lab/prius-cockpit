package fr.priuscockpit.core

import kotlin.math.exp

enum class DriveMode(val label: String) { STOP("PRÊT"), EV("EV"), ENGINE("THERMIQUE"), REGEN("RÉGÉN") }

/** Instantané de la voiture. Une valeur nulle signifie « capteur absent ou pas encore lu ». */
data class VehicleState(
    val timeMs: Long,
    val rpm: Double? = null,
    val speed: Double? = null,
    val coolant: Double? = null,
    val intake: Double? = null,
    val load: Double? = null,
    val stft: Double? = null,
    val ltft: Double? = null,
    val loop: LoopStatus = LoopStatus.UNKNOWN,
    val volts12: Double? = null,
    val soc: Double? = null,
    /** Puissance batterie HT en kW : positive en décharge, négative en recharge. */
    val hvPower: Double? = null,
    val hvTemps: List<Double> = emptyList(),
    val blocks: List<Double> = emptyList(),
    val fanLevel: Int? = null,
) {
    val mode: DriveMode
        get() = when {
            (hvPower ?: 0.0) < -1.5 && (speed ?: 0.0) > 3 && (load ?: 0.0) < 15 -> DriveMode.REGEN
            (rpm ?: 0.0) > 0 -> DriveMode.ENGINE
            (speed ?: 0.0) > 0 -> DriveMode.EV
            else -> DriveMode.STOP
        }
    val hvTempMax: Double? get() = hvTemps.maxOrNull()
    val blockDelta: Double? get() = if (blocks.size < 2) null else blocks.max() - blocks.min()
}

/** Lissage exponentiel indépendant du nombre d'images par seconde, pour une aiguille fluide entre deux mesures. */
class Smoother(private val tauSeconds: Double) {
    var value = 0.0
        private set

    fun step(target: Double, dtSeconds: Double): Double {
        value += (target - value) * (1 - exp(-dtSeconds.coerceIn(0.0, 0.25) / tauSeconds))
        return value
    }
}
