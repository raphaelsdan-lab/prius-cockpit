package fr.priuscockpit.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.priuscockpit.AppModel
import fr.priuscockpit.core.AlertLevel
import fr.priuscockpit.core.FuelTrimMonitor
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun EnginePage(model: AppModel) = Page("Moteur et E85") {
    val p = LocalPalette.current
    val s = model.state
    val total = model.totalTrim
    val level = total?.let { FuelTrimMonitor.level(it, model.usualTrim) }
    val color = when (level) { AlertLevel.RED -> p.alarmC; AlertLevel.ORANGE -> p.warnC; AlertLevel.OK -> p.regenC; null -> p.dimC }
    Card("Correction E85") {
        Big("${total.fmt(1, true)} %", color, 52)
        TrimScale(total, model.e85Share / 100.0)
        Note(
            when (level) {
                AlertLevel.RED -> "Trop élevée : remets du SP95-E10 au prochain plein et lis les codes défaut."
                AlertLevel.ORANGE -> "À surveiller : plus haut que d'habitude."
                AlertLevel.OK -> "Normal. C'est le carburant que ta Prius ajoute d'elle-même pour compenser l'éthanol."
                null -> "En attente d'une mesure."
            },
        )
        StatRow("Lente (LTFT)" to "${s.ltft.fmt(1, true)} %", "Rapide (STFT)" to "${s.stft.fmt(1, true)} %")
    }
    Card("Moteur") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Meter("Température", s.coolant, "°C", 20.0, 110.0, heatColor(s.coolant, 98.0, 104.0), Modifier.weight(1f))
            Meter("Charge moteur", s.load, "%", 0.0, 100.0, p.engineC, Modifier.weight(1f))
        }
        s.coolant?.let { Note(if (it < 60) "Moteur froid : roule en douceur." else if (it < 80) "Moteur en chauffe." else if (it < 98) "Moteur à bonne température." else "Moteur très chaud.") }
        StatRow("Régime" to "${s.rpm.fmt()} tr/min", "Air d'admission" to "${s.intake.fmt()} °C")
        StatRow("Conso instantanée" to "${model.litresPer100.fmt(1)} L/100", "Débit d'air" to "${s.maf.fmt(1)} g/s")
        Note("Consommation estimée d'après l'air avalé et ton mélange E85.")
    }
    Card("Batterie 12 V") {
        val v = s.volts12
        Meter("Tension", v, "V", 11.0, 15.0, if ((v ?: 14.0) < 12.0) p.alarmC else p.regenC, decimals = 1)
        Note(
            if (v == null) "En attente d'une mesure."
            else if (v >= 13.2) "La voiture recharge la batterie 12 V : normal en READY."
            else if (v >= 12.4) "Batterie au repos, bien chargée."
            else if (v >= 12.0) "Batterie un peu basse au repos."
            else "Batterie faible : évite de laisser le contact sans READY.",
        )
    }
    Card("Relevé fiable") {
        if (model.missing.isEmpty()) Note("Conditions réunies : tu peux enregistrer.", p.regenC)
        else { Note("Il manque :"); model.missing.forEach { Note("• $it") } }
        BigButton("Enregistrer ce relevé", Modifier.fillMaxWidth(), enabled = model.missing.isEmpty(), primary = true) { model.saveReading() }
        val usual = model.usualTrim
        Note(
            if (usual != null) "Ta valeur habituelle : ${usual.fmt(1, true)} % (${model.readings.size} relevés). Alerte orange à +5 points, rouge à +10 points ou dès +30 % au total."
            else "${model.readings.size} relevé(s) sur 3 pour connaître ta valeur habituelle.",
        )
        if (model.readings.size > 1) Chart(model.readings.map { it }, 0.0, 40.0, listOf(0, 20), p.chargeC, "Évolution des relevés", 100)
        if (model.readings.isNotEmpty()) BigButton("Effacer les relevés", Modifier.fillMaxWidth()) { model.clearReadings() }
    }
    Card("Mélange dans le réservoir") {
        val share = model.e85Share / 100.0
        Big("${model.e85Share} % E85 / ${100 - model.e85Share} % SP95-E10", size = 20)
        Slider(
            value = model.e85Share.toFloat(), onValueChange = { model.chooseShare((it / 5).roundToInt() * 5) }, valueRange = 0f..100f,
            colors = SliderDefaults.colors(thumbColor = p.inkC, activeTrackColor = p.chargeC, inactiveTrackColor = p.lineC),
            modifier = Modifier.semantics { contentDescription = "Part d'E85 dans le réservoir" },
        )
        Note("Correction théorique : ${FuelTrimMonitor.expectedExtraFuel(share, 0.65).fmt(0, true)} à ${FuelTrimMonitor.expectedExtraFuel(share, 0.85).fmt(0, true)} %, selon la teneur en éthanol de la saison.")
    }
}

