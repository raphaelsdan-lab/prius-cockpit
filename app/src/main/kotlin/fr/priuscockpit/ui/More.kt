package fr.priuscockpit.ui

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.priuscockpit.AppModel
import fr.priuscockpit.BleElm
import fr.priuscockpit.BuildConfig
import fr.priuscockpit.FoundDevice
import fr.priuscockpit.LinkState
import fr.priuscockpit.ScreenLock
import fr.priuscockpit.Store
import fr.priuscockpit.SubPage
import fr.priuscockpit.bluetoothPermissions
import fr.priuscockpit.canUseBluetooth
import fr.priuscockpit.core.Dtc
import fr.priuscockpit.core.Fill
import fr.priuscockpit.core.FuelLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun MorePage(model: AppModel, sub: SubPage?) {
    when (sub) {
        SubPage.CONNECTION -> ConnectionPage(model)
        SubPage.DIAGNOSTIC -> if (model.driving) ParkedOnly(model, sub) else DiagnosticPage(model)
        SubPage.TERMINAL -> if (model.driving) ParkedOnly(model, sub) else TerminalPage(model)
        SubPage.FILLS -> FillsPage(model)
        SubPage.SETTINGS -> SettingsPage(model)
        null -> Page("Plus") {
            fun open(s: SubPage): () -> Unit = { model.sub = s }
            OpenRow("Connexion", model.linkState.label, open(SubPage.CONNECTION), leading = { Dot(linkColor(model.linkState), model.linkState == LinkState.CONNECTING) })
            OpenRow("Diagnostic", "Lire les codes défaut, expliqués en français", open(SubPage.DIAGNOSTIC))
            OpenRow("Journal des pleins", if (model.fills.isEmpty()) "Suivre la conso et le coût réels" else "${model.fills.size} plein(s) enregistré(s)", open(SubPage.FILLS))
            OpenRow("Terminal", "Relevé complet en un bouton, commandes de lecture", open(SubPage.TERMINAL))
            OpenRow("Réglages", "Affichage, capteur de G, voix, trajets", open(SubPage.SETTINGS))
            Note("Version ${BuildConfig.VERSION_NAME}. Tes données restent sur ce téléphone.")
        }
    }
}

@Composable
private fun ParkedOnly(model: AppModel, sub: SubPage) = Page(sub.title, onBack = { model.sub = null }) {
    Card { Big("Disponible à l'arrêt", size = 20); Note("Cet écran demande de l'attention. Il se débloque quand la voiture est arrêtée.") }
}

