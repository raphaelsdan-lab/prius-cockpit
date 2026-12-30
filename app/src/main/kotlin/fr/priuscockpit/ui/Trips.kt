package fr.priuscockpit.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fr.priuscockpit.AppModel
import fr.priuscockpit.Store
import fr.priuscockpit.core.Track
import fr.priuscockpit.core.TripLog
import fr.priuscockpit.core.VehicleState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

fun date(ms: Long, pattern: String = "EEEE d MMMM, HH:mm"): String =
    SimpleDateFormat(pattern, Locale.FRANCE).format(Date(ms)).replaceFirstChar { it.uppercase() }

@Composable
fun TripsPage(model: AppModel) = Page("Trajets") {
    val p = LocalPalette.current
    val t = model.summary
    val r = model.session.recorder
    Card(if (model.live) "Trajet en cours" else "Trajet en cours (démo)") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Distance", "${t.distanceKm.fmt(1)} km", Modifier.weight(1f), size = 34)
            Stat("Moyenne en roulant", "${t.avgMovingKmh.fmt()} km/h", Modifier.weight(1f), size = 34)
        }
        StatRow("En mouvement" to t.movingS.asDuration(), "À l'arrêt" to t.stoppedS.asDuration())
        StatRow("Vitesse max" to "${t.maxKmh.fmt()} km/h", "Vitesse min en roulant" to "${t.minMovingKmh.fmt()} km/h")
        Chart(model.speedHistory.toList(), 0.0, 130.0, listOf(0, 50, 100), p.chargeC, "Vitesse des trois dernières minutes")
        Note("Vitesse des trois dernières minutes. Moyenne avec les arrêts : ${t.avgTotalKmh.fmt()} km/h.")
        BigButton("Terminer et enregistrer", Modifier.fillMaxWidth(), primary = true, enabled = t.distanceKm > 0.05) { model.finishTrip() }
        BigButton("Recommencer sans enregistrer", Modifier.fillMaxWidth()) { model.restartTrip() }
    }
    Card("Hybride") {
        EvShare(t.evShare)
        StatRow("Roulé en électrique" to "${t.evShare.fmt()} %", "Soit" to "${t.evKm.fmt(1)} km")
        StatRow("Récupéré au freinage" to "${(t.recoveredKwh * 1000).fmt()} Wh", "Démarrages moteur" to "${t.engineStarts}")
        Note("La part électrique est la distance parcourue moteur thermique éteint.")
    }
    Card("Pédales en direct") {
        val x = model.telemetry.toList()
        val s = model.state
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Gaz", "${s.accel.fmt()} %", Modifier.weight(1f), p.regenC)
            Stat("Frein", "${s.brakePercent.fmt()} %", Modifier.weight(1f), if (s.padsActive) p.alarmC else p.chargeC)
            Stat("Volant", "${s.steering?.let { kotlin.math.abs(it) }.fmt()}°", Modifier.weight(1f))
        }
        Chart(x.map { it.first }, 0.0, 100.0, listOf(0, 50, 100), p.regenC, "Pédales des dernières secondes", 140, extra = listOf(x.map { it.second } to p.chargeC, x.map { it.third } to p.alarmC))
        Note("Vert : gaz. Bleu : freinage électrique. Rouge : disques. 100 % de frein correspond au maximum que le capteur sait mesurer.")
        val limit = model.padThreshold
        Note(
            if (limit == null) "En roulant, un trait blanc sur la barre de frein montre où les disques prennent le relais."
            else if (limit < 1) "Sous 8 km/h, seuls les disques freinent."
            else "À cette vitesse, le freinage est tout électrique jusqu'à ${limit.fmt()} % d'appui. Au-delà, les disques complètent.",
        )
        StatRow("Freinage sans user les plaquettes" to "${t.electricBraking.fmt()} %")
    }
    Card("Launch control") {
        val last = model.lastLaunch
        if (last != null) StatRow("0 à 50" to (last.to50?.let { "${it.fmt(1)} s" } ?: "--"), "0 à 100" to (last.to100?.let { "${it.fmt(1)} s" } ?: "--"), "G max" to last.gMax.fmt(2))
        if (model.best50 != null) Note("Tes meilleurs temps : 0 à 50 en ${model.best50?.toDouble().fmt(1)} s, 0 à 100 en ${model.best100?.toDouble().fmt(1)} s.")
        Note("À l'arrêt, frein appuyé à fond puis accélérateur : dès que le moteur monte en régime, le compteur passe en LAUNCH CONTROL. Au vert, lâche le frein.")
        Note("Route fermée uniquement, moteur chaud, 5 secondes de maintien maximum et pas plusieurs fois de suite : la transmission et les freins chauffent.", LocalPalette.current.warnC)
        if (!model.live) BigButton("Voir la démonstration", Modifier.fillMaxWidth(), primary = true) { model.demoLaunch() }
    }
    Card("Chronos automatiques") {
        val s = model.session.sprints
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf("0 à 50", "0 à 100", "80 à 120").forEachIndexed { i, n ->
                Stat(n, s[i].best?.let { "${it.fmt(1)} s" } ?: "--", Modifier.weight(1f))
            }
        }
        Note("Meilleur temps du trajet. Précision d'environ 0,2 s. À essayer seulement où c'est autorisé et sans danger.")
    }
    Card("Pendant ce trajet") {
        for ((n, x, u) in listOf(Triple("Temp. moteur", r.coolant, "°C"), Triple("Temp. batterie", r.hvTemp, "°C"), Triple("Air d'admission", r.intake, "°C")))
            Stat("$n (min / moyenne / max)", "${x.min.fmt()} / ${x.avg.fmt()} / ${x.max.fmt()} $u", size = 20)
        StatRow("Correction E85 moyenne" to "${r.ltft.avg.fmt(1, true)} %", "12 V minimum" to "${r.volts12.min.fmt(1)} V")
        StatRow("G maximum" to "${model.gPeak.fmt(2)} G", "Moteur au ralenti" to t.idleS.asDuration())
    }
    Big("Historique", size = 22)
    if (model.savedTrips.isEmpty()) Note("Aucun trajet enregistré. Une fois ta Prius connectée, ils s'enregistrent tout seuls.")
    for (x in model.savedTrips) OpenRow(
        date(x.startMs) + if (x.demo) " (démo)" else "",
        "${x.movingS.asDuration()} en roulant, ${x.avgMovingKmh.fmt()} km/h de moyenne, ${x.evShare.fmt()} % électrique",
        { model.showTrip(x.startMs) }, trailing = "${x.distanceKm.fmt(1)} km",
    )
}