/** Échelle de 0 à 40 % : zone théorique du mélange en bleu, seuil d'alerte en rouge, valeur actuelle en blanc. */
@Composable
private fun TrimScale(total: Double?, share: Double) {
    val p = LocalPalette.current
    val lo = FuelTrimMonitor.expectedExtraFuel(share, 0.65); val hi = FuelTrimMonitor.expectedExtraFuel(share, 0.85)
    Canvas(Modifier.fillMaxWidth().height(22.dp).semantics { contentDescription = "Correction de ${total.fmt(1)} pour cent, zone attendue de ${lo.fmt()} à ${hi.fmt()}" }) {
        fun x(v: Double) = (size.width * (v / 40).coerceIn(0.0, 1.0)).toFloat()
        val h = 8.dp.toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2)
        drawRoundRect(p.lineC, Offset(0f, y), Size(size.width, h), r)
        drawRoundRect(p.alarmC.copy(alpha = 0.6f), Offset(x(30.0), y), Size(size.width - x(30.0), h), r)
        drawRoundRect(p.chargeC, Offset(x(lo), y), Size((x(hi) - x(lo)).coerceAtLeast(h), h), r)
        if (total != null) drawRoundRect(p.inkC, Offset(x(total) - 2.5.dp.toPx(), 0f), Size(5.dp.toPx(), size.height), CornerRadius(3.dp.toPx()))
    }
    Note("Bleu : zone attendue pour ton mélange. Rouge : à partir de +30 %.")
}

