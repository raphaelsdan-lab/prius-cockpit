package fr.priuscockpit.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.priuscockpit.AppModel
import fr.priuscockpit.BuildConfig
import fr.priuscockpit.ScreenLock
import fr.priuscockpit.core.AlertLevel
import fr.priuscockpit.core.FuelTrimMonitor
import kotlin.math.roundToInt

private val tabs = listOf("Compteur", "Trajet", "E85", "Batterie", "Réglages")

@Composable
fun PortraitApp(model: AppModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        model.alert?.let {
            Text(
                it, Modifier.fillMaxWidth().background(p.alarmC).padding(12.dp),
                color = Color.White, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 18.sp,
            )
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> DashboardPage(model); 1 -> TripPage(model); 2 -> FuelPage(model)
                3 -> BatteryPage(model); else -> SettingsPage(model)
            }
        }
        Row(Modifier.fillMaxWidth().background(Panel)) {
            tabs.forEachIndexed { i, t ->
                Column(
                    Modifier.weight(1f).selectable(selected = tab == i, role = Role.Tab) { tab = i }.heightIn(min = 60.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(Modifier.fillMaxWidth().height(3.dp).background(if (tab == i) p.evC else Color.Transparent))
                    Text(t, color = if (tab == i) p.inkC else p.dimC, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                    Box(Modifier.height(3.dp))
                }
            }
        }
    }
}