@Composable
private fun ConnectionPage(model: AppModel) = Page("Connexion", onBack = { model.sub = null }) {
    val context = LocalContext.current
    var devices by remember { mutableStateOf(listOf<FoundDevice>()) }
    var scan by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(scan) {
        if (scan == 0) return@LaunchedEffect
        searching = true; problem = null; devices = emptyList()
        try { withTimeoutOrNull(20_000) { BleElm.scan(context).collect { devices = it } } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { problem = e.message }
        searching = false
        if (devices.isEmpty() && problem == null) problem = "Aucun appareil trouvé. Vérifie que le Vgate est branché, contact mis, et que Car Scanner est fermé."
    }
    val turnOn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (bluetoothOn(context)) scan++ else problem = "Active le Bluetooth pour chercher le Vgate."
    }
    fun begin() { if (bluetoothOn(context)) scan++ else turnOn.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (canUseBluetooth(context)) begin() else problem = "Sans l'autorisation Bluetooth, l'app ne peut pas trouver le Vgate. Tu peux l'accorder dans les réglages Android de l'app."
    }
    fun allowed(then: () -> Unit) { if (canUseBluetooth(context)) then() else ask.launch(bluetoothPermissions) }

    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Dot(linkColor(model.linkState), model.linkState == LinkState.CONNECTING); Big(model.linkState.label, size = 20)
        }
        if (model.linkMessage.isNotEmpty()) Note(model.linkMessage)
        if (model.linkState == LinkState.LIVE) {
            StatRow("Réponse" to "${model.stats.latencyMs} ms", "Lectures" to "${model.stats.perSecond.fmt()} /s", "Erreurs" to "${model.stats.errorPercent} %")
            if (model.adapter.isNotEmpty()) Note("Adaptateur : ${model.savedName ?: "Vgate"}, ${model.adapter}")
        }
        if (model.live) BigButton("Déconnecter et revenir à la démo", Modifier.fillMaxWidth()) { model.useDemo() }
        else if (model.savedName != null) BigButton("Se connecter à ${model.savedName}", Modifier.fillMaxWidth(), primary = true) { allowed { if (bluetoothOn(context)) model.connect() else begin() } }
    }
    if (!model.live) Card(if (model.savedName == null) "Premier branchement" else "Changer d'adaptateur") {
        Note("1. Contact coupé, branche le Vgate sur la prise sous le tableau de bord.")
        Note("2. Appuie deux fois sur POWER sans toucher au frein, ou démarre en READY dehors.")
        Note("3. Ferme Car Scanner s'il est ouvert, puis lance la recherche.")
        BigButton(if (searching) "Recherche…" else "Chercher mon Vgate", Modifier.fillMaxWidth(), primary = model.savedName == null, enabled = !searching) { allowed { begin() } }
        problem?.let { Note(it, LocalPalette.current.warnC) }
    }
    if (!model.live) for (d in devices.take(12)) OpenRow(
        d.name, if (d.likely) "Probablement ton Vgate" else "Autre appareil Bluetooth", { model.choose(d) },
        leading = { Dot(if (d.likely) LocalPalette.current.regenC else LocalPalette.current.lineC) },
    )
    Card {
        Toggle("Connexion automatique", "Se connecte au Vgate dès que tu ouvres l'app", model.autoConnect, model::chooseAutoConnect)
        Toggle("Volant en direct", "Écoute l'angle du volant. Coupe-le si le compteur te semble trop lent", model.steeringOn, model::chooseSteering)
        Toggle("Inverser charge et décharge", "À activer si « CHARGE » s'affiche quand tu accélères", model.invertCurrent, model::chooseInvertCurrent)
    }
}

private fun bluetoothOn(c: Context) = c.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

@Composable
private fun ToolStatus(model: AppModel) {
    model.busy?.let { Big(it, LocalPalette.current.warnC, 24) }
    model.toolMessage?.let { Note(it, LocalPalette.current.warnC) }
}

@Composable
private fun DiagnosticPage(model: AppModel) = Page("Diagnostic", onBack = { model.sub = null }) {
    val p = LocalPalette.current
    var step by remember { mutableIntStateOf(0) }
    BigButton("Lire les défauts", Modifier.fillMaxWidth(), primary = true, enabled = model.busy == null) { step = 0; model.readCodes() }
    ToolStatus(model)
    val d = model.diagnostic
    if (d == null) { if (model.toolMessage == null && model.busy == null) Note("Mets le contact, puis lance la lecture. Elle ne modifie rien dans la voiture."); return@Page }
    Codes("Défauts confirmés", d.confirmed, "Aucun défaut confirmé.")
    Codes("En attente", d.pending, "Aucun défaut en attente.", "Vus une fois, pas encore confirmés.")
    if (d.permanent != null) Codes("Permanents", d.permanent, "Aucun défaut permanent.")
    d.readiness?.let { r ->
        Card("Contrôles antipollution") {
            Note(if (r.warningLight) "Voyant moteur allumé." else "Voyant moteur éteint.", if (r.warningLight) p.alarmC else p.regenC)
            if (r.ready.isNotEmpty()) Note("Terminés : ${r.ready.joinToString(", ").lowercase()}.")
            if (r.notReady.isNotEmpty()) Note("Pas encore terminés : ${r.notReady.joinToString(", ").lowercase()}. Il faut rouler quelques jours après un effacement.")
        }
    }
    if (d.confirmed.isNotEmpty() || d.pending.isNotEmpty()) Card("Effacer les défauts") {
        Note("Éteint le voyant mais ne répare rien : le défaut reviendra si la cause est toujours là. Note les codes avant.")
        when (step) {
            0 -> BigButton("Effacer les défauts", Modifier.fillMaxWidth()) { step = 1 }
            1 -> { BigButton("Oui, j'ai noté les codes", Modifier.fillMaxWidth()) { step = 2 }; BigButton("Annuler", Modifier.fillMaxWidth()) { step = 0 } }
            else -> { BigButton("Effacer définitivement", Modifier.fillMaxWidth(), danger = true) { step = 0; model.clearCodes() }; BigButton("Annuler", Modifier.fillMaxWidth()) { step = 0 } }
        }
    }
}

