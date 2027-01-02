package dev.grabline.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import dev.grabline.app.ui.theme.Switch
import androidx.compose.material3.Text
import dev.grabline.app.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.grabline.app.R
import dev.grabline.app.ui.common.Panel
import dev.grabline.app.ui.common.SectionTitle
import dev.grabline.app.ui.theme.MonoNumbers
import kotlin.math.roundToInt

private val RowMinHeight = 56.dp
private val RowPadding = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)

/** A named group of rows in one bordered card. */
@Composable
fun SettingsGroup(title: String, note: String? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title)
        if (note != null) {
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Panel { content() }
    }
}

@Composable
private fun RowText(title: String, supporting: String?, enabled: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.alpha(if (enabled) 1f else 0.5f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (supporting != null) {
            Text(
                supporting,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A row that shows its current value and opens a radio dialog of options. */
@Composable
fun <T> ChoiceRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fallbackLabel: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == selected }?.second ?: fallbackLabel ?: ""
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = RowMinHeight)
            .clickable(enabled = enabled, role = Role.Button) { open = true }
            .semantics(mergeDescendants = true) { if (!enabled) disabled() }
            .then(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, current, enabled)
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    options.forEach { (value, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(selected = value == selected, role = Role.RadioButton) {
                                    onSelect(value)
                                    open = false
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RadioButton(selected = value == selected, onClick = null)
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.settings_btn_cancel))
                }
            },
        )
    }
}

@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = RowMinHeight)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .then(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RowText(title, supporting, enabled, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** A labelled slider over an integer range; the value is shown in the mono face. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SliderRow(
    title: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var dragging by remember(value) { mutableStateOf(value.toFloat()) }
    Column(modifier.fillMaxWidth().then(RowPadding).alpha(if (enabled) 1f else 0.5f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            // Locale digits, like the sizes elsewhere (Arabic-Indic in Arabic).
            Text(java.text.NumberFormat.getIntegerInstance().format(dragging.roundToInt()), style = MonoNumbers)
        }
        // One value in a small range needs no tick marks: the number above says it.
        val colors = SliderDefaults.colors(
            activeTrackColor = MaterialTheme.colorScheme.primaryContainer,
            inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent,
        )
        val sliderState = remember(range) {
            SliderState(
                value = dragging,
                steps = (range.last - range.first - 1).coerceAtLeast(0),
                trackRange = range.first.toFloat()..range.last.toFloat(),
            )
        }
        sliderState.value = dragging
        Slider(
            state = sliderState,
            onValueChange = { dragging = it },
            onValueChangeFinished = { onChange(dragging.roundToInt()) },
            enabled = enabled,
            colors = colors,
            thumb = { Box(Modifier.size(20.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape)) },
            track = {
                SliderDefaults.Track(it, Modifier.height(4.dp), colors = colors, drawStopIndicator = null, thumbTrackGapSize = 0.dp)
            },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = title; stateDescription = java.text.NumberFormat.getIntegerInstance().format(dragging.roundToInt()) },
        )
    }
}

@Composable
fun ActionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = RowMinHeight)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { if (!enabled) disabled() }
            .then(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, supporting, enabled)
    }
}

/** Plain information row that is not interactive. */
@Composable
fun InfoRow(title: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false) {
    Column(
        modifier.fillMaxWidth().heightIn(min = RowMinHeight).then(RowPadding)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(
            value,
            style = if (mono) MonoNumbers else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
