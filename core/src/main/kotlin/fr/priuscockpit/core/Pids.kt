package fr.priuscockpit.core

/** PID standard SAE J1979 (mode 01). Les octets sont ceux qui suivent « 41 xx ». */
enum class StdPid(val pid: Int, val bytes: Int, val label: String, val unit: String, val decode: (List<Int>) -> Double) {
    FUEL_STATUS(0x03, 2, "Boucle carburant", "", { it[0].toDouble() }),
    LOAD(0x04, 1, "Charge moteur", "%", { it[0] * 100.0 / 255 }),
    COOLANT(0x05, 1, "Liquide de refroidissement", "°C", { it[0] - 40.0 }),
    STFT1(0x06, 1, "Correction rapide (STFT)", "%", { it[0] * 100.0 / 128 - 100 }),
    LTFT1(0x07, 1, "Correction lente (LTFT)", "%", { it[0] * 100.0 / 128 - 100 }),
    RPM(0x0C, 2, "Régime moteur", "tr/min", { (it[0] * 256 + it[1]) / 4.0 }),
    SPEED(0x0D, 1, "Vitesse", "km/h", { it[0].toDouble() }),
    TIMING(0x0E, 1, "Avance à l'allumage", "°", { it[0] / 2.0 - 64 }),
    INTAKE(0x0F, 1, "Air d'admission", "°C", { it[0] - 40.0 }),
    MAF(0x10, 2, "Débit d'air", "g/s", { (it[0] * 256 + it[1]) / 100.0 }),
    THROTTLE(0x11, 1, "Papillon", "%", { it[0] * 100.0 / 255 }),
    RUN_TIME(0x1F, 2, "Temps depuis démarrage", "s", { (it[0] * 256 + it[1]).toDouble() }),
    BARO(0x33, 1, "Pression atmosphérique", "kPa", { it[0].toDouble() }),
    MODULE_VOLTAGE(0x42, 2, "Tension calculateur", "V", { (it[0] * 256 + it[1]) / 1000.0 }),
    AMBIENT(0x46, 1, "Température extérieure", "°C", { it[0] - 40.0 });

    companion object {
        private val byPid = entries.associateBy { it.pid }

        /** Décode « 41 0C 1A F8 0D 32 … », y compris plusieurs PID regroupés. Un PID inconnu arrête la lecture. */
        fun decodeMode01(data: List<Int>): Map<StdPid, Double> {
            if (data.firstOrNull() != 0x41) return emptyMap()
            val out = linkedMapOf<StdPid, Double>()
            var i = 1
            while (i < data.size) {
                val p = byPid[data[i]] ?: break
                if (i + 1 + p.bytes > data.size) break
                out[p] = p.decode(data.subList(i + 1, i + 1 + p.bytes))
                i += 1 + p.bytes
            }
            return out
        }

        /** Décode la réponse « 41 00 + 4 octets » : liste des PID gérés par la voiture. */
        fun supported(data: List<Int>): Set<Int> {
            if (data.size < 6 || data[0] != 0x41 || data[1] % 0x20 != 0) return emptySet()
            return (0 until 32).filter { bit -> data[2 + bit / 8] and (0x80 shr (bit % 8)) != 0 }
                .map { data[1] + it + 1 }.toSet()
        }
    }
}

enum class LoopStatus(val label: String) {
    OPEN_COLD("Boucle ouverte (moteur froid)"),
    CLOSED("Boucle fermée"),
    OPEN_LOAD("Boucle ouverte (forte charge ou décélération)"),
    OPEN_FAULT("Boucle ouverte (défaut)"),
    CLOSED_FAULT("Boucle fermée (défaut de sonde)"),
    UNKNOWN("Inconnu");

    companion object {
        fun of(value: Int) = when (value) {
            1 -> OPEN_COLD; 2 -> CLOSED; 4 -> OPEN_LOAD; 8 -> OPEN_FAULT; 16 -> CLOSED_FAULT; else -> UNKNOWN
        }
    }
}
