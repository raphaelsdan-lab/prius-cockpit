package fr.priuscockpit.core

import kotlin.math.abs

/**
 * Déduit la conduite des deux moteurs électriques de la Prius 2.
 * Le train épicycloïdal (soleil 30 dents = MG1, couronne 78 dents = MG2 et roues) relie les trois régimes :
 * une seule lecture du calculateur hybride donne donc le régime thermique, la vitesse et les puissances.
 */
class PowerSplit(private val split: Double = 30.0 / 108) {
    /** km/h par tr/min de MG2. Valeur de départ : pneus 185/65 R15, puis recalée sur la vitesse OBD. */
    var kmhPerRpm = 0.0283; private set
    private var batteryOffset = 0.0
    /** Vrai dès qu'une vraie mesure de la batterie a permis de caler l'estimation. */
    var calibrated = false; private set

    fun engineRpm(mg1: Double, mg2: Double): Double = (mg1 * split + mg2 * (1 - split)).let { if (it < 120) 0.0 else it }
    fun speed(mg2: Double): Double = (abs(mg2) * kmhPerRpm).let { if (it < 0.5) 0.0 else it }

    /** Couple moteur = réaction de MG1 / part du soleil. */
    fun engineKw(mg1Nm: Double, rpm: Double): Double = if (rpm <= 0) 0.0 else -mg1Nm / split * rpm / 9549

    /** Puissance électrique des deux moteurs, positive quand la batterie se vide. */
    fun motorsKw(mg1: Double, mg1Nm: Double, mg2: Double, mg2Nm: Double) = (mg1 * mg1Nm + mg2 * mg2Nm) / 9549

    /** Estimation rapide de la puissance batterie, recalée à chaque vraie mesure (pertes, climatisation, 12 V). */
    fun batteryKw(motors: Double) = motors + batteryOffset
    fun calibrateBattery(measured: Double, motors: Double) { calibrated = true; batteryOffset += (measured - motors).coerceIn(-6.0, 6.0).let { (it - batteryOffset) * 0.3 } }

    fun calibrateSpeed(obd: Double, mg2: Double) {
        if (obd < 30 || abs(mg2) < 500) return
        kmhPerRpm += ((obd + 0.5) / abs(mg2) - kmhPerRpm).coerceIn(-0.002, 0.002) * 0.05
        kmhPerRpm = kmhPerRpm.coerceIn(0.0250, 0.0315)
    }
}