@Composable
private fun DashboardPage(model: AppModel) = Page("Prius Cockpit") {
    val s = model.state
    Note("Mode démo : toutes les valeurs sont simulées.", LocalPalette.current.warnC)
    Gauge(model, full = false, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
    BigButton("Ouvrir le compteur plein écran", Modifier.fillMaxWidth(), primary = true) { model.chooseLock(ScreenLock.LANDSCAPE) }
    Card {
        StatRow("Eau moteur" to "${s.coolant.fmt()} °C", "Batterie HT" to "${s.hvTempMax.fmt()} °C", "Charge HT" to "${s.soc.fmt()} %")
        StatRow("Air admission" to "${s.intake.fmt()} °C", "Circuit 12 V" to "${s.volts12.fmt(1)} V", "Puissance HT" to "${s.hvPower.fmt(0, true)} kW")
    }
}

@Composable
private fun TripPage(model: AppModel) = Page("Trajet en cours") {
    val t = model.summary
    val r = model.trip
    Card {
        StatRow("Distance" to "${t.distanceKm.fmt(1)} km", "Durée" to t.durationS.asDuration())
        StatRow("En mouvement" to t.movingS.asDuration(), "À l'arrêt" to t.stoppedS.asDuration())
    }
    Card("Vitesse") {
        StatRow("Moyenne sans les arrêts" to "${t.avgMovingKmh.fmt(0)} km/h", "Moyenne avec les arrêts" to "${t.avgTotalKmh.fmt(0)} km/h")
        StatRow("Maximum" to "${t.maxKmh.fmt(0)} km/h", "Minimum en roulant" to "${t.minMovingKmh.fmt(0)} km/h")
        SpeedChart(model)
        Note("Trois dernières minutes, graduées de 0 à 130 km/h.")
    }
    Card("Hybride") {
        StatRow("Part en électrique" to "${t.evShare.fmt()} %", "Distance électrique" to "${t.evKm.fmt(1)} km")
        StatRow("Démarrages moteur" to "${t.engineStarts}", "Moteur au ralenti" to t.idleS.asDuration())
    }
    Card("Températures (min / moyenne / max)") {
        for ((name, x) in listOf("Eau moteur" to r.coolant, "Air admission" to r.intake, "Batterie HT" to r.hvTemp))
            Stat(name, "${x.min.fmt()} / ${x.avg.fmt()} / ${x.max.fmt()} °C")
    }
    BigButton("Démarrer un nouveau trajet", Modifier.fillMaxWidth()) { model.newTrip() }
}

@Composable
private fun SpeedChart(model: AppModel) {
    val p = LocalPalette.current
    val data = model.speedHistory.toList()
    Canvas(Modifier.fillMaxWidth().height(130.dp).semantics { contentDescription = "Courbe de vitesse des trois dernières minutes" }) {
        for (v in listOf(0f, 50f, 100f)) {
            val y = size.height * (1 - v / 130f)
            drawLine(p.lineC, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        if (data.size > 1) {
            val path = Path()
            data.forEachIndexed { i, v ->
                val x = size.width * i / (data.size - 1)
                val y = size.height * (1 - (v / 130f).coerceIn(0f, 1f))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, p.evC, style = Stroke(2.5.dp.toPx()))
        }
    }
}

@Composable
private fun FuelPage(model: AppModel) = Page("Suivi E85") {
    val p = LocalPalette.current
    val total = model.totalTrim
    val level = total?.let { FuelTrimMonitor.level(it, model.usualTrim) }
    val color = when (level) { AlertLevel.RED -> p.alarmC; AlertLevel.ORANGE -> p.warnC; AlertLevel.OK -> p.regenC; null -> p.dimC }
    Card("Correction de carburant") {
        Text("${total.fmt(1, true)} %", color = color, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 52.sp)
        StatRow("Lente (LTFT)" to "${model.state.ltft.fmt(1, true)} %", "Rapide (STFT)" to "${model.state.stft.fmt(1, true)} %")
        Note("L'éthanol demande plus de carburant que l'essence. Ce chiffre montre ce que ta Prius ajoute d'elle-même pour compenser.")
    }
    Card("Relevé fiable") {
        if (model.missing.isEmpty()) Note("Conditions réunies : tu peux enregistrer.", p.regenC)
        else model.missing.forEach { Note("• $it") }
        BigButton("Enregistrer ce relevé", Modifier.fillMaxWidth(), enabled = model.missing.isEmpty(), primary = true) { model.saveReading() }
        val usual = model.usualTrim
        when {
            usual != null -> Note("Valeur habituelle : ${usual.fmt(1, true)} % (${model.readings.size} relevés). Alerte orange à +5 points, rouge à +10 points ou dès +30 % au total.")
            else -> Note("${model.readings.size} relevé(s) sur 3 pour connaître ta valeur habituelle.")
        }
        if (model.readings.isNotEmpty()) BigButton("Effacer les relevés de démo", Modifier.fillMaxWidth()) { model.clearReadings() }
    }
    Card("Valeur attendue selon le plein") {
        val share = model.e85Share / 100.0
        Note("${model.e85Share} % d'E85, le reste en SP95-E10")
        Slider(
            value = model.e85Share.toFloat(), onValueChange = { model.chooseShare((it / 5).roundToInt() * 5) }, valueRange = 0f..100f,
            modifier = Modifier.semantics { contentDescription = "Part d'E85 dans le réservoir" },
        )
        Stat("Correction théorique", "${FuelTrimMonitor.expectedExtraFuel(share, 0.65).fmt(0, true)} à ${FuelTrimMonitor.expectedExtraFuel(share, 0.85).fmt(0, true)} %")
        Note("Calcul théorique : l'E85 contient plus ou moins d'éthanol selon la saison.")
    }
}

@Composable
private fun BatteryPage(model: AppModel) = Page("Batterie hybride") {
    val s = model.state
    Card {
        StatRow("Charge" to "${s.soc.fmt()} %", "Puissance" to "${s.hvPower.fmt(1, true)} kW", "Écart blocs" to "${s.blockDelta.fmt(2)} V")
        StatRow(*s.hvTemps.mapIndexed { i, t -> "Sonde TB${i + 1}" to "${t.fmt(1)} °C" }.toTypedArray())
    }
    Card("Les 14 blocs") {
        BlockChart(s.blocks)
        val low = s.blocks.indices.minByOrNull { s.blocks[it] }
        if (low != null) Note("Le plus bas : bloc ${low + 1} à ${s.blocks[low].fmt(2)} V. Un bloc qui décroche toujours à l'accélération est souvent le premier à fatiguer.")
    }
    Card("Ventilateur (simulation)") {
        Choice(listOf("Auto", "1", "2", "3", "4", "5", "6"), model.fanRequest) { model.chooseFan(it) }
        Note("Vitesse actuelle : ${s.fanLevel ?: "--"} sur 6. Rien n'est envoyé à la voiture dans cette version.")
        if (model.fanRequest != 0) BigButton("Rendre la main à l'ECU", Modifier.fillMaxWidth(), primary = true) { model.chooseFan(0) }
    }
}

@Composable
private fun BlockChart(blocks: List<Double>) {
    val p = LocalPalette.current
    if (blocks.isEmpty()) return
    val lo = blocks.min(); val hi = blocks.max()
    Canvas(Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = "Tension des 14 blocs, de ${lo.fmt(2)} à ${hi.fmt(2)} volts" }) {
        val gap = 5.dp.toPx(); val w = (size.width - gap * (blocks.size - 1)) / blocks.size
        // Échelle zoomée autour de la moyenne pour rendre les petits écarts visibles.
        val mid = blocks.average()
        blocks.forEachIndexed { i, v ->
            val h = size.height * (0.6 + (v - mid) * 1.6).coerceIn(0.05, 1.0).toFloat()
            drawRoundRect(if (v == lo) p.warnC else p.evC, Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(3.dp.toPx()))
        }
    }
    Row(Modifier.fillMaxWidth()) {
        for (i in 1..blocks.size) Text("$i", Modifier.weight(1f), color = p.dimC, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
    Note("Barres zoomées : elles montrent les écarts, pas la tension totale.")
}

@Composable
private fun SettingsPage(model: AppModel) = Page("Réglages") {
    Card("Affichage") {
        Note("Orientation de l'écran")
        Choice(ScreenLock.entries.map { it.label }, model.lock.ordinal) { model.chooseLock(ScreenLock.entries[it]) }
        Toggle("Mode nuit", "Couleurs moins lumineuses", model.night, model::chooseNight)
        Toggle("HUD miroir", "Inverse le compteur pour le refléter dans le pare-brise", model.hud) { model.hud = it }
    }
    Card("Alertes") {
        Toggle("Annonces vocales", "Surchauffe, 12 V faible, correction E85", model.voice, model::chooseVoice)
    }
    Card("Trajet") {
        Note("La voiture roule à partir de")
        Choice(listOf("> 0 km/h", "> 1 km/h", "> 2 km/h"), model.movingAbove) { model.chooseMovingAbove(it) }
        Note("Changer ce réglage démarre un nouveau trajet.")
    }
    Card("Démo") {
        Toggle("Simuler une surchauffe", "Fait monter la batterie HT pour essayer l'alerte", model.overheat, model::chooseOverheat)
    }
    Note("Version ${BuildConfig.VERSION_NAME}")
}