@Composable
private fun EvShare(share: Double?) {
    val p = LocalPalette.current
    if (share != null) Bar((share / 100).toFloat(), p.regenC, track = p.engineC)
}

@Composable
fun TripDetail(model: AppModel, t: TripLog) = Page(date(t.startMs, "d MMMM, HH:mm"), onBack = { model.openTrip = null }) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var cursor by remember { mutableFloatStateOf(0.5f) }
    var confirm by remember { mutableStateOf(false) }
    Card {
        StatRow("Distance" to "${t.distanceKm.fmt(1)} km", "En mouvement" to t.movingS.asDuration())
        StatRow("Moyenne en roulant" to "${t.avgMovingKmh.fmt()} km/h", "Moyenne avec arrêts" to "${t.avgTotalKmh.fmt()} km/h")
        StatRow("Vitesse max" to "${t.maxKmh.fmt()} km/h", "À l'arrêt" to t.stoppedS.asDuration())
        EvShare(t.evShare)
        StatRow("Électrique" to "${t.evShare.fmt()} %", "Démarrages moteur" to "${t.engineStarts}")
    }
    if (t.rows.size > 1) Card("Courbes") {
        val at = (cursor * (t.rows.size - 1)).roundToInt()
        Note("Glisse le doigt sur une courbe pour lire toutes les valeurs au même instant : ${(t.rows[at].first() ?: 0.0).asDuration()} après le départ.")
        val rpm = t.column(Track.RPM)
        val ev = t.column(Track.SPEED).mapIndexed { i, v -> (v ?: 0.0) > 0 && rpm[i] == 0.0 }
        for ((track, color) in listOf(Track.SPEED to p.chargeC, Track.COOLANT to p.engineC, Track.HV_TEMP to p.warnC, Track.SOC to p.regenC, Track.LTFT to p.evC)) {
            val v = t.column(track)
            val known = v.filterNotNull()
            if (known.isEmpty()) continue
            Stat("${track.label} (${track.unit})", v[at].fmt(if (track == Track.LTFT) 1 else 0), color = color, size = 22)
            var lo = floor(known.min() / 10) * 10
            var hi = ceil(known.max() / 10) * 10
            if (track == Track.SPEED) lo = 0.0
            if (track == Track.SPEED) hi = ceil(known.max() / 20) * 20
            if (hi - lo < 10) hi = lo + 10
            Chart(v, lo, hi, listOf(lo.toInt(), ((lo + hi) / 2).toInt()), color, "Courbe ${track.label}", 96, cursor, { cursor = it }, if (track == Track.SPEED) ev else null)
            if (track == Track.SPEED) Note("Zones vertes : moteur thermique éteint.")
        }
    }
    val gas = t.column(Track.ACCEL)
    if (gas.any { it != null }) Card("Pédales du trajet") {
        fun pct(x: Track) = t.column(x).map { it?.let { n -> n / VehicleState.BRAKE_FULL * 100 } }
        Chart(gas, 0.0, 100.0, listOf(0, 50, 100), p.regenC, "Pédales du trajet", 150, cursor, { cursor = it }, extra = listOf(pct(Track.BRAKE_REGEN) to p.chargeC, pct(Track.BRAKE_PADS) to p.alarmC))
        Note("Vert : gaz. Bleu : freinage électrique. Rouge : disques. Une mesure par seconde.")
    }
    BigButton("Partager en CSV (Excel)", Modifier.fillMaxWidth(), primary = true) {
        Store.shareFile(context, "trajet-${date(t.startMs, "yyyy-MM-dd-HHmm")}.csv", t.toCsv(), "text/csv")
    }
    BigButton(if (confirm) "Confirmer la suppression" else "Supprimer ce trajet", Modifier.fillMaxWidth(), danger = confirm) {
        if (confirm) model.deleteTrip(t.startMs) else confirm = true
    }
}
