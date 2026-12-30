package fr.priuscockpit

import android.app.Application
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.priuscockpit.core.AlertGate
import fr.priuscockpit.core.AlertLevel
import fr.priuscockpit.core.DriveZone
import fr.priuscockpit.core.FuelTrimMonitor
import fr.priuscockpit.core.PriusSimulator
import fr.priuscockpit.core.TripRecorder
import fr.priuscockpit.core.TripSummary
import fr.priuscockpit.core.VehicleState
import fr.priuscockpit.core.ZoneTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

enum class ScreenLock(val label: String) { AUTO("Auto"), PORTRAIT("Portrait"), LANDSCAPE("Paysage") }

/** État de l'app. En version 0.1 la seule source de données est le simulateur. */
class AppModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", 0)
    private val sim = PriusSimulator()
    private val gate = AlertGate()
    private var fuel = FuelTrimMonitor()
    private val zones = ZoneTracker()
    private var clockMs = 0L
    private var loop: Job? = null

    var state by mutableStateOf(sim.step(0.1, 0)); private set
    var zone by mutableStateOf(DriveZone.READY); private set
    var trip by mutableStateOf(TripRecorder(2.0)); private set
    var summary by mutableStateOf<TripSummary>(trip.summary()); private set
    var missing by mutableStateOf(listOf<String>()); private set
    var alert by mutableStateOf<String?>(null); private set
    /** Vitesse, une valeur par seconde, sur les trois dernières minutes. */
    val speedHistory = mutableStateListOf<Float>()
    /** Température de la batterie HT, une valeur par seconde, sur les trois dernières minutes. */
    val hvTempHistory = mutableStateListOf<Float>()
    /** Relevés de démo : gardés en mémoire seulement, pour ne pas polluer les futurs vrais relevés. */
    val readings = mutableStateListOf<Double>()

    var lock by mutableStateOf(ScreenLock.entries[prefs.getInt("lock", 0).coerceIn(0, 2)]); private set
    var night by mutableStateOf(prefs.getBoolean("night", false)); private set
    var hud by mutableStateOf(false)
    var voice by mutableStateOf(prefs.getBoolean("voice", true)); private set
    var movingAbove by mutableIntStateOf(prefs.getInt("movingAbove", 2)); private set
    var e85Share by mutableIntStateOf(prefs.getInt("e85Share", 70)); private set
    var overheat by mutableStateOf(false); private set
    var fanRequest by mutableIntStateOf(0); private set

    private var ttsReady = false
    private lateinit var tts: TextToSpeech

    init {
        trip = TripRecorder(movingAbove.toDouble())
        tts = TextToSpeech(app) { status ->
            ttsReady = status == TextToSpeech.SUCCESS && tts.setLanguage(Locale.FRANCE) >= TextToSpeech.LANG_AVAILABLE
        }
    }

    val usualTrim: Double? get() = FuelTrimMonitor.usual(readings)
    val totalTrim: Double? get() = state.ltft?.let { it + (state.stft ?: 0.0) }

    fun start() {
        if (loop?.isActive == true) return
        loop = viewModelScope.launch {
            var n = 0
            while (isActive) {
                delay(100)
                clockMs += 100
                val s = sim.step(0.1, clockMs)
                state = s
                zone = zones.update(s)
                trip.add(s); fuel.add(s)
                if (++n % 5 == 0) { summary = trip.summary(); missing = fuel.missing(); checkAlerts(s) }
                if (n % 10 == 0) {
                    speedHistory += (s.speed ?: 0.0).toFloat()
                    if (speedHistory.size > 180) speedHistory.removeAt(0)
                    s.hvTempMax?.let { hvTempHistory += it.toFloat() }
                    if (hvTempHistory.size > 180) hvTempHistory.removeAt(0)
                }
            }
        }
    }

    fun stop() { loop?.cancel(); loop = null }

    private fun checkAlerts(s: VehicleState) {
        val hot = s.hvTempMax ?: 0.0
        val trimLevel = totalTrim?.let { FuelTrimMonitor.level(it, usualTrim) } ?: AlertLevel.OK
        val rules = listOf(
            Triple("hv", hot >= 45, "Batterie hybride : ${hot.toInt()} °C"),
            Triple("water", (s.coolant ?: 0.0) >= 104, "Moteur trop chaud : ${s.coolant?.toInt()} °C"),
            Triple("12v", (s.volts12 ?: 14.0) < 12.0, "Batterie 12 V faible"),
            Triple("trim", trimLevel == AlertLevel.RED, "Correction E85 trop élevée"),
        )
        alert = rules.firstOrNull { it.second }?.third
        for ((id, active, text) in rules) {
            if (gate.shouldAnnounce(id, active, clockMs) && voice && ttsReady) {
                tts.speak("Attention. ${text.replace("°C", "degrés")}", TextToSpeech.QUEUE_ADD, null, id)
            }
        }
    }

    fun newTrip() {
        trip = TripRecorder(movingAbove.toDouble())
        summary = trip.summary()
        speedHistory.clear()
    }

    fun saveReading() { if (missing.isEmpty()) totalTrim?.let { readings += it } }
    fun clearReadings() = readings.clear()

    fun chooseLock(v: ScreenLock) { lock = v; prefs.edit().putInt("lock", v.ordinal).apply() }
    fun chooseNight(v: Boolean) { night = v; prefs.edit().putBoolean("night", v).apply() }
    fun chooseVoice(v: Boolean) { voice = v; prefs.edit().putBoolean("voice", v).apply(); if (!v) tts.stop() }
    fun chooseShare(v: Int) { e85Share = v; prefs.edit().putInt("e85Share", v).apply() }
    fun chooseMovingAbove(v: Int) { movingAbove = v; prefs.edit().putInt("movingAbove", v).apply(); newTrip() }
    fun chooseOverheat(v: Boolean) { overheat = v; sim.overheat = v }
    fun chooseFan(v: Int) { fanRequest = v; sim.fanRequest = v }

    override fun onCleared() { tts.shutdown() }
}