@Composable
private fun Codes(title: String, codes: List<String>, empty: String, hint: String? = null) = Card(title) {
    val p = LocalPalette.current
    if (codes.isEmpty()) Note(empty, p.regenC) else if (hint != null) Note(hint)
    for (c in codes) { Big(c, p.warnC, 22); Note(Dtc.describe(c), p.inkC) }
}

@Composable
private fun TerminalPage(model: AppModel) = Page("Terminal", onBack = { model.sub = null }) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    fun send() { model.send(text); text = "" }
    Card("Relevé complet") {
        Note("Lit tout ce qu'il faut pour adapter l'app à ta Prius. Voiture à l'arrêt, sur P, frein de parking serré, contact mis. Deux minutes environ : l'app te dira quand toucher aux pédales et au volant. Il ne lit pas le numéro de série de la voiture.")
        BigButton("Lancer le relevé", Modifier.fillMaxWidth(), primary = true, enabled = model.busy == null) { model.fullReport() }
        ToolStatus(model)
        if (model.terminal.isNotEmpty()) BigButton("Partager le texte", Modifier.fillMaxWidth()) { Store.shareText(context, model.terminal.joinToString("\n")) }
    }
    Card("Journal de conduite") {
        Note("L'app garde les réponses brutes de la voiture pendant que tu roules. Partage-le après un trajet pour vérifier le frein, la vitesse et la puissance.")
        Note(if (model.rawCount == 0) "Vide pour l'instant." else "${model.rawCount} lectures gardées.")
        BigButton("Partager le journal", Modifier.fillMaxWidth(), enabled = model.rawCount > 0, primary = true) {
            Store.shareFile(context, "journal-prius-${date(System.currentTimeMillis(), "yyyy-MM-dd-HHmm")}.txt", model.rawText(), "text/plain")
        }
        if (model.rawCount > 0) BigButton("Vider le journal", Modifier.fillMaxWidth()) { model.clearRaw() }
    }
    Card("Commande manuelle") {
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Commande, par exemple 010C") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
        )
        BigButton("Envoyer", Modifier.fillMaxWidth(), enabled = text.isNotBlank() && model.busy == null) { send() }
        Note("Seules les lectures passent. Les commandes qui écrivent dans la voiture sont refusées.")
    }
    if (model.terminal.isNotEmpty()) Card("Échanges") {
        SelectionContainer { Text(model.terminal.takeLast(120).joinToString("\n"), color = LocalPalette.current.inkC, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp) }
        BigButton("Vider", Modifier.fillMaxWidth()) { model.clearTerminal() }
    }
}

