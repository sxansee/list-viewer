package app.fileviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.DecimalFormatSymbols
import kotlin.math.abs
import kotlin.math.roundToInt

// The page of the sound on the player: the switch of the effects, the presets of the equalizer, its five bands, and the bass and surround strength.
// What the settings mean and how they reach the phone is in SoundLogic.kt and SoundFx.kt; this is only what the person touches.

/** A band as it stands under its slider, with the unit and the decimal mark of the language: "60 Hz", "3.6 kHz", "14 kHz" ("3,6 кГц" in Russian). */
@Composable
private fun bandName(hz: Int): String {
    val number = bandNumber(hz, DecimalFormatSymbols.getInstance().decimalSeparator)
    return stringResource(if (hz < 1000) R.string.sound_band else R.string.sound_band_k, number)
}

/** The text of a preset on the screen. */
private fun presetLabel(id: String): Int = when (id) {
    "flat" -> R.string.eq_flat
    "bass" -> R.string.eq_bass
    "bass_cut" -> R.string.eq_bass_cut
    "treble" -> R.string.eq_treble
    "vocal" -> R.string.eq_vocal
    "rock" -> R.string.eq_rock
    "pop" -> R.string.eq_pop
    "jazz" -> R.string.eq_jazz
    "classical" -> R.string.eq_classical
    "dance" -> R.string.eq_dance
    "hiphop" -> R.string.eq_hiphop
    "acoustic" -> R.string.eq_acoustic
    "loudness" -> R.string.eq_loudness
    else -> R.string.eq_custom
}

/** Applies [edit] to what is set and switches the effects on: a slider that is moved while they are off would be heard as nothing, which looks like a fault. */
private fun editSound(edit: (SoundSettings) -> SoundSettings) {
    SoundFx.update(edit(SoundFx.settings).withEnabled(true))
}

/**
 * The page: only what the phone can do is on it (see [SoundFx.hasEqualizer] and the others), and a phone that can do nothing gets a notice that says so.
 * Touching anything switches the effects on; the switch at the top turns them off again without losing what was set.
 */
@Composable
fun SoundPage(modifier: Modifier = Modifier) {
    val s = SoundFx.settings
    val equalizer = SoundFx.hasEqualizer
    val bass = SoundFx.hasBass
    val surround = SoundFx.hasSurround
    val scroll = rememberScrollState()
    if (!equalizer && !bass && !surround) {
        Column(modifier.fillMaxSize().verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
            MusicNotice(R.drawable.ic_equalizer, stringResource(R.string.sound_title), stringResource(R.string.sound_none))
        }
        return
    }
    Column(modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 24.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.sound_enabled), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(checked = s.enabled, onCheckedChange = { on -> SoundFx.update(SoundFx.settings.withEnabled(on)) })
        }
        // What is set stays in view while the effects are off, a little dimmed.
        Column(Modifier.alpha(if (s.enabled) 1f else 0.55f)) {
            if (equalizer) {
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (preset in EQ_PRESETS) {
                        PresetChip(stringResource(presetLabel(preset.id)), s.preset == preset.id) {
                            editSound { it.withPreset(preset.id) }
                        }
                    }
                    // The levels that were set by hand can be gone back to after a preset was tried.
                    if (s.preset == EQ_CUSTOM || s.custom.any { it != 0f }) {
                        PresetChip(stringResource(R.string.eq_custom), s.preset == EQ_CUSTOM) {
                            editSound { it.withPreset(EQ_CUSTOM) }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                val gains = s.gains
                for (band in EQ_REF_HZ.indices) {
                    BandRow(bandName(EQ_REF_HZ[band]), gains[band]) { raw ->
                        // Zero is the level that matters most and is hard to hit with a finger, so a level near it is taken as zero.
                        val db = if (abs(raw) < 0.3f) 0f else raw
                        editSound { it.withBand(band, db) }
                    }
                }
            }
            if (bass) {
                Spacer(Modifier.height(12.dp))
                StrengthRow(stringResource(R.string.sound_bass), s.bass) { v -> editSound { it.withBass(v) } }
            }
            if (surround) {
                Spacer(Modifier.height(4.dp))
                StrengthRow(stringResource(R.string.sound_surround), s.surround) { v -> editSound { it.withSurround(v) } }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
            TextButton(
                onClick = { SoundFx.update(SoundSettings(enabled = SoundFx.settings.enabled)) },
                enabled = s != SoundSettings(enabled = s.enabled)
            ) { Text(stringResource(R.string.sound_reset)) }
        }
    }
}

/** A preset as a pill: filled with the colour of the theme while it is the one in force. */
@Composable
private fun PresetChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .background(if (selected) scheme.primaryContainer else Color.Transparent)
            .border(1.dp, if (selected) Color.Transparent else scheme.outlineVariant, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
            maxLines = 1
        )
    }
}

/** One band of the equalizer: its frequency, the slider, and the level in decibels. */
@Composable
private fun BandRow(label: String, db: Float, onChange: (Float) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(64.dp), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, maxLines = 1)
        Slider(value = db, onValueChange = onChange, modifier = Modifier.weight(1f), valueRange = -EQ_RANGE_DB..EQ_RANGE_DB)
        Text(
            formatDb(db),
            Modifier.width(64.dp),
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurface,
            textAlign = TextAlign.End,
            maxLines = 1
        )
    }
}

/** The bass boost or the surround effect: the name and the strength in percent above the slider. */
@Composable
private fun StrengthRow(title: String, strength: Int, onChange: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text((strength / 10).toString() + "%", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        }
        Slider(
            value = strength.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = 0f..EFFECT_MAX.toFloat()
        )
    }
}
