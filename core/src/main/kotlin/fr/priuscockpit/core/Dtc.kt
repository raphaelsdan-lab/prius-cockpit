package fr.priuscockpit.core

data class Readiness(val warningLight: Boolean, val codeCount: Int, val ready: List<String>, val notReady: List<String>)

/** Codes défaut OBD2 : décodage et explications en français. */
object Dtc {
    /** Modes 03, 07 et 0A : « 43 nombre AA BB … ». */
    fun decode(messages: List<EcuMessage>, mode: Int): List<String> = messages
        .filter { it.data.firstOrNull() == mode + 0x40 }
        .flatMap { m -> m.data.drop(2).chunked(2).filter { it.size == 2 && (it[0] != 0 || it[1] != 0) }.map { code(it[0], it[1]) } }
        .distinct()

    private fun code(a: Int, b: Int) = "PCBU"[a shr 6].toString() + (a shr 4 and 3) + "%X%02X".format(a and 15, b)

    fun describe(code: String): String = known[code] ?: when {
        code in blockCodes -> "Bloc ${blockCodes.indexOf(code) + 1} de la batterie hybride affaibli"
        code.startsWith("P030") -> "Ratés d'allumage"
        code.startsWith("U") -> "Problème de communication entre calculateurs"
        code.startsWith("C") -> "Défaut châssis (freins, direction, ABS)"
        code.startsWith("B") -> "Défaut carrosserie ou confort"
        code.startsWith("P0A") || code.startsWith("P3") -> "Défaut du système hybride"
        else -> "Code non décrit dans l'app"
    }

    /** Mode 01 PID 01, moteur essence. */
    fun readiness(data: List<Int>): Readiness? {
        if (data.size < 6 || data[0] != 0x41 || data[1] != 0x01) return null
        val (a, b, c, d) = data.subList(2, 6)
        val tests = listOf(
            Triple("Ratés d'allumage", b and 1 != 0, b and 0x10 != 0),
            Triple("Système de carburant", b and 2 != 0, b and 0x20 != 0),
            Triple("Composants", b and 4 != 0, b and 0x40 != 0),
            Triple("Catalyseur", c and 1 != 0, d and 1 != 0),
            Triple("Vapeurs d'essence", c and 4 != 0, d and 4 != 0),
            Triple("Sondes à oxygène", c and 0x20 != 0, d and 0x20 != 0),
            Triple("Chauffage des sondes", c and 0x40 != 0, d and 0x40 != 0),
            Triple("Recyclage des gaz (EGR)", c and 0x80 != 0, d and 0x80 != 0),
        ).filter { it.second }
        return Readiness(a and 0x80 != 0, a and 0x7F, tests.filterNot { it.third }.map { it.first }, tests.filter { it.third }.map { it.first })
    }

    private val blockCodes = (1..14).map { "P30%02d".format(it + 10) }
    private val known = mapOf(
        "P0100" to "Débitmètre d'air : signal anormal",
        "P0101" to "Débitmètre d'air : valeur incohérente",
        "P0102" to "Débitmètre d'air : signal trop faible",
        "P0103" to "Débitmètre d'air : signal trop fort",
        "P0110" to "Sonde de température d'air d'admission",
        "P0115" to "Sonde de température du moteur",
        "P0116" to "Température du moteur incohérente",
        "P0117" to "Sonde de température du moteur : signal trop faible",
        "P0118" to "Sonde de température du moteur : signal trop fort",
        "P0125" to "Le moteur met trop longtemps à chauffer pour réguler le mélange",
        "P0128" to "Le moteur n'atteint pas sa température : thermostat à vérifier",
        "P0130" to "Sonde à oxygène avant : circuit",
        "P0135" to "Sonde à oxygène avant : chauffage",
        "P0136" to "Sonde à oxygène arrière : circuit",
        "P0141" to "Sonde à oxygène arrière : chauffage",
        "P0171" to "Mélange trop pauvre : le calculateur n'arrive plus à compenser. Avec beaucoup d'E85, remets du SP95-E10",
        "P0172" to "Mélange trop riche",
        "P0300" to "Ratés d'allumage sur plusieurs cylindres",
        "P0301" to "Ratés d'allumage, cylindre 1",
        "P0302" to "Ratés d'allumage, cylindre 2",
        "P0303" to "Ratés d'allumage, cylindre 3",
        "P0304" to "Ratés d'allumage, cylindre 4",
        "P0325" to "Capteur de cliquetis",
        "P0335" to "Capteur de position vilebrequin",
        "P0340" to "Capteur de position d'arbre à cames",
        "P0420" to "Catalyseur : efficacité trop faible",
        "P0441" to "Circuit des vapeurs d'essence : débit incorrect",
        "P0442" to "Circuit des vapeurs d'essence : petite fuite",
        "P0446" to "Circuit des vapeurs d'essence : mise à l'air",
        "P0455" to "Circuit des vapeurs d'essence : grosse fuite",
        "P0456" to "Circuit des vapeurs d'essence : très petite fuite",
        "P0500" to "Capteur de vitesse du véhicule",
        "P0505" to "Régulation du ralenti",
        "P0560" to "Tension d'alimentation 12 V",
        "P0A0F" to "Le moteur thermique ne démarre pas",
        "P0A7F" to "Batterie hybride détériorée",
        "P0A80" to "Batterie hybride à remplacer ou à réparer",
        "P0A93" to "Refroidissement de l'onduleur : pompe ou liquide à vérifier rapidement",
        "P3000" to "Défaut signalé par le calculateur de la batterie hybride",
        "P3190" to "Puissance du moteur thermique insuffisante",
        "P3191" to "Le moteur thermique ne démarre pas",
    )
}
