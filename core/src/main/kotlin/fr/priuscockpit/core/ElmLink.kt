package fr.priuscockpit.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Envoie une commande et renvoie la réponse brute jusqu'au « > ». Null si rien n'arrive à temps. */
interface ElmTransport {
    suspend fun exchange(command: String, timeoutMs: Long): String?

    /** Lance une écoute passive, la laisse durer [ms], l'arrête et renvoie tout ce qui a été reçu. */
    suspend fun listen(command: String, ms: Long): String? = null
}

/** Le Bluetooth est coupé ou l'adaptateur ne répond plus. */
class LinkLostException(message: String) : Exception(message)

/** L'adaptateur répond, mais pas la voiture (contact coupé, le plus souvent). */
class CarSilentException(val error: ElmError) : Exception(error.message)

data class LinkStats(val latencyMs: Int = 0, val perSecond: Double = 0.0, val errorPercent: Int = 0)

/**
 * Dialogue avec l'adaptateur. Une seule commande à la fois, et rien ne part sans passer par [CommandGuard].
 * L'effacement des défauts est la seule écriture, isolée dans [clearCodes].
 */
class ElmLink(private val io: ElmTransport, private val clock: () -> Long) {
    private val mutex = Mutex()
    private var header = ""
    private var silent = 0
    private val sent = ArrayDeque<Long>()
    private val outcomes = ArrayDeque<Boolean>()
    private var latency = 0.0

    /** Vrai quand l'état de l'adaptateur est inconnu : au départ, ou après une commande AT du terminal. */
    var needsInit = true; private set
    var adapter = ""; private set

    val stats: LinkStats
        get() {
            val now = clock()
            while (sent.isNotEmpty() && now - sent.first() > 5_000) sent.removeFirst()
            val bad = outcomes.count { !it }
            return LinkStats(latency.toInt(), sent.size / 5.0, if (outcomes.isEmpty()) 0 else bad * 100 / outcomes.size)
        }

    /** Prépare l'adaptateur et vérifie que la voiture répond. */
    suspend fun initialize() = mutex.withLock {
        header = ""
        raw("ATZ", 4_000)
        raw("ATE0", 1_500)
        adapter = (ElmParser.parse(raw("ATI", 1_500)) as? ElmReply.Text)?.text?.lines()?.last().orEmpty()
        for (c in listOf("ATL0", "ATS0", "ATH1", "ATAT1", "ATSP6")) raw(c, 1_500)
        // La Prius 2 parle en CAN 11 bits 500 kbit/s (protocole 6). Sinon, l'adaptateur cherche lui-même.
        var reply = ElmParser.parse(raw("0100", 5_000))
        if (reply !is ElmReply.Data) {
            raw("ATSP0", 1_500)
            reply = ElmParser.parse(raw("0100", 12_000))
        }
        if (reply !is ElmReply.Data) throw CarSilentException((reply as? ElmReply.Failure)?.error ?: ElmError.EMPTY)
        needsInit = false
    }

    /** Lecture auprès d'un calculateur donné (7E0 moteur, 7E2 hybride, 7E3 batterie, 7DF tous). */
    suspend fun read(ecu: String, command: String, timeoutMs: Long = 2_000): ElmReply = mutex.withLock {
        require(CommandGuard.isReadOnly(command) && CommandGuard.isReadOnly("ATSH$ecu")) { "Commande refusée : $command" }
        select(ecu)
        ElmParser.parse(raw(command, timeoutMs))
    }

    /**
     * Écoute passive des messages que la voiture diffuse sous l'identifiant [id], sans rien envoyer sur son réseau.
     * Renvoie les octets de chaque message reçu.
     */
    suspend fun listen(id: String, ms: Long): List<List<Int>> = mutex.withLock {
        require(Regex("[0-9A-F]{3}").matches(id))
        raw("ATCRA$id", 1_500)
        val text = io.listen("ATMA", ms)
        sent.addLast(clock())
        raw("ATAR", 1_500)
        text.orEmpty().split('\r', '\n').map { it.replace(" ", "").trim('>').uppercase() }
            .map { it.substringBefore("<") } // l'adaptateur ajoute « <DATA ERROR » aux messages qui ne sont pas des réponses
            .filter { it.startsWith(id) && it.length in 5..19 && it.length % 2 == 1 && it.all { c -> c in "0123456789ABCDEF" } }
            .map { l -> l.drop(3).chunked(2).map { it.toInt(16) } }
    }

    /** Commande tapée à la main. Renvoie le texte brut. */
    suspend fun terminal(command: String): String = mutex.withLock {
        val c = command.uppercase().filterNot { it.isWhitespace() }
        if (!CommandGuard.isReadOnly(c)) return@withLock "Refusé : cette commande n'est pas une lecture connue."
        if (c.startsWith("ATMA")) return@withLock "L'écoute continue n'est pas encore disponible."
        if (c.startsWith("AT")) needsInit = true
        val answer = raw(c, if (c == "ATZ") 4_000 else 8_000)
        answer.replace(">", "").lines().flatMap { it.split('\r') }.map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString("\n").ifEmpty { "(aucune réponse)" }
    }

    /** Efface les codes défaut (mode 04). À n'appeler qu'après une double confirmation, moteur arrêté. */
    suspend fun clearCodes(): Boolean = mutex.withLock {
        select("7DF")
        val r = ElmParser.parse(raw("04", 5_000))
        r is ElmReply.Data && r.messages.any { it.data.firstOrNull() == 0x44 }
    }

    private suspend fun select(ecu: String) {
        if (header == ecu) return
        val ok = raw("ATSH$ecu", 1_500).contains("OK")
        header = if (ok) ecu else ""
    }

    private suspend fun raw(command: String, timeoutMs: Long): String {
        val start = clock()
        val answer = io.exchange(command, timeoutMs)
        val now = clock()
        sent.addLast(now)
        outcomes.addLast(answer != null && ElmParser.parse(answer) !is ElmReply.Failure)
        if (outcomes.size > 50) outcomes.removeFirst()
        if (answer == null) {
            header = ""
            if (++silent >= 3) { silent = 0; throw LinkLostException("L'adaptateur ne répond plus") }
            return ""
        }
        silent = 0
        latency = if (latency == 0.0) (now - start).toDouble() else latency * 0.9 + (now - start) * 0.1
        return answer
    }
}
