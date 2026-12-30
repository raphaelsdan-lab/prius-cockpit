package fr.priuscockpit.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.priuscockpit.AppModel
import fr.priuscockpit.LinkState
import fr.priuscockpit.R
import fr.priuscockpit.ScreenLock
import fr.priuscockpit.SubPage
import fr.priuscockpit.core.CockpitRenderer
import fr.priuscockpit.core.RangeStat

private val tabs = listOf(
    "Compteur" to R.drawable.ic_gauge, "Trajets" to R.drawable.ic_trip, "Moteur" to R.drawable.ic_fuel,
    "Batterie" to R.drawable.ic_battery, "Plus" to R.drawable.ic_more,
)

@Composable
fun PortraitApp(model: AppModel) {
    val p = LocalPalette.current
    val deeper = model.sub != null || model.openTrip != null
    BackHandler(deeper || model.tab != 0) {
        if (model.openTrip != null) model.openTrip = null else if (model.sub != null) model.sub = null else model.tab = 0
    }
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        model.alert?.let {
            Text(
                it, Modifier.fillMaxWidth().background(p.alarmC).padding(12.dp),
                color = Color.Black, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 18.sp, textAlign = TextAlign.Center,
            )
        }
        Box(Modifier.weight(1f)) {
            val trip = model.openTrip
            // La clé remet la page en haut quand on change d'écran.
            key(model.tab, model.sub, trip?.startMs) {
                when (model.tab) {
                    0 -> DashboardPage(model)
                    1 -> if (trip != null) TripDetail(model, trip) else TripsPage(model)
                    2 -> EnginePage(model)
                    3 -> BatteryPage(model)
                    else -> MorePage(model)
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(Panel)) {
            tabs.forEachIndexed { i, (name, icon) ->
                val on = model.tab == i
                Column(
                    Modifier.weight(1f).selectable(selected = on, role = Role.Tab) {
                        model.sub = null; model.openTrip = null; model.tab = i
                    }.heightIn(min = 64.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(Modifier.fillMaxWidth().height(3.dp).background(if (on) p.chargeC else Color.Transparent))
                    Icon(painterResource(icon), null, Modifier.size(26.dp), tint = if (on) p.chargeC else p.dimC)
                    Text(name, color = if (on) p.inkC else p.dimC, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = with(LocalDensity.current) { 14.dp.toSp() }, maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun linkColor(s: LinkState): Color {
    val p = LocalPalette.current
    return when (s) { LinkState.LIVE -> p.regenC; LinkState.LOST -> p.alarmC; else -> p.warnC }
}

@Composable
private fun DashboardPage(model: AppModel) = Page("Prius Cockpit") {
    val p = LocalPalette.current
    val s = model.state
    val r = model.session.recorder
    OpenRow(
        model.linkState.label,
        when (model.linkState) {
            LinkState.DEMO -> if (model.savedName == null) "Valeurs simulées. Touche ici pour connecter ta Prius." else "Valeurs simulées. Touche ici pour te reconnecter."
            LinkState.LIVE -> "${model.stats.latencyMs} ms, ${model.stats.perSecond.fmt()} lectures par seconde"
            else -> model.linkMessage
        },
        { model.tab = 4; model.sub = SubPage.CONNECTION }, leading = { Dot(linkColor(model.linkState)) },
    )
    Gauge(model, full = false, modifier = Modifier.fillMaxWidth().aspectRatio(1.18f))
    BigButton("Ouvrir le compteur plein écran", Modifier.fillMaxWidth(), primary = true) { model.chooseLock(ScreenLock.LANDSCAPE) }
    Card {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Meter("Temp. moteur", s.coolant, "°C", 20.0, 110.0, heatColor(s.coolant, 98.0, 104.0), Modifier.weight(1f))
            Meter("Temp. batterie", s.hvTempMax, "°C", 10.0, 55.0, heatColor(s.hvTempMax, 40.0, 45.0), Modifier.weight(1f))
            Meter("Charge", s.soc, "%", 40.0, 80.0, p.chargeC, Modifier.weight(1f))
        }
    }
    Card("Tous les capteurs") {
        SensorRow("", "Actuel", "Min", "Max", header = true)
        Sensor("Vitesse", "km/h", s.speed, r.speed)
        Sensor("Régime moteur", "tr/min", s.rpm, r.rpm)
        Sensor("Charge moteur", "%", s.load, r.load)
        Sensor("Temp. moteur", "°C", s.coolant, r.coolant)
        Sensor("Air d'admission", "°C", s.intake, r.intake)
        Sensor("Circuit 12 V", "V", s.volts12, r.volts12, 1)
        Sensor("Temp. batterie", "°C", s.hvTempMax, r.hvTemp)
        Sensor("Charge batterie", "%", s.soc, r.soc)
        Sensor("Puissance batterie", "ch", s.hvPower.hp(), r.hvPower, scale = CockpitRenderer.KW_TO_HP)
        Sensor("Écart entre blocs", "V", s.blockDelta, r.blockDelta, 2)
        Note("Min et max depuis le début du trajet. « -- » : capteur absent ou pas encore lu.")
    }
}

@Composable
fun heatColor(v: Double?, warn: Double, alarm: Double): Color {
    val p = LocalPalette.current
    return if (v == null) p.dimC else if (v >= alarm) p.alarmC else if (v >= warn) p.warnC else p.regenC
}

fun Double?.hp() = this?.times(CockpitRenderer.KW_TO_HP)

@Composable
private fun Sensor(name: String, unit: String, now: Double?, range: RangeStat, decimals: Int = 0, scale: Double = 1.0) =
    SensorRow("$name ($unit)", now.fmt(decimals), range.min?.times(scale).fmt(decimals), range.max?.times(scale).fmt(decimals))

@Composable
private fun SensorRow(name: String, now: String, min: String, max: String, header: Boolean = false) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(3.1f), color = p.dimC, fontSize = 15.sp, lineHeight = 19.sp)
        listOf(now, min, max).forEachIndexed { i, v ->
            Text(
                v, Modifier.weight(1f), color = if (header || i > 0) p.dimC else p.inkC, textAlign = TextAlign.End, maxLines = 1,
                fontFamily = Saira, fontWeight = if (i == 0 && !header) FontWeight.Bold else FontWeight.Medium, fontSize = if (header) 14.sp else 18.sp,
            )
        }
    }
}
