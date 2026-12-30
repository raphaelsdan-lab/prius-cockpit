package fr.priuscockpit

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.view.Display
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import fr.priuscockpit.core.AlertGate
import fr.priuscockpit.core.AlertLevel
import fr.priuscockpit.core.CarSilentException
import fr.priuscockpit.core.DriveZone
import fr.priuscockpit.core.Dtc
import fr.priuscockpit.core.ElmLink
import fr.priuscockpit.core.ElmReply
import fr.priuscockpit.core.Fill
import fr.priuscockpit.core.FuelTrimMonitor
import fr.priuscockpit.core.GForceEstimator
import fr.priuscockpit.core.GVector
import fr.priuscockpit.core.LaunchPhase
import fr.priuscockpit.core.LaunchResult
import fr.priuscockpit.core.LaunchTracker
import fr.priuscockpit.core.LinkLostException
import fr.priuscockpit.core.LinkStats
import fr.priuscockpit.core.LiveReader
import fr.priuscockpit.core.PriusSimulator
import fr.priuscockpit.core.Readiness
import fr.priuscockpit.core.RegenLimit
import fr.priuscockpit.core.Smoother
import fr.priuscockpit.core.SteeringCenter
import fr.priuscockpit.core.SprintTimer
import fr.priuscockpit.core.Track
import fr.priuscockpit.core.TripLog
import fr.priuscockpit.core.TripRecorder
import fr.priuscockpit.core.TripSummary
import fr.priuscockpit.core.VehicleState
import fr.priuscockpit.core.ZoneTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ScreenLock(val label: String) { AUTO("Auto"), PORTRAIT("Portrait"), LANDSCAPE("Paysage") }

enum class LinkState(val label: String, val badge: String?) {
    DEMO("Mode démo", "DÉMO"),
    CONNECTING("Connexion en cours", "CONNEXION"),
    WAITING_CAR("Vgate connecté, voiture muette", "CONTACT COUPÉ ?"),
    LIVE("Prius connectée", null),
    LOST("Vgate introuvable", "HORS LIGNE"),
}

enum class SubPage(val title: String) {
    CONNECTION("Connexion"), DIAGNOSTIC("Diagnostic"), TERMINAL("Terminal"), FILLS("Journal des pleins"), SETTINGS("Réglages")
}

data class DiagnosticResult(val confirmed: List<String>, val pending: List<String>, val permanent: List<String>?, val readiness: Readiness?)

/** Un trajet en cours : statistiques, courbes et chronos. */
class Session(movingAbove: Double, val demo: Boolean) {
    val startMs = System.currentTimeMillis()
    val recorder = TripRecorder(movingAbove)
    val rows = mutableListOf<List<Double?>>()
    val sprints = listOf(SprintTimer(0.0, 50.0), SprintTimer(0.0, 100.0), SprintTimer(80.0, 120.0))
    private var firstMs = -1L
    private var nextRowMs = 0L
    var lastMs = 0L; private set

    fun add(s: VehicleState): Boolean {
        if (firstMs < 0) { firstMs = s.timeMs; nextRowMs = s.timeMs }
        recorder.add(s)
        sprints.forEach { it.add(s.timeMs, s.speed) }
        lastMs = s.timeMs
        if (s.timeMs < nextRowMs) return false
        nextRowMs = s.timeMs + 1_000
        rows += listOf((s.timeMs - firstMs) / 1000.0) + Track.entries.map { it.read(s) }
        return true
    }

    fun log() = TripLog.of(startMs, demo, recorder.summary(), rows.toList())
}

