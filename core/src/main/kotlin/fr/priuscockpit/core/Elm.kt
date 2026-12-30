package fr.priuscockpit.core

/** Message complet d'un calculateur, une fois les trames CAN réassemblées. */
data class EcuMessage(val ecu: Int, val data: List<Int>)

sealed interface ElmReply {
    data class Data(val messages: List<EcuMessage>) : ElmReply
    /** Réponse texte d'une commande AT (« OK », « ELM327 v2.3 », « 12.4V »). */
    data class Text(val text: String) : ElmReply
    data class Failure(val error: ElmError, val raw: String) : ElmReply
}

enum class ElmError(val message: String) {
    NO_DATA("Le calculateur ne répond pas à cette demande"),
    STOPPED("Lecture interrompue"),
    UNABLE_TO_CONNECT("Pas de communication avec la voiture. Vérifie que le contact est mis"),
    BUS_ERROR("Erreur sur le bus de la voiture"),
    BUFFER_FULL("Trop de données pour l'adaptateur"),
    UNKNOWN_COMMAND("Commande non comprise par l'adaptateur"),
    INCOMPLETE("Réponse incomplète"),
    EMPTY("Réponse vide"),
}

/**
 * Décode les réponses de l'adaptateur avec les en-têtes actifs (ATH1), CAN 11 bits.
 * Ne lève jamais d'exception : une réponse abîmée devient un [ElmReply.Failure].
 */
object ElmParser {
    private val hexLine = Regex("^7[0-9A-F]{2}([0-9A-F]{2}){1,8}$")
    private val errors = listOf(
        "UNABLETOCONNECT" to ElmError.UNABLE_TO_CONNECT,
        "NODATA" to ElmError.NO_DATA,
        "STOPPED" to ElmError.STOPPED,
        "BUFFERFULL" to ElmError.BUFFER_FULL,
        "CANERROR" to ElmError.BUS_ERROR,
        "BUSERROR" to ElmError.BUS_ERROR,
        "BUSBUSY" to ElmError.BUS_ERROR,
        "BUSINIT" to ElmError.BUS_ERROR,
        "DATAERROR" to ElmError.BUS_ERROR,
        "<RXERROR" to ElmError.BUS_ERROR,
        "FBERROR" to ElmError.BUS_ERROR,
    )

    fun parse(raw: String): ElmReply {
        val lines = raw.replace(">", "").replace("\u0000", "").split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.uppercase().startsWith("SEARCHING") }
        if (lines.isEmpty()) return ElmReply.Failure(ElmError.EMPTY, raw)

        for (line in lines) {
            val compact = line.uppercase().replace(" ", "")
            errors.firstOrNull { compact.contains(it.first) }?.let { return ElmReply.Failure(it.second, raw) }
            if (compact == "?") return ElmReply.Failure(ElmError.UNKNOWN_COMMAND, raw)
        }

        val frames = lines.map { it.uppercase().replace(" ", "") }.filter { hexLine.matches(it) }
        if (frames.isEmpty()) return ElmReply.Text(lines.joinToString("\n"))
        val parsed = frames.map { f ->
            f.substring(0, 3).toInt(16) to f.substring(3).chunked(2).map { it.toInt(16) }
        }
        return IsoTp.reassemble(parsed)?.let { ElmReply.Data(it) }
            ?: ElmReply.Failure(ElmError.INCOMPLETE, raw)
    }
}

/** Réassemblage ISO 15765-2. Renvoie null si une trame manque ou arrive dans le désordre. */
object IsoTp {
    private class Pending(val length: Int, val data: MutableList<Int>, var next: Int)

    fun reassemble(frames: List<Pair<Int, List<Int>>>): List<EcuMessage>? {
        val done = mutableListOf<EcuMessage>()
        val pending = linkedMapOf<Int, Pending>()
        for ((ecu, b) in frames) {
            when (b[0] shr 4) {
                0 -> {
                    val n = b[0] and 0x0F
                    if (n == 0 || b.size < n + 1) return null
                    done += EcuMessage(ecu, b.subList(1, n + 1))
                }
                1 -> {
                    if (b.size < 8 || ecu in pending) return null
                    val n = ((b[0] and 0x0F) shl 8) or b[1]
                    pending[ecu] = Pending(n, b.drop(2).toMutableList(), 1)
                }
                2 -> {
                    val p = pending[ecu] ?: return null
                    if ((b[0] and 0x0F) != p.next) return null
                    p.next = (p.next + 1) and 0x0F
                    p.data += b.drop(1)
                    if (p.data.size >= p.length) {
                        done += EcuMessage(ecu, p.data.take(p.length))
                        pending.remove(ecu)
                    }
                }
                else -> Unit // contrôle de flux : rien à lire
            }
        }
        return if (pending.isEmpty() && done.isNotEmpty()) done else null
    }
}

/**
 * Garde-fou du terminal et du moteur de requêtes. Seules les lectures connues passent.
 * L'effacement des défauts et le ventilateur auront leur propre chemin, avec confirmation.
 */
object CommandGuard {
    private val readModes = setOf("01", "02", "03", "06", "07", "09", "0A", "21")
    private val safeAt = listOf(
        "Z", "I", "D", "WS", "RV", "DP", "DPN", "E0", "E1", "L0", "L1", "S0", "S1", "H0", "H1",
        "SP0", "SP6", "PC", "AL", "AR", "CRA", "CF", "CM", "MA", "ST", "AT0", "AT1", "AT2", "CAF0", "CAF1",
    )
    private val allowedHeaders = setOf("7DF", "7E0", "7E2", "7E3")

    fun isReadOnly(command: String): Boolean {
        val c = command.uppercase().filterNot { it.isWhitespace() }
        if (c.startsWith("AT")) {
            val body = c.drop(2)
            if (body.startsWith("SH")) return body.drop(2) in allowedHeaders
            if (body in safeAt) return true
            return Regex("^(CRA|CF|CM)[0-9A-FX]{3}$|^ST[0-9A-F]{2}$").matches(body)
        }
        // Un chiffre isolé en fin de demande indique à l'adaptateur combien de trames attendre (« 21C36 »).
        if (c.length % 2 == 1 && c.length < 5) return false
        return c.length in 2..15 && c.all { it in "0123456789ABCDEF" } && c.take(2) in readModes
    }
}
