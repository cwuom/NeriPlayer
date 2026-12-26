package moe.ouom.neriplayer.ui.tv.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.effects.AUDIO_EFFECTS_EQ_BAND_LIMIT_DB
import moe.ouom.neriplayer.data.model.playback.effects.AUDIO_EFFECTS_PREAMP_MAX_DB
import moe.ouom.neriplayer.data.model.playback.effects.AUDIO_EFFECTS_PREAMP_MIN_DB
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsGraphicBandFrequenciesHz
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsPresetIds
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSound
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSoundSection
import moe.ouom.neriplayer.data.model.playback.effects.profileFor
import moe.ouom.neriplayer.data.model.playback.effects.updateProfileFor
import moe.ouom.neriplayer.data.model.playback.effects.withSectionDefaults
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.formatFrequency
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.formatLoudnessDb
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.component.TvPanelState
import moe.ouom.neriplayer.ui.tv.component.TvStepRow
import moe.ouom.neriplayer.ui.tv.shell.LocalTv

@Composable
internal fun TvEqualizerRow(panels: TvPanelState = LocalTv.current.panels) {
    val title = stringResource(AppR.string.audio_effects_eq_title)
    TvOptionRow(title, focusKey = "equalizer", onClick = { panels.show(title) { TvEqualizer() } })
}

/** 每个频段一格 1 dB。和手机上一样，动过以后就算自定义音效 */
@Composable
private fun ColumnScope.TvEqualizer() {
    val settings by PlayerManager.audioEffectsSettingsFlow.collectAsStateWithLifecycle()
    val output by PlayerManager.audioEffectsOutputFlow.collectAsStateWithLifecycle()
    val sound = settings.profileFor(output.route, output.deviceKey).sound
    fun change(edit: (AudioEffectsSound) -> AudioEffectsSound) = PlayerManager.updateAudioEffects { it.withCustomSound(output, edit) }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        TvDbRow(stringResource(AppR.string.audio_effects_preamp), sound.preampDb, AUDIO_EFFECTS_PREAMP_MIN_DB, AUDIO_EFFECTS_PREAMP_MAX_DB) { step ->
            change { it.copy(preampDb = it.preampDb.stepped(step)) }
        }
        AudioEffectsGraphicBandFrequenciesHz.forEachIndexed { band, frequency ->
            TvDbRow(
                formatFrequency(frequency), sound.equalizerBandsDb.getOrElse(band) { 0f }, -AUDIO_EFFECTS_EQ_BAND_LIMIT_DB, AUDIO_EFFECTS_EQ_BAND_LIMIT_DB
            ) { step -> change { it.withBandStepped(band, step) } }
        }
        TvOptionRow(stringResource(CoreCommonR.string.action_reset), icon = Icons.Rounded.RestartAlt, onClick = {
            change { it.withSectionDefaults(AudioEffectsSoundSection.EQUALIZER) }
        })
    }
}

@Composable
private fun TvDbRow(title: String, db: Float, min: Float, max: Float, onStep: (Int) -> Unit) = TvStepRow(
    title = title, value = formatLoudnessDb(db.roundToInt()),
    onLess = { onStep(-1) }, onMore = { onStep(1) }, canLess = db > min, canMore = db < max
)

// 手机上能调到半格，这里先归到整数再走一格
private fun Float.stepped(step: Int): Float = (roundToInt() + step).toFloat()

internal fun AudioEffectsSound.withBandStepped(band: Int, step: Int): AudioEffectsSound = copy(
    equalizerEnabled = true,
    equalizerBandsDb = equalizerBandsDb.mapIndexed { index, db ->
        if (index == band) db.stepped(step).coerceIn(-AUDIO_EFFECTS_EQ_BAND_LIMIT_DB, AUDIO_EFFECTS_EQ_BAND_LIMIT_DB) else db
    }
)

internal fun AudioEffectsSettings.withCustomSound(output: AudioEffectsOutput, edit: (AudioEffectsSound) -> AudioEffectsSound): AudioEffectsSettings =
    updateProfileFor(output.route, output.deviceKey) { it.copy(enabled = true, presetId = AudioEffectsPresetIds.CUSTOM, sound = edit(it.sound)) }