/** État et logique de l'app, communs à tous les écrans. Tout s'exécute sur le fil principal. */
class AppModel(private val app: Application) : SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = app.getSharedPreferences("settings", 0)
    private val store = Store(app)

    // Navigation
    var tab by mutableIntStateOf(0)
    var sub by mutableStateOf<SubPage?>(null)
    var openTrip by mutableStateOf<TripLog?>(null)

    // Réglages
    var lock by mutableStateOf(ScreenLock.entries[prefs.getInt("lock", 0).coerceIn(0, 2)]); private set
    var night by mutableStateOf(prefs.getBoolean("night", false)); private set
    var hud by mutableStateOf(false)
    var animations by mutableStateOf(prefs.getBoolean("animations", true)); private set
    var voice by mutableStateOf(prefs.getBoolean("voice", true)); private set
    var movingAbove by mutableIntStateOf(prefs.getInt("movingAbove", 2)); private set
    var e85Share by mutableIntStateOf(prefs.getInt("e85Share", 70)); private set
    var realG by mutableStateOf(prefs.getBoolean("realG", false)); private set
    var autoConnect by mutableStateOf(prefs.getBoolean("autoConnect", true)); private set
    var invertCurrent by mutableStateOf(prefs.getBoolean("invertCurrent", false)); private set
    var savedName by mutableStateOf(prefs.getString("deviceName", null)); private set
    private var savedAddress = prefs.getString("deviceAddress", null)

    // Voiture
    private val sim = PriusSimulator()
    private var simMs = 0L
    var state by mutableStateOf(VehicleState(0)); private set
    var linkState by mutableStateOf(LinkState.DEMO); private set
    var linkMessage by mutableStateOf(""); private set
    /** Code de l'icône batterie envoyé par la voiture à son écran, pour vérification. */
    var screenCode by mutableStateOf<Int?>(null); private set
    var stats by mutableStateOf(LinkStats()); private set
    var adapter by mutableStateOf(""); private set
    var overheat by mutableStateOf(false); private set
    var fanRequest by mutableIntStateOf(0); private set
    val live get() = linkState != LinkState.DEMO
    /** Bloque les écrans qui demandent de l'attention quand la voiture roule vraiment. */
    val driving get() = linkState == LinkState.LIVE && (state.speed ?: 0.0) > 5

    // Valeurs dérivées
    private val zones = ZoneTracker()
    private val gate = AlertGate()
    private val launch = LaunchTracker(prefs.getInt("launchRpm", 1800).toDouble())
    private var fuel = FuelTrimMonitor()
    private val consumption = Smoother(1.0)
    var zone by mutableStateOf(DriveZone.READY); private set
    var demandKw = 0f; private set
    var litresPer100 by mutableStateOf<Double?>(null); private set
    var missing by mutableStateOf(listOf<String>()); private set
    var alert by mutableStateOf<String?>(null); private set

    // Launch control
    var launchPhase by mutableStateOf(LaunchPhase.IDLE); private set
    var launchHeld = 0.0; private set
    var launchElapsed = 0.0; private set
    var launchResult by mutableStateOf<LaunchResult?>(null); private set
    var lastLaunch by mutableStateOf<LaunchResult?>(null); private set
    var launchRpm by mutableIntStateOf(prefs.getInt("launchRpm", 1800)); private set
    /** Meilleurs temps réels, en secondes. La démo n'y touche pas. */
    var best50 by mutableStateOf(prefs.getFloat("best50", 0f).takeIf { it > 0 }); private set
    var best100 by mutableStateOf(prefs.getFloat("best100", 0f).takeIf { it > 0 }); private set

    // Pédales
    private val regenLimit = RegenLimit(prefs.getFloat("regenNm", 180f).toDouble(), prefs.getFloat("regenKw", 19.5f).toDouble())
    private val center = SteeringCenter(prefs.getFloat("steeringCenter", 4.5f).toDouble())
    /** Appui de frein (%) au-delà duquel les disques complètent, à la vitesse actuelle. */
    var padThreshold by mutableStateOf<Double?>(null); private set
    /** Une quinzaine de secondes de pédales : accélérateur, frein électrique, plaquettes, en %. */
    val telemetry = mutableStateListOf<Triple<Double?, Double?, Double?>>()
    var steeringOn by mutableStateOf(prefs.getBoolean("steering", true)); private set

    // Trajet
    var session by mutableStateOf(Session(movingAbove.toDouble(), true)); private set
    var summary by mutableStateOf<TripSummary>(session.recorder.summary()); private set
    val speedHistory = mutableStateListOf<Double?>()
    val hvTempHistory = mutableStateListOf<Double?>()
    val savedTrips = mutableStateListOf<TripLog>()

    // Carburant
    private val demoReadings = mutableStateListOf<Double>()
    private val realReadings = mutableStateListOf<Double>()
    val readings: List<Double> get() = if (live) realReadings else demoReadings
    val usualTrim: Double? get() = FuelTrimMonitor.usual(readings)
    val totalTrim: Double? get() = state.ltft?.let { it + (state.stft ?: 0.0) }
    val fills = mutableStateListOf<Fill>()

    // Outils
    val terminal = mutableStateListOf<String>()
    var busy by mutableStateOf<String?>(null); private set
    var diagnostic by mutableStateOf<DiagnosticResult?>(null); internal set
    var toolMessage by mutableStateOf<String?>(null); private set

    private var link: ElmLink? = null
    private var demoJob: Job? = null
    private var liveJob: Job? = null
    private var foreground = false
    private var triedAuto = false
    private var tick = 0

    // G
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val estimator = GForceEstimator()
    private var sensorNanos = 0L
    private var rotation = -1
    val hasAccelerometer get() = accelerometer != null
    private val measuresG get() = accelerometer != null && (realG || live)
    /** Null pendant le calibrage. */
    var g by mutableStateOf<GVector?>(GVector()); private set
    var gPeak by mutableDoubleStateOf(0.0); private set

    private var ttsReady = false
    private lateinit var tts: TextToSpeech

    init {
        tts = TextToSpeech(app) { ttsReady = it == TextToSpeech.SUCCESS && tts.setLanguage(Locale.FRANCE) >= TextToSpeech.LANG_AVAILABLE }
        realReadings += prefs.getString("readings", "").orEmpty().split(';').mapNotNull { it.toDoubleOrNull() }
        fills += store.fills()
        scope.launch { val t = withContext(Dispatchers.IO) { store.tripHeads() }; savedTrips += t.filter { x -> savedTrips.none { it.startMs == x.startMs } }; savedTrips.sortByDescending { it.startMs } }
    }

    // --- Cycle de vie

    fun onForeground() {
        foreground = true
        if (!live) {
            startDemo()
            if (!triedAuto && autoConnect && savedAddress != null && canUseBluetooth(app)) { triedAuto = true; connect() }
        }
        listenG()
    }

    fun onBackground() {
        foreground = false
        demoJob?.cancel(); demoJob = null
        sensors.unregisterListener(this)
        triedAuto = false // la prochaine ouverture retentera la connexion
        if (live) saveSession(minKm = 0.1)
    }

    private fun startDemo() {
        if (demoJob?.isActive == true) return
        demoJob = scope.launch { while (isActive) { delay(100); demoTick() } }
    }

    /** Un pas de simulation de 0,1 s. */
    internal fun demoTick() {
        simMs += 100
        val s = sim.step(0.1, simMs)
        if (!measuresG) publishG(sim.g)
        publish(s, 0.1)
    }

    // --- Connexion

    fun choose(d: FoundDevice) {
        savedAddress = d.address; savedName = d.name
        prefs.edit().putString("deviceAddress", d.address).putString("deviceName", d.name).apply()
        connect()
    }

    fun connect() {
        val address = savedAddress ?: return
        demoJob?.cancel(); demoJob = null
        liveJob?.cancel()
        setLink(LinkState.CONNECTING, "Recherche du Vgate…")
        state = VehicleState(0)
        zone = DriveZone.READY; demandKw = 0f; litresPer100 = null; alert = null
        fuel = FuelTrimMonitor()
        newSession()
        calibrateG(); listenG()
        LinkService.start(app)
        liveJob = scope.launch { liveLoop(address) }
    }

    /** Quitte la voiture et revient aux valeurs simulées. */
    fun useDemo() {
        saveSession(minKm = 0.1)
        liveJob?.cancel(); liveJob = null
        link = null
        LinkService.stop(app)
        setLink(LinkState.DEMO, "")
        fuel = FuelTrimMonitor()
        newSession()
        sensors.unregisterListener(this)
        if (foreground) { startDemo(); listenG() }
    }

    private suspend fun liveLoop(address: String) {
        var failures = 0
        var lastOk = android.os.SystemClock.elapsedRealtime()
        fun tooLong() = android.os.SystemClock.elapsedRealtime() - lastOk > GIVE_UP_MS
        while (true) {
            val ble = BleElm(app)
            try {
                ble.connect(address)
                val l = ElmLink(ble, android.os.SystemClock::elapsedRealtime)
                link = l
                var reader: LiveReader? = null
                var last = 0L
                while (true) {
                    if (busy != null || sub == SubPage.TERMINAL) { delay(100); continue }
                    try {
                        val r = reader.takeIf { !l.needsInit } ?: run {
                            if (linkState != LinkState.WAITING_CAR) setLink(LinkState.CONNECTING, "Vgate trouvé, dialogue avec la voiture…")
                            l.initialize()
                            adapter = l.adapter
                            (reader ?: LiveReader(l, android.os.SystemClock::elapsedRealtime, invertCurrent, steeringOn, ::journal).also { it.prepare() }).also { reader = it }
                        }
                        val s = r.cycle().let { it.copy(timeMs = System.currentTimeMillis(), steering = center.correct(it.steering, it.speed)) }
                        if (s.rpm == null && s.speed == null) { reader = null; throw CarSilentException(fr.priuscockpit.core.ElmError.NO_DATA) }
                        failures = 0; lastOk = android.os.SystemClock.elapsedRealtime()
                        if (linkState != LinkState.LIVE) setLink(LinkState.LIVE, "")
                        if (session.lastMs > 0 && s.timeMs - session.lastMs > TRIP_END_MS) { saveSession(minKm = 0.1); newSession() }
                        publish(s, if (last == 0L) 0.1 else (s.timeMs - last) / 1000.0)
                        last = s.timeMs
                        r.turbo = launchPhase == LaunchPhase.ARMED || launchPhase == LaunchPhase.RUNNING
                        stats = l.stats
                        screenCode = r.screenCode
                    } catch (e: CarSilentException) {
                        setLink(LinkState.WAITING_CAR, "${e.error.message}.")
                        state = VehicleState(System.currentTimeMillis())
                        // Garder la liaison ouverte empêche le Vgate de dormir et use la batterie 12 V.
                        if (tooLong()) { giveUp(); return }
                        delay(4_000)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                setLink(LinkState.LOST, "${e.message ?: "Erreur Bluetooth"}. Nouvel essai automatique.")
                state = VehicleState(System.currentTimeMillis())
            } finally {
                link = null
                ble.close()
            }
            if (tooLong()) { giveUp(); return }
            delay((2_000L * failures).coerceIn(2_000, 15_000))
        }
    }

    private fun giveUp() {
        useDemo()
        linkMessage = "Déconnexion automatique : la voiture n'a pas répondu pendant 10 minutes."
    }

    private fun setLink(s: LinkState, message: String) { linkState = s; linkMessage = message }

    // --- Traitement commun des mesures

    private fun publish(s: VehicleState, dt: Double) {
        state = s
        zone = zones.update(s)
        demandKw = zones.totalKw.toFloat()
        litresPer100 = FuelTrimMonitor.litresPer100(s.maf, s.rpm, s.speed, e85Share / 100.0)?.let { consumption.step(it, dt) }
        trackLaunch(s)
        if (live && regenLimit.learn(s)) prefs.edit().putFloat("regenNm", regenLimit.maxNm.toFloat()).putFloat("regenKw", regenLimit.maxKw.toFloat()).apply()
        padThreshold = s.speed?.takeIf { it > 3 }?.let { regenLimit.percent(it) }
        telemetry += Triple(s.accel, s.brakeRegen?.let { it / VehicleState.BRAKE_FULL * 100 }, s.brakePads?.let { it / VehicleState.BRAKE_FULL * 100 })
        if (telemetry.size > 150) telemetry.removeAt(0)
        fuel.add(s)
        val newSecond = session.add(s)
        if (newSecond) {
            keep(speedHistory, s.speed); keep(hvTempHistory, s.hvTempMax)
            summary = session.recorder.summary()
            missing = fuel.missing()
            checkAlerts(s)
            if (live && ++tick % 30 == 0) { saveSession(minKm = 0.1); prefs.edit().putFloat("steeringCenter", center.offset.toFloat()).apply() }
        }
    }

    private fun trackLaunch(s: VehicleState) {
        val p = launch.update(s, g?.total ?: 0.0)
        launchHeld = launch.held; launchElapsed = launch.elapsed
        if (p == launchPhase) return
        launchPhase = p
        launchResult = launch.result
        val r = launch.result ?: return
        lastLaunch = r
        if (!live) return
        val e = prefs.edit()
        r.to50?.toFloat()?.let { if (it < (best50 ?: Float.MAX_VALUE)) { best50 = it; e.putFloat("best50", it) } }
        r.to100?.toFloat()?.let { if (it < (best100 ?: Float.MAX_VALUE)) { best100 = it; e.putFloat("best100", it) } }
        e.apply()
    }

    /** Montre un départ simulé sur le compteur plein écran. */
    fun demoLaunch() { if (!live) { sim.startLaunch(); chooseLock(ScreenLock.LANDSCAPE) } }
    fun chooseLaunchRpm(v: Int) { launchRpm = v; launch.minRpm = v.toDouble(); prefs.edit().putInt("launchRpm", v).apply() }
    fun chooseAnimations(v: Boolean) { animations = v; prefs.edit().putBoolean("animations", v).apply() }

    private fun keep(list: MutableList<Double?>, v: Double?) { list += v; if (list.size > 180) list.removeAt(0) }

    private fun checkAlerts(s: VehicleState) {
        val hot = s.hvTempMax ?: 0.0
        val total = totalTrim
        val trim = if (total != null && (s.coolant ?: 0.0) > 70) FuelTrimMonitor.level(total, usualTrim) else AlertLevel.OK
        val rules = listOf(
            Triple("water", (s.coolant ?: 0.0) >= 104, "Moteur trop chaud : ${s.coolant?.toInt()} °C"),
            Triple("hv", hot >= 45, "Batterie hybride : ${hot.toInt()} °C"),
            Triple("12v", (s.volts12 ?: 14.0) < 12.0, "Batterie 12 V faible"),
            Triple("trim", trim == AlertLevel.RED, "Correction E85 trop élevée"),
        )
        alert = rules.firstOrNull { it.second }?.third
        for ((id, active, text) in rules) if (gate.shouldAnnounce(id, active, s.timeMs) && voice && ttsReady) {
            tts.speak("Attention. ${text.replace("°C", "degrés").replace("12 V", "12 volts")}", TextToSpeech.QUEUE_ADD, null, id)
        }
    }

    // --- Trajets

    private fun newSession() {
        session = Session(movingAbove.toDouble(), !live)
        summary = session.recorder.summary()
        speedHistory.clear(); hvTempHistory.clear(); telemetry.clear()
        gPeak = 0.0
    }

    /** Enregistre le trajet en cours, sans l'arrêter. */
    private fun saveSession(minKm: Double) {
        val log = session.log()
        if (log.distanceKm < minKm) return
        scope.launch(Dispatchers.IO) { store.saveTrip(log) }
        savedTrips.removeAll { it.startMs == log.startMs }
        savedTrips.add(0, log.copy(rows = emptyList()))
    }

    fun finishTrip() { saveSession(minKm = 0.0); newSession() }
    fun restartTrip() = newSession()
    fun showTrip(id: Long) { scope.launch { openTrip = withContext(Dispatchers.IO) { store.trip(id) } } }
    fun deleteTrip(id: Long) { store.deleteTrip(id); savedTrips.removeAll { it.startMs == id }; openTrip = null }

    // --- Carburant

    fun saveReading() {
        val v = totalTrim ?: return
        if (missing.isNotEmpty()) return
        if (live) { realReadings += v; storeReadings() } else demoReadings += v
    }
    fun clearReadings() { if (live) { realReadings.clear(); storeReadings() } else demoReadings.clear() }
    private fun storeReadings() = prefs.edit().putString("readings", realReadings.joinToString(";")).apply()

    fun addFill(f: Fill) { fills += f; store.saveFills(fills.toList()); if (f.litres > 0) chooseShare((f.e85Share * 100).toInt()) }
    fun deleteFill(f: Fill) { fills -= f; store.saveFills(fills.toList()) }

    // --- Outils : la lecture continue se met en pause pendant qu'ils travaillent

    private fun tool(label: String, block: suspend (ElmLink) -> Unit) {
        val l = link
        if (l == null) { toolMessage = "Connecte d'abord le Vgate, dans Plus > Connexion."; return }
        if (busy != null) return
        busy = label; toolMessage = null
        scope.launch {
            try { block(l) }
            catch (e: CarSilentException) { toolMessage = "${e.error.message}." }
            catch (e: LinkLostException) { toolMessage = "${e.message}." }
            finally { busy = null }
        }
    }

    /** Réponses brutes de la conduite, pour vérifier les formules après coup. Une vingtaine de minutes au plus. */
    private val raw = ArrayDeque<String>()
    var rawCount by mutableIntStateOf(0); private set
    private fun journal(request: String, data: List<Int>) {
        raw.addLast("${LocalTime.now().format(MILLIS)} $request " + data.joinToString("") { "%02X".format(it) })
        if (raw.size > 16_000) raw.removeFirst()
        if (raw.size % 50 == 0 || raw.size < 50) rawCount = raw.size
    }
    fun rawText() = "Prius Cockpit ${BuildConfig.VERSION_NAME}, journal de conduite, récupération max ${regenLimit.maxNm} Nm / ${regenLimit.maxKw} kW\n" + raw.joinToString("\n")
    fun clearRaw() { raw.clear(); rawCount = 0 }

    private fun log(s: String) { terminal += s; while (terminal.size > 500) terminal.removeAt(0) }
    private suspend fun run(l: ElmLink, c: String) {
        log("${LocalTime.now().format(CLOCK)}  > $c")
        log(l.terminal(c))
    }

    /** Une réponse du calculateur hybride, réassemblée sur une seule ligne. */
    private suspend fun sample(l: ElmLink, c: String) {
        val r = l.read("7E2", c)
        log(if (r is ElmReply.Data) "$c " + r.messages.joinToString(" | ") { m -> m.data.joinToString("") { "%02X".format(it) } } else "$c pas de réponse")
    }

    private suspend fun listenTo(l: ElmLink, id: String) {
        log("${LocalTime.now().format(CLOCK)}  écoute $id")
        val all = l.listen(id, 3_000)
        // Quinze messages répartis sur toute l'écoute suffisent pour voir la valeur bouger.
        val step = (all.size / 15).coerceAtLeast(1)
        log(if (all.isEmpty()) "(rien reçu)" else "${all.size} messages\n" + all.filterIndexed { i, _ -> i % step == 0 }.joinToString("\n") { m -> m.joinToString(" ") { "%02X".format(it) } })
    }

    fun send(command: String) { if (command.isNotBlank()) tool("Commande en cours") { run(it, command.trim().uppercase()) } }
    fun clearTerminal() = terminal.clear()

    /** Toutes les lectures utiles pour valider les capteurs de cette Prius, en une fois. */
    fun fullReport() = tool("Relevé en cours, environ deux minutes") { l ->
        log("Prius Cockpit ${BuildConfig.VERSION_NAME}, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, adaptateur « ${savedName ?: "?"} »")
        for (c in REPORT) run(l, c)
        // Pédales et volant : la personne agit pendant que l'app écoute.
        busy = "FREIN : appuie de plus en plus fort, puis relâche, en boucle"
        delay(3_000)
        repeat(30) { sample(l, "21C3") }
        listenTo(l, "030")
        busy = "VOLANT : tourne à gauche, puis à droite"
        delay(2_500)
        listenTo(l, "025")
        busy = "ACCÉLÉRATEUR : appuie doucement puis relâche, en boucle, levier sur P"
        delay(3_000)
        repeat(20) { sample(l, "21C4") }
        listenTo(l, "244")
        busy = "Fin du relevé"
        for (id in listOf("022", "023")) listenTo(l, id)
        toolMessage = "Relevé terminé. Partage-le avec le bouton ci-dessous."
    }

    fun readCodes() = tool("Lecture des défauts") { l ->
        if (l.needsInit) l.initialize()
        suspend fun codes(mode: Int): List<String>? = (l.read("7DF", "%02X".format(mode), 4_000) as? ElmReply.Data)?.let { Dtc.decode(it.messages, mode) }
        val confirmed = codes(0x03)
        val pending = codes(0x07)
        val permanent = codes(0x0A)
        val ready = (l.read("7E0", "0101") as? ElmReply.Data)?.messages?.firstNotNullOfOrNull { Dtc.readiness(it.data) }
        if (confirmed == null && pending == null) { diagnostic = null; toolMessage = "La voiture n'a pas répondu à la lecture des défauts. Vérifie que le contact est mis." }
        else diagnostic = DiagnosticResult(confirmed.orEmpty(), pending.orEmpty(), permanent, ready)
    }

    /** Écriture dans la voiture : seulement à l'arrêt, moteur éteint, après double confirmation à l'écran. */
    fun clearCodes() {
        val s = state
        if ((s.speed ?: 1.0) > 0 || (s.rpm ?: 1.0) > 0) { toolMessage = "Arrête la voiture et coupe le moteur thermique, contact mis, puis recommence."; return }
        tool("Effacement des défauts") { l ->
            if (l.needsInit) l.initialize()
            val ok = l.clearCodes()
            diagnostic = null
            toolMessage = if (ok) "Défauts effacés. Relis-les pour vérifier." else "La voiture a refusé l'effacement."
        }
    }

    // --- G

    private fun publishG(v: GVector?) { g = v; if (v != null && v.total > gPeak) gPeak = v.total }
    private fun listenG() {
        if (!measuresG) return
        sensorNanos = 0L
        sensors.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME)
    }
    fun calibrateG() { estimator.recalibrate(); if (measuresG) g = null; gPeak = 0.0 }
    fun chooseRealG(v: Boolean) {
        realG = v
        prefs.edit().putBoolean("realG", v).apply()
        sensors.unregisterListener(this)
        calibrateG(); listenG()
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (!measuresG) return
        // L'écran a tourné : les axes changent, il faut réapprendre la position de repos.
        val now = display?.rotation ?: Surface.ROTATION_0
        if (now != rotation) { rotation = now; calibrateG() }
        // La position de repos ne s'apprend qu'à l'arrêt : en roulant, elle serait fausse.
        val stopped = !live || state.speed == 0.0
        val dt = if (sensorNanos == 0L) 0.02 else (e.timestamp - sensorNanos) / 1e9
        sensorNanos = e.timestamp
        val x = e.values[0].toDouble(); val y = e.values[1].toDouble(); val z = e.values[2].toDouble()
        val v = when (now) {
            Surface.ROTATION_90 -> estimator.add(-y, x, z, dt, stopped)
            Surface.ROTATION_180 -> estimator.add(-x, -y, z, dt, stopped)
            Surface.ROTATION_270 -> estimator.add(y, -x, z, dt, stopped)
            else -> estimator.add(x, y, z, dt, stopped)
        }
        if (estimator.moved) gPeak = 0.0
        publishG(v)
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // --- Réglages

    fun chooseLock(v: ScreenLock) { lock = v; prefs.edit().putInt("lock", v.ordinal).apply() }
    fun chooseNight(v: Boolean) { night = v; prefs.edit().putBoolean("night", v).apply() }
    fun chooseVoice(v: Boolean) { voice = v; prefs.edit().putBoolean("voice", v).apply(); if (!v) tts.stop() }
    fun testVoice() { if (ttsReady) tts.speak("Les annonces vocales fonctionnent.", TextToSpeech.QUEUE_FLUSH, null, "test") else toolMessage = "La voix française n'est pas installée sur ce téléphone." }
    fun chooseShare(v: Int) { e85Share = v; prefs.edit().putInt("e85Share", v).apply() }
    fun chooseMovingAbove(v: Int) { movingAbove = v; prefs.edit().putInt("movingAbove", v).apply() }
    fun chooseAutoConnect(v: Boolean) { autoConnect = v; prefs.edit().putBoolean("autoConnect", v).apply() }
    fun chooseInvertCurrent(v: Boolean) { invertCurrent = v; prefs.edit().putBoolean("invertCurrent", v).apply(); if (live) connect() }
    fun chooseSteering(v: Boolean) { steeringOn = v; prefs.edit().putBoolean("steering", v).apply(); if (live) connect() }
    fun chooseOverheat(v: Boolean) { overheat = v; sim.overheat = v }
    fun chooseFan(v: Int) { fanRequest = v; sim.fanRequest = v }

    private companion object {
        const val TRIP_END_MS = 180_000L
        const val GIVE_UP_MS = 600_000L
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        val MILLIS: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
        val REPORT = listOf(
            "ATZ", "ATE0", "ATI", "ATRV", "ATL0", "ATS0", "ATH1", "ATSP6", "0100", "ATDP",
            "ATSH7E0", "0100", "0120", "0140", "0101", "0103", "0105", "0106", "0107", "010F", "0142", "010C0D0410",
            "ATSH7E3", "2100", "21CE", "21CF", "21D0",
            "ATSH7E2", "2100", "21C3", "21C4",
            "ATSH7DF", "03", "07",
        )
    }
}
