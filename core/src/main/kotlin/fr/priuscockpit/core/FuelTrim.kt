package fr.priuscockpit.core

import kotlin.math.abs

enum class AlertLevel { OK, ORANGE, RED }

/** Suivi de la correction de carburant pour un mélange E85 / SP95-E10. */
class FuelTrimMonitor(private val minCoolant: Double = 80.0, private val stableMs: Long = 8_000) {
    private val window = ArrayDeque<VehicleState>()

    fun add(s: VehicleState) {
        if (window.isNotEmpty() && s.timeMs <= window.last().timeMs) window.clear()
        window.addLast(s)
        while (window.size > 2 && s.timeMs - window[1].timeMs >= stableMs) window.removeFirst()
    }

    /** Conditions qui manquent encore pour un relevé fiable. Vide = le relevé peut être enregistré. */
    fun missing(): List<String> {
        val s = window.lastOrNull() ?: return listOf("En attente de données")
        val speeds = window.mapNotNull { it.speed }
        return buildList {
            if ((s.coolant ?: 0.0) < minCoolant) add("Moteur encore froid (${minCoolant.toInt()} °C nécessaires)")
            if (s.loop != LoopStatus.CLOSED) add("La sonde ne pilote pas le mélange en ce moment")
            if ((s.rpm ?: 0.0) <= 0) add("Le moteur thermique est à l'arrêt")
            if (s.timeMs - window.first().timeMs < stableMs || speeds.size < window.size ||
                (speeds.maxOrNull() ?: 0.0) - (speeds.minOrNull() ?: 0.0) > 6
            ) add("Garde une vitesse stable quelques secondes")
            if (s.ltft == null || s.stft == null) add("Correction de carburant non lue")
        }
    }

    companion object {
        /** [usual] : correction habituelle de la voiture, ou null si trop peu de relevés. */
        fun level(total: Double, usual: Double?): AlertLevel = when {
            total >= 30 || (usual != null && total >= usual + 10) -> AlertLevel.RED
            total >= 27 || (usual != null && total >= usual + 5) -> AlertLevel.ORANGE
            total <= -15 -> AlertLevel.ORANGE
            else -> AlertLevel.OK
        }

        /** Valeur habituelle : médiane des relevés, à partir de trois. */
        fun usual(readings: List<Double>): Double? {
            if (readings.size < 3) return null
            val r = readings.sorted(); val m = r.size / 2
            return if (r.size % 2 == 1) r[m] else (r[m - 1] + r[m]) / 2
        }

        /**
         * Surplus de carburant théorique (%) par rapport au SP95 (5 % d'éthanol).
         * [e85Share] : part d'E85 dans le réservoir (0..1) ; [e85Ethanol] : teneur en éthanol de l'E85 (0,65 à 0,85).
         */
        fun expectedExtraFuel(e85Share: Double, e85Ethanol: Double, otherEthanol: Double = 0.10): Double {
            val e = e85Share * e85Ethanol + (1 - e85Share) * otherEthanol
            return (airPerLitre(0.05) / airPerLitre(e) - 1) * 100
        }

        /**
         * Consommation instantanée en L/100 km, estimée à partir du débit d'air. Null sous 5 km/h.
         * Hypothèse : mélange stœchiométrique ; [e85Share] corrige la teneur en éthanol.
         */
        fun litresPer100(maf: Double?, rpm: Double?, speed: Double?, e85Share: Double, e85Ethanol: Double = 0.75): Double? {
            if (speed == null || speed < 5) return null
            if (rpm == 0.0) return 0.0
            if (maf == null) return null
            val litresPerHour = maf * 3.6 / airPerLitre(e85Share * e85Ethanol + (1 - e85Share) * 0.10)
            return litresPerHour / speed * 100
        }

        /** Masse d'air (kg) brûlée par litre : densité x rapport air/carburant de chaque composant. */
        private fun airPerLitre(ethanol: Double) = ethanol * 0.789 * 9.0 + (1 - ethanol) * 0.745 * 14.7
    }
}

/** Évite de répéter une alerte : une seule annonce par franchissement, puis silence pendant [quietMs]. */
class AlertGate(private val quietMs: Long = 120_000) {
    private val lastSpoken = mutableMapOf<String, Long>()
    private val active = mutableSetOf<String>()

    fun shouldAnnounce(id: String, isActive: Boolean, nowMs: Long): Boolean {
        if (!isActive) { active -= id; return false }
        val isNew = active.add(id)
        val last = lastSpoken[id]
        if (isNew && (last == null || abs(nowMs - last) >= quietMs)) { lastSpoken[id] = nowMs; return true }
        return false
    }
}