@Composable
fun BatteryPage(model: AppModel) = Page("Batterie hybride") {
    val p = LocalPalette.current
    val s = model.state
    val r = model.session.recorder
    Card {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ChargeMeter(s.soc, s.chargeBars, Modifier.weight(1f))
            Meter("Température", s.hvTempMax, "°C", 10.0, 55.0, heatColor(s.hvTempMax, 40.0, 45.0), Modifier.weight(1f))
        }
        val hp = s.hvPower.hp()
        StatRow((if ((hp ?: 0.0) < -0.5) "Recharge" else "Puissance fournie") to "${hp?.let { abs(it) }.fmt()} ch", "Tension totale" to "${s.blocks.takeIf { it.isNotEmpty() }?.sum().fmt()} V")
        StatRow("Charge min / max" to "${r.soc.min.fmt()} / ${r.soc.max.fmt()} %", "Temp. min / max" to "${r.hvTemp.min.fmt()} / ${r.hvTemp.max.fmt()} °C")
        Note("Le pourcentage est la charge réelle. Les 8 crans suivent l'écran de la Prius : 1 cran vers 40 %, 8 crans vers 80 %, car elle reste dans cette plage pour ménager la batterie.")
        if (model.live) Note("Vérification : l'app affiche ${s.chargeBars ?: "--"} crans, code reçu de la voiture : ${model.screenCode ?: "pas encore lu, attends à l'arrêt"}.")
    }
    Card("Les 14 blocs") {
        if (s.blocks.isEmpty()) Note("En attente des tensions de la batterie.")
        else {
            BlockChart(s.blocks)
            StatRow("Écart actuel" to "${s.blockDelta.fmt(2)} V", "Écart maximum" to "${r.blockDelta.max.fmt(2)} V")
            val low = s.blocks.indices.minBy { s.blocks[it] }
            Note("Le plus bas : bloc ${low + 1} à ${s.blocks[low].fmt(2)} V. Un bloc qui décroche toujours à l'accélération est souvent le premier à fatiguer.")
        }
    }
    if (s.resistances.isNotEmpty()) Card("Santé des blocs") {
        val lo = s.resistances.min(); val hi = s.resistances.max()
        StatRow("Résistance interne" to "${s.resistances.average().fmt()} mΩ", "Mini / maxi" to "${lo.fmt()} / ${hi.fmt()} mΩ")
        Note(if (hi - lo <= 4) "Les 14 blocs vieillissent au même rythme : bon signe." else "Le bloc ${s.resistances.indexOf(hi) + 1} résiste plus que les autres : à surveiller.", if (hi - lo <= 4) p.regenC else p.warnC)
        Note("Mesurée par la voiture. Plus elle monte avec le temps, plus la batterie est fatiguée.")
    }
    Card("Température") {
        Chart(model.hvTempHistory.toList(), 0.0, 60.0, listOf(0, 20, 40), p.engineC, "Température de la batterie sur trois minutes")
        Note("Trois dernières minutes. Au-delà de 40 °C, la batterie s'use plus vite.")
        if (s.hvTemps.isNotEmpty()) StatRow(*s.hvTemps.mapIndexed { i, t -> "Sonde ${i + 1}" to "${t.fmt(1)} °C" }.toTypedArray())
    }
    Card("Moteurs électriques") {
        if (s.driveTemps.size < 4) Note("En attente des températures.")
        else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Meter("Moteur 1", s.driveTemps[0], "°C", 20.0, 150.0, heatColor(s.driveTemps[0], 110.0, 140.0), Modifier.weight(1f))
                Meter("Moteur 2", s.driveTemps[1], "°C", 20.0, 150.0, heatColor(s.driveTemps[1], 110.0, 140.0), Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Meter("Onduleur 1", s.driveTemps[2], "°C", 20.0, 110.0, heatColor(s.driveTemps[2], 80.0, 95.0), Modifier.weight(1f))
                Meter("Onduleur 2", s.driveTemps[3], "°C", 20.0, 110.0, heatColor(s.driveTemps[3], 80.0, 95.0), Modifier.weight(1f))
            }
        }
    }
    Card("Ventilateur") {
        StatRow("Vitesse actuelle" to "${s.fanLevel ?: "--"} sur 6")
        if (model.live) Note("La voiture le gère seule. Le pilotage manuel arrivera quand la commande aura été vérifiée sur ta Prius, à l'arrêt.")
        else {
            Choice(listOf("Auto", "1", "2", "3", "4", "5", "6"), model.fanRequest) { model.chooseFan(it) }
            Note("Simulation : rien n'est envoyé à une voiture.")
        }
    }
}

@Composable
private fun BlockChart(blocks: List<Double>) {
    val p = LocalPalette.current
    val lo = blocks.min(); val hi = blocks.max(); val mid = blocks.average()
    Canvas(Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = "Tension des 14 blocs, de ${lo.fmt(2)} à ${hi.fmt(2)} volts" }) {
        val gap = 5.dp.toPx(); val w = (size.width - gap * (blocks.size - 1)) / blocks.size
        blocks.forEachIndexed { i, v ->
            // Échelle zoomée autour de la moyenne pour rendre les petits écarts visibles.
            val h = size.height * (0.75 + (v - mid) * 1.6).coerceIn(0.05, 1.0).toFloat()
            drawRoundRect(if (v == lo) p.warnC else p.chargeC, Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(3.dp.toPx()))
        }
    }
    Row(Modifier.fillMaxWidth()) {
        for (i in 1..blocks.size) Text("$i", Modifier.weight(1f), color = p.dimC, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
    Note("Barres zoomées : elles montrent les écarts, pas la tension totale.")
}