@Composable
private fun FillsPage(model: AppModel) = Page("Journal des pleins", onBack = { model.sub = null }) {
    var km by rememberSaveable { mutableStateOf("") }
    var e85 by rememberSaveable { mutableStateOf("") }
    var sp by rememberSaveable { mutableStateOf("") }
    var price by rememberSaveable { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    fun num(s: String) = s.replace(',', '.').trim().toDoubleOrNull()
    val stats = FuelLog.stats(model.fills.toList())
    val known = stats.mapNotNull { it.litresPer100 }
    if (known.isNotEmpty()) Card("Moyennes") {
        StatRow("Consommation" to "${known.average().fmt(1)} L/100", "Coût" to "${stats.mapNotNull { it.eurosPer100 }.takeIf { it.isNotEmpty() }?.average().fmt(2)} €/100 km")
    }
    Card("Ajouter un plein") {
        Field("Kilométrage au compteur", km) { km = it }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Field("Litres E85", e85, Modifier.weight(1f)) { e85 = it }
            Field("Litres SP95-E10", sp, Modifier.weight(1f)) { sp = it }
        }
        Field("Prix total en € (facultatif)", price) { price = it }
        problem?.let { Note(it, LocalPalette.current.warnC) }
        BigButton("Enregistrer le plein", Modifier.fillMaxWidth(), primary = true) {
            val k = num(km)?.toInt(); val a = num(e85) ?: 0.0; val b = num(sp) ?: 0.0
            problem = when {
                k == null || k <= 0 -> "Indique le kilométrage affiché au compteur."
                a < 0 || b < 0 || a + b <= 0 -> "Indique les litres d'E85, de SP95-E10, ou des deux."
                a + b > 60 -> "Le réservoir de la Prius fait environ 45 litres : vérifie les quantités."
                model.fills.any { it.km == k } -> "Un plein existe déjà à ce kilométrage."
                else -> { model.addFill(Fill(System.currentTimeMillis(), k, a, b, num(price))); km = ""; e85 = ""; sp = ""; price = ""; null }
            }
        }
        Note("Remplis à ras à chaque fois : c'est ce qui rend la consommation juste. Le mélange de la page Moteur se met à jour tout seul.")
    }
    for (x in stats.reversed()) Card("${date(x.fill.dateMs, "d MMMM yyyy")}, ${"%,d".format(java.util.Locale.FRANCE, x.fill.km)} km") {
        StatRow("E85" to "${x.fill.e85.fmt(1)} L", "SP95-E10" to "${x.fill.sp95.fmt(1)} L", "Conso" to (x.litresPer100?.let { "${it.fmt(1)} L/100" } ?: "--"))
        BigButton("Supprimer ce plein") { model.deleteFill(x.fill) }
    }
}

@Composable
private fun Field(label: String, value: String, modifier: Modifier = Modifier.fillMaxWidth(), onChange: (String) -> Unit) =
    OutlinedTextField(value, onChange, modifier, singleLine = true, label = { Text(label) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next))

@Composable
private fun SettingsPage(model: AppModel) = Page("Réglages", onBack = { model.sub = null }) {
    Card("Affichage") {
        Note("Orientation de l'écran")
        Choice(ScreenLock.entries.map { it.label }, model.lock.ordinal) { model.chooseLock(ScreenLock.entries[it]) }
        Toggle("Mode nuit", "Couleurs moins lumineuses", model.night, model::chooseNight)
        Toggle("Animations", "Allumage du compteur, reflets, transitions entre les pages", model.animations, model::chooseAnimations)
        Toggle("HUD miroir", "Inverse le compteur pour le refléter dans le pare-brise", model.hud) { model.hud = it }
    }
    Card("Capteur de G") {
        if (!model.hasAccelerometer) Note("Ce téléphone n'a pas d'accéléromètre.")
        else {
            if (!model.live) Toggle("Essayer en vrai pendant la démo", "Mesure les mouvements du téléphone au lieu de les simuler", model.realG, model::chooseRealG)
            BigButton("Recalibrer, voiture arrêtée", Modifier.fillMaxWidth()) { model.calibrateG() }
            Note("Téléphone sur son support, écran vers toi. Le réglage se refait tout seul à chaque arrêt, dès que le téléphone ne bouge plus.")
        }
    }
    Card("Launch control") {
        Note("Régime à partir duquel il se déclenche, voiture arrêtée")
        Choice(listOf("1500", "1800", "2200"), listOf(1500, 1800, 2200).indexOf(model.launchRpm)) { model.chooseLaunchRpm(listOf(1500, 1800, 2200)[it]) }
        Note("Monte le seuil s'il s'affiche au feu rouge, baisse-le s'il ne se déclenche pas.")
    }
    Card("Alertes") {
        Toggle("Annonces vocales", "Surchauffe, 12 V faible, correction E85", model.voice, model::chooseVoice)
        if (model.voice) BigButton("Tester la voix", Modifier.fillMaxWidth()) { model.testVoice() }
    }
    Card("Trajets") {
        Note("La voiture roule à partir de")
        Choice(listOf("> 0 km/h", "> 1 km/h", "> 2 km/h"), model.movingAbove) { model.chooseMovingAbove(it) }
        Note("Sert à exclure les arrêts des moyennes. Pris en compte au prochain trajet.")
    }
    if (!model.live) Card("Démo") {
        Toggle("Simuler une surchauffe", "Fait monter la batterie pour essayer l'alerte", model.overheat, model::chooseOverheat)
    }
}
