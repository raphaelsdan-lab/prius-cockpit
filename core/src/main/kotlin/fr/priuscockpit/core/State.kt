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
    /** Débit d'air du moteur, en g/s. */
    val maf: Double? = null,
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

/** Zone de conduite affichée au conducteur, dans l'esprit des hybrides Toyota récentes. */
enum class DriveZone(val label: String) { READY("PRÊT"), CHARGE("CHARGE"), ECO("ÉCO"), POWER("POWER") }

/**
 * Déduit la zone de la puissance demandée. La puissance du moteur est estimée (charge x régime), pas mesurée.
 * Deux seuils différents à l'entrée et à la sortie de POWER évitent que l'affichage clignote.
 */
class ZoneTracker(private val enterKw: Double = 20.0, private val leaveKw: Double = 15.0) {
    private var power = false
    /** Puissance totale demandée (moteur estimé + batterie), en kW. */
    var totalKw = 0.0; private set

    fun update(s: VehicleState): DriveZone {
        val engineKw = (s.load ?: 0.0) / 100 * (s.rpm ?: 0.0) / 5000 * 57
        totalKw = engineKw + maxOf(s.hvPower ?: 0.0, 0.0)
        power = totalKw >= if (power) leaveKw else enterKw
        return when {
            s.mode == DriveMode.REGEN -> DriveZone.CHARGE
            (s.speed ?: 0.0) <= 0.0 -> DriveZone.READY
            power -> DriveZone.POWER
            else -> DriveZone.ECO
        }
    }
}

/** Lissage exponentiel indépendant du nombre d'images par seconde, pour une aiguille fluide entre deux mesures. */
class Smoother(private val tauSeconds: Double) {
    var value = 0.0
        private set

    private var started = false

    fun step(target: Double, dtSeconds: Double): Double {
        // Première mesure : on s'y place directement au lieu de partir de zéro.
        if (!started) { started = true; value = target; return value }
        value += (target - value) * (1 - exp(-dtSeconds.coerceIn(0.0, 0.25) / tauSeconds))
        return value
    }
}
