package fr.priuscockpit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

object Shapes { val large = RoundedCornerShape(16.dp); val small = RoundedCornerShape(10.dp) }

fun Double?.fmt(decimals: Int = 0, signed: Boolean = false): String =
    if (this == null) "--" else {
        val t = String.format(Locale.FRANCE, (if (signed) "%+." else "%.") + decimals + "f", this)
        if (t.any { it in '1'..'9' }) t else t.trimStart('+', '-') // jamais « -0 »
    }

fun Double.asDuration(): String {
    val s = toInt()
    return if (s >= 3600) "%d h %02d".format(s / 3600, s % 3600 / 60) else "%d min %02d".format(s / 60, s % 60)
}

@Composable
fun Page(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(title, color = LocalPalette.current.inkC, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 28.sp)
        content()
    }
}

@Composable
fun Card(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Panel, Shapes.large).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (title != null) Text(title, color = LocalPalette.current.inkC, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        content()
    }
}

@Composable
fun Note(text: String, color: Color = LocalPalette.current.dimC) = Text(text, color = color, fontSize = 15.sp, lineHeight = 21.sp)

@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier, color: Color = LocalPalette.current.inkC) {
    Column(modifier) {
        Text(label, color = LocalPalette.current.dimC, fontSize = 13.sp)
        Text(value, color = color, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 24.sp)
    }
}

@Composable
fun StatRow(vararg stats: Pair<String, String>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for ((l, v) in stats) Stat(l, v, Modifier.weight(1f))
    }
}

@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        modifier.clip(Shapes.small).background(if (primary && enabled) p.evC else p.lineC)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp).padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = if (!enabled) p.dimC else if (primary) Color.Black else p.inkC,
            fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 17.sp, textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun Choice(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEachIndexed { i, label ->
            Box(
                Modifier.weight(1f).clip(Shapes.small).background(if (i == selected) p.evC else p.lineC)
                    .selectable(selected = i == selected, role = Role.RadioButton) { onSelect(i) }.heightIn(min = 50.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = if (i == selected) Color.Black else p.inkC, fontFamily = Saira, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        }
    }
}

@Composable
fun Toggle(label: String, hint: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = LocalPalette.current.inkC, fontSize = 17.sp)
            Note(hint)
        }
        Switch(value, onCheckedChange = null)
    }
}
