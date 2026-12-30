package fr.priuscockpit.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

object Shapes { val large = RoundedCornerShape(18.dp); val small = RoundedCornerShape(12.dp) }

fun Double?.fmt(decimals: Int = 0, signed: Boolean = false): String =
    if (this == null) "--" else {
        val t = String.format(Locale.FRANCE, (if (signed) "%+." else "%.") + decimals + "f", this)
        if (t.any { it in '1'..'9' }) t else t.trimStart('+', '-') // jamais « -0 »
    }

fun Double.asDuration(): String {
    val s = toInt()
    return if (s >= 3600) "%d h %02d".format(s / 3600, s % 3600 / 60) else if (s >= 60) "%d min %02d".format(s / 60, s % 60) else "$s s"
}

@Composable
fun Page(title: String, onBack: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onBack != null) BigButton("Retour", onClick = onBack)
            Text(title, color = p.inkC, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 30.sp)
        }
        content()
    }
}

@Composable
fun Card(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Panel, Shapes.large).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (title != null) Text(title, color = LocalPalette.current.inkC, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        content()
    }
}

@Composable
fun Note(text: String, color: Color = LocalPalette.current.dimC) = Text(text, color = color, fontSize = 15.sp, lineHeight = 21.sp)

@Composable
fun Big(text: String, color: Color = LocalPalette.current.inkC, size: Int = 24, modifier: Modifier = Modifier) =
    Text(text, modifier, color = color, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = size.sp, lineHeight = (size * 1.2).sp)

@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier, color: Color = LocalPalette.current.inkC, size: Int = 24) {
    Column(modifier) {
        Text(label, color = LocalPalette.current.dimC, fontSize = 14.sp, lineHeight = 18.sp)
        Big(value, color, size)
    }
}

@Composable
fun StatRow(vararg stats: Pair<String, String>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
        for ((l, v) in stats) Stat(l, v, Modifier.weight(1f))
    }
}

/** Mesure avec sa barre : le même langage visuel que le compteur. */
@Composable
fun Meter(label: String, value: Double?, unit: String, lo: Double, hi: Double, color: Color, modifier: Modifier = Modifier, decimals: Int = 0) {
    val p = LocalPalette.current
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = p.dimC, fontSize = 14.sp, maxLines = 1)
        Big("${value.fmt(decimals)} $unit", if (value == null) p.dimC else p.inkC, 26)
        Bar(if (value == null) 0f else ((value - lo) / (hi - lo)).toFloat(), color)
    }
}

/** Charge réelle et crans de l'écran Toyota. */
@Composable
fun ChargeMeter(soc: Double?, bars: Int?, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val n = bars ?: 0
    val c by animateColorAsState(if (n <= 2) p.warnC else if (n >= 7) p.regenC else p.chargeC, motion(450), label = "crans")
    Column(modifier.semantics(mergeDescendants = true) { contentDescription = "$n crans sur 8" }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Charge", color = p.dimC, fontSize = 14.sp, maxLines = 1)
        Big("${soc.fmt()} %", if (soc == null) p.dimC else p.inkC, 26)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (i in 0 until 8) Box(Modifier.weight(1f).height(8.dp).background(if (i < n) c else p.lineC, RoundedCornerShape(2.dp)))
        }
    }
}

@Composable
fun Bar(fraction: Float, color: Color, modifier: Modifier = Modifier, track: Color = LocalPalette.current.lineC) {
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), motion(450), label = "barre")
    val c by animateColorAsState(color, motion(450), label = "couleur")
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        if (f > 0.01f) drawRoundRect(c, size = Size(size.width * f, size.height), cornerRadius = r)
    }
}

/** Pastille d'état. Elle respire tant que [busy] est vrai. */
@Composable
fun Dot(color: Color, busy: Boolean = false) {
    val c by animateColorAsState(color, motion(), label = "pastille")
    if (busy && LocalAnimate.current) {
        val a by rememberInfiniteTransition(label = "attente").animateFloat(0.25f, 1f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "attente")
        Box(Modifier.size(12.dp).graphicsLayer { alpha = a }.background(c, CircleShape))
    } else Box(Modifier.size(12.dp).background(c, CircleShape))
}

/** Léger enfoncement au toucher, commun à tout ce qui se touche. */
@Composable
private fun Modifier.press(source: MutableInteractionSource): Modifier {
    val down by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (down) 0.97f else 1f, motion(110), label = "appui")
    return graphicsLayer { scaleX = s; scaleY = s }
}

