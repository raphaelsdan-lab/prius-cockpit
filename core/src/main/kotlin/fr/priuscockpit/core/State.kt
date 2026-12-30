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
    /** Nombre de crans (1 à 8) de l'icône batterie, comme sur l'écran de la Prius. */
    val chargeBars: Int? = null,
    /** Débit d'air du moteur, en g/s. */
    val maf: Double? = null,
    /** Pédale d'accélérateur, 0 à 100 %. */
    val accel: Double? = null,
    /** Couple de freinage électrique (récupération) et couple des plaquettes, en Nm côté moteur électrique. */
    val brakeRegen: Double? = null,
    val brakePads: Double? = null,
    /** Angle du volant en degrés, positif vers la droite. */
    val steering: Double? = null,
    /** Puissance réelle du moteur thermique en kW, déduite du couple de MG1. */
    val engineKw: Double? = null,
    /** Résistance interne de chacun des 14 blocs, en milliohms. */
    val resistances: List<Double> = emptyList(),
    /** Températures : moteur électrique 1, 2, onduleur 1, 2. */
    val driveTemps: List<Double> = emptyList(),
) {
    val mode: DriveMode
        get() = when {
            (hvPower ?: 0.0) < -1.5 && (speed ?: 0.0) > 3 && (if (engineKw != null) engineKw < 2 else (load ?: 0.0) < 15) -> DriveMode.REGEN
            (rpm ?: 0.0) > 0 -> DriveMode.ENGINE
            (speed ?: 0.0) > 0 -> DriveMode.EV
            else -> DriveMode.STOP
        }
    /** Force de freinage demandée, en % du maximum que le capteur de la voiture sait mesurer. */
    val brakePercent: Double?
        get() = if (brakeRegen == null || brakePads == null) null else ((brakeRegen + brakePads) / BRAKE_FULL * 100).coerceAtMost(100.0)
    /** Vrai quand les plaquettes travaillent vraiment, au-delà du bruit du capteur (4 Nm par pas). */
    val padsActive: Boolean get() = (brakePads ?: 0.0) >= 12
    val hvTempMax: Double? get() = hvTemps.maxOrNull()
    val blockDelta: Double? get() = if (blocks.size < 2) null else blocks.max() - blocks.min()

    companion object {
        /** Butée du capteur, atteinte pied au plancher à l'arrêt (trajet du 30/12/2026). */
        const val BRAKE_FULL = 496.0
    }
}

/**
 * Limite du freinage électrique selon la vitesse. Au-delà, les disques complètent.
 * Constantes relevées sur la Prius 2005 du propriétaire : rien sous 8 km/h, puis 30 Nm de plus par km/h,
 * plafond de couple, et plafond de puissance à haute vitesse. Les plafonds montent si la voiture fait mieux.
 */
class RegenLimit(var maxNm: Double = 180.0, var maxKw: Double = 19.5) {
    private fun mg2Rpm(kmh: Double) = kmh / 0.0283

    /** Vrai si un plafond vient d'être relevé. */
    fun learn(s: VehicleState): Boolean {
        val nm = s.brakeRegen ?: return false; val v = s.speed ?: return false
        val kw = nm * mg2Rpm(v) / 9549
        val better = nm in maxNm + 1..220.0 || kw in maxKw + 0.3..26.0
        if (nm in maxNm..220.0) maxNm = nm
        if (kw in maxKw..26.0) maxKw = kw
        return better
    }

    fun nm(kmh: Double): Double =
        if (kmh <= 7.9) 0.0 else minOf(maxNm, 30 * (kmh - 7.9), maxKw * 9549 / mg2Rpm(kmh))
    /** Même limite, en % d'appui sur le frein. */
    fun percent(kmh: Double) = nm(kmh) / VehicleState.BRAKE_FULL * 100
}

/** Retrouve le vrai zéro du volant en ligne droite : la crémaillère et le capteur ont toujours un léger décalage. */
class SteeringCenter(var offset: Double = 4.5) {
    fun correct(raw: Double?, kmh: Double?): Double? {
        if (raw == null) return null
        if ((kmh ?: 0.0) > 28 && kotlin.math.abs(raw - offset) < 12) offset = (offset + (raw - offset) * 0.02).coerceIn(-15.0, 15.0)
        return raw - offset
    }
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
        val engine = s.engineKw ?: ((s.load ?: 0.0) / 100 * (s.rpm ?: 0.0) / 5000 * 57)
        totalKw = maxOf(engine, 0.0) + maxOf(s.hvPower ?: 0.0, 0.0)
        power = totalKw >= if (power) leaveKw else enterKw
        return when {
            s.mode == DriveMode.REGEN || (s.brakeRegen ?: 0.0) >= 12 && (s.speed ?: 0.0) > 3 -> DriveZone.CHARGE
            (s.speed ?: 0.0) <= 0.0 -> DriveZone.READY
            power -> DriveZone.POWER
            else -> DriveZone.ECO
        }
    }
}

/**
 * Convertit la charge réelle en crans de l'écran Toyota. L'échelle n'est pas régulière (le 6e cran est le plus large)
 * et le passage se fait à des charges différentes en montant et en descendant.
 * Seuils estimés d'après des relevés de propriétaires et de cette voiture : à confirmer avec le message 529.
 */
class ChargeBars {
    private var bars = 0

    fun update(soc: Double): Int {
        val up = STEPS.count { (mid, half) -> soc >= mid + half } + 1
        val down = STEPS.count { (mid, half) -> soc >= mid - half } + 1
        bars = if (bars == 0) STEPS.count { soc >= it.first } + 1 else bars.coerceIn(up, down)
        return bars
    }

    private companion object {
        /** Milieu et demi-écart du passage aux crans 2 à 8, en % de charge réelle. */
        val STEPS = listOf(42.0 to 0.5, 45.0 to 0.5, 50.0 to 0.5, 52.0 to 0.5, 55.0 to 1.0, 65.0 to 1.5, 74.0 to 1.5)
    }
}

/**
 * Mouvement continu entre des mesures espacées : va vers chaque nouvelle valeur à vitesse constante,
 * en y mettant le temps qui sépare deux mesures. Sert au volant, lu moins souvent que le reste.
 */
class Glide {
    var value = 0.0; private set
    private var target = 0.0
    private var speed = 0.0
    private var since = 0.0
    private var started = false

    fun step(goal: Double, dt: Double): Double {
        since += dt
        if (!started) { started = true; value = goal; target = goal; return value }
        if (goal != target) { target = goal; speed = kotlin.math.abs(goal - value) / since.coerceIn(0.12, 0.55); since = 0.0 }
        val step = speed * dt
        value = if (kotlin.math.abs(target - value) <= step) target else value + if (target > value) step else -step
        return value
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