@Composable
fun BigButton(
    text: String, modifier: Modifier = Modifier, enabled: Boolean = true, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    val fill = if (!enabled) p.lineC else if (danger) p.alarmC else if (primary) p.chargeC else p.lineC
    Box(
        modifier.press(source).clip(Shapes.small).background(fill)
            .clickable(source, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp).padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = if (!enabled) p.dimC else if (primary || danger) Color.Black else p.inkC,
            fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 17.sp, textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun Choice(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEachIndexed { i, label ->
            val fill by animateColorAsState(if (i == selected) p.chargeC else p.lineC, motion(180), label = "choix")
            Box(
                Modifier.weight(1f).clip(Shapes.small).background(fill)
                    .selectable(selected = i == selected, role = Role.RadioButton) { onSelect(i) }.heightIn(min = 50.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = if (i == selected) Color.Black else p.inkC, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
            }
        }
    }
}

@Composable
fun Toggle(label: String, hint: String, value: Boolean, onChange: (Boolean) -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = p.inkC, fontSize = 17.sp)
            Note(hint)
        }
        Switch(value, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = p.chargeC, checkedThumbColor = Color.Black, uncheckedTrackColor = p.lineC))
    }
}

/** Ligne sur laquelle on peut appuyer pour ouvrir un détail. */
@Composable
fun OpenRow(title: String, subtitle: String, onClick: () -> Unit, leading: (@Composable () -> Unit)? = null, trailing: String? = null) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().press(source).clip(Shapes.large).background(Panel).clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick).heightIn(min = 72.dp).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Big(title, size = 18)
            Note(subtitle)
        }
        if (trailing != null) Big(trailing, size = 20) else Canvas(Modifier.size(10.dp, 16.dp)) {
            val path = Path().apply { moveTo(0f, 0f); lineTo(size.width, size.height / 2); lineTo(0f, size.height) }
            drawPath(path, p.dimC, style = Stroke(2.5.dp.toPx()))
        }
    }
}

/**
 * Courbe avec ses valeurs repères écrites à gauche. Les valeurs absentes laissent un trou.
 * [cursor] : position 0..1 choisie au doigt, partagée entre plusieurs courbes pour comparer le même instant.
 */
@Composable
fun Chart(
    values: List<Double?>, lo: Double, hi: Double, lines: List<Int>, color: Color, label: String,
    height: Int = 130, cursor: Float? = null, onCursor: ((Float) -> Unit)? = null, shade: List<Boolean>? = null,
    extra: List<Pair<List<Double?>, Color>> = emptyList(),
) {
    val p = LocalPalette.current
    val measurer = rememberTextMeasurer()
    val style = TextStyle(color = p.dimC, fontSize = 12.sp, fontFamily = Saira)
    // La courbe se trace de gauche à droite à l'ouverture de la page.
    val animate = LocalAnimate.current
    val reveal = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) { reveal.animateTo(1f, tween(700)) }
    var m = Modifier.fillMaxWidth().height(height.dp).semantics { contentDescription = label }
    if (onCursor != null) m = m
        .pointerInput(Unit) { detectTapGestures { onCursor(((it.x - 30.dp.toPx()) / (size.width - 30.dp.toPx())).coerceIn(0f, 1f)) } }
        .pointerInput(Unit) { detectHorizontalDragGestures { c, _ -> onCursor(((c.position.x - 30.dp.toPx()) / (size.width - 30.dp.toPx())).coerceIn(0f, 1f)) } }
    Canvas(m) {
        fun y(v: Double) = (size.height * (1 - ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0))).toFloat()
        val left = 30.dp.toPx() // place des valeurs repères
        val plot = size.width - left
        fun x(i: Int) = left + plot * i / (values.size - 1).coerceAtLeast(1)
        shade?.forEachIndexed { i, on -> if (on && i < values.size - 1) drawRect(p.regenC.copy(alpha = 0.16f), Offset(x(i), 0f), Size(x(i + 1) - x(i) + 1, size.height)) }
        for (v in lines) {
            drawLine(p.lineC, Offset(left, y(v.toDouble())), Offset(size.width, y(v.toDouble())), 1.dp.toPx())
            val t = measurer.measure("$v", style)
            drawText(t, topLeft = Offset(0f, (y(v.toDouble()) - t.size.height / 2).coerceIn(0f, size.height - t.size.height)))
        }
        fun trace(list: List<Double?>) = Path().apply {
            var open = false
            list.forEachIndexed { i, v ->
                if (v == null) open = false
                else if (open) lineTo(x(i), y(v)) else { moveTo(x(i), y(v)); open = true }
            }
        }
        clipRect(right = left + plot * reveal.value + 4.dp.toPx() * reveal.value) {
            for ((list, c) in extra) drawPath(trace(list), c, style = Stroke(2.5.dp.toPx()))
            drawPath(trace(values), color, style = Stroke(2.5.dp.toPx()))
        }
        if (cursor != null && values.isNotEmpty()) {
            val i = (cursor * (values.size - 1)).roundToInt()
            drawLine(p.inkC.copy(alpha = 0.6f), Offset(x(i), 0f), Offset(x(i), size.height), 1.5.dp.toPx())
            values[i]?.let { drawCircle(p.inkC, 5.dp.toPx(), Offset(x(i), y(it))) }
        }
    }
}
