package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.core.player.spatial.SpatialModelState
import moe.ouom.neriplayer.core.player.spatial.SpatialSong
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneCalibration
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.data.model.playback.spatial.SPATIAL_DEPTH_MAX
import moe.ouom.neriplayer.data.model.playback.spatial.SPATIAL_HEAD_APART
import moe.ouom.neriplayer.data.model.playback.spatial.SPATIAL_STRENGTH_DB
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTastesCodec
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialWay
import moe.ouom.neriplayer.data.settings.AutoSettingSpecRepository
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsInputs
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsSliderRow
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.formatSignedDb
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.formatPercent
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

internal const val STRENGTH_STEP = 0.5f
internal const val SHARE_STEP = 0.05f
private const val HEAD_STEP = 0.01f

/** 改一项只动那一项，别的以存着的为准。看到和改到的都是 [headphones] 这一副的，没接耳机时是共用的那套 */
@Stable
internal class SpatialTasteEditor(private val scope: CoroutineScope, private val repository: AutoSettingSpecRepository, private val headphones: String?) {
    private val setting = AutoSettingsSchema.playback.spatialTaste
    private val saved = repository.flow(setting).map(SpatialTastesCodec::decode)
    val taste = saved.map { it.of(headphones) }

    fun change(transform: (SpatialTaste) -> SpatialTaste) {
        // 拖动时一下接一下，前一次没存好就读，会把它冲掉
        scope.launch {
            inTurn {
                val tastes = saved.first()
                repository.set(setting, SpatialTastesCodec.encode(tastes.with(headphones, transform(tastes.of(headphones)))))
            }
        }
    }

    companion object {
        /** 摆位和强弱两张卡各有一个，方位校准也会改，存的是同一份，要一个一个来 */
        private val turn = Mutex()

        suspend fun inTurn(write: suspend () -> Unit) = turn.withLock { write() }
    }
}

/** 换了耳机就整个重来：打开着的输入框、拖到一半的滑块都是上一副的，不能写给这一副 */
@Composable
internal fun SpatialTasteOf(headphones: HeadphoneStatus?, content: @Composable (SpatialTaste, change: ((SpatialTaste) -> SpatialTaste) -> Unit) -> Unit) {
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    key(headphones?.name) {
        val editor = remember(repository, scope) { SpatialTasteEditor(scope, repository, headphones?.name) }
        val taste by editor.taste.collectAsState(SpatialTaste())
        content(taste, editor::change)
    }
}

/** 现在拖动滑块听不听得出变化；听不出时不能动，并说明为什么 */
internal data class SpatialReach(val song: SpatialSong, val model: SpatialModelState) {
    fun splits(way: SpatialWay): Boolean = when (way) {
        SpatialWay.PLAIN -> false
        SpatialWay.PLACED -> song == SpatialSong.PLACED || song == SpatialSong.WIDE
        SpatialWay.AUTO -> song == SpatialSong.PLACED
    }

    /** 左右两路原样放在前面，没有拆成乐器 */
    fun whole(way: SpatialWay): Boolean = way == SpatialWay.PLAIN || way == SpatialWay.AUTO && song == SpatialSong.WIDE

    /** 要用模型却没有下成，可以重试 */
    val lacksModel: Boolean get() = model == SpatialModelState.FAILED && song == SpatialSong.COMPUTING

    fun reason(way: SpatialWay): Int? = when {
        splits(way) -> null
        song == SpatialSong.OFF -> CoreCommonR.string.spatial_song_off
        way == SpatialWay.PLAIN || song == SpatialSong.WIDE -> CoreCommonR.string.spatial_song_plain
        song == SpatialSong.UNAVAILABLE -> CoreCommonR.string.spatial_song_unavailable
        song == SpatialSong.BUFFERING -> CoreCommonR.string.spatial_song_buffering
        lacksModel -> CoreCommonR.string.spatial_model_failed
        model == SpatialModelState.DOWNLOADING -> CoreCommonR.string.spatial_model_downloading
        else -> CoreCommonR.string.spatial_song_computing
    }
}

@Composable
private fun rememberSpatialReach(): SpatialReach {
    val song by SpatialAudio.song.collectAsStateWithLifecycle()
    val model by SpatialAudio.model.collectAsStateWithLifecycle()
    return SpatialReach(song, model)
}

/** 滑块为什么不能动；模型没下成时可以重试 */
@Composable
private fun SpatialReason(reach: SpatialReach, way: SpatialWay, retry: () -> Unit) {
    val reason = reach.reason(way) ?: return
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(reason), Modifier.weight(1f, fill = false), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (reach.lacksModel) HapticTextButton(onClick = retry) { Text(stringResource(CoreCommonR.string.spatial_model_retry)) }
    }
}

/** 乐器摆在哪里 */
@Composable
internal fun SpatialPlacementSettings() {
    val headphones by HeadphoneCalibration.connected.collectAsStateWithLifecycle(null)
    val reach = rememberSpatialReach()
    SpatialTasteOf(headphones) { taste, change -> SpatialPlacementContent(taste, reach, headphones?.title, SpatialAudio::downloadModel, change) }
}

@Composable
internal fun SpatialPlacementContent(
    taste: SpatialTaste, reach: SpatialReach, headphones: String?, retry: () -> Unit, change: ((SpatialTaste) -> SpatialTaste) -> Unit
) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.spatial_placement),
        description = stringResource(
            when (taste.way) {
                SpatialWay.AUTO -> CoreCommonR.string.spatial_way_auto_desc
                SpatialWay.PLACED -> CoreCommonR.string.spatial_way_placed_desc
                SpatialWay.PLAIN -> CoreCommonR.string.spatial_way_plain_desc
            }
        ),
        modifier = Modifier.settingsHighlightTarget("manual:spatial_placement")
    )
    FlowRow(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (way in wayOrder) {
            NeriChoiceChip(selected = taste.way == way, onClick = { change { it.copy(way = way) } }, label = stringResource(way.title))
        }
    }
    if (headphones != null) {
        Text(
            stringResource(CoreCommonR.string.spatial_kept_for, headphones),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
        )
    }
    SpatialReason(reach, taste.way, retry)
    val places = reach.splits(taste.way)
    SpatialStage(taste, whole = reach.whole(taste.way), places, change)
    ShareSlider(CoreCommonR.string.spatial_centre, CoreCommonR.string.spatial_centre_desc, taste.centre, enabled = places) { value -> change { it.copy(centre = value) } }
    ShareSlider(CoreCommonR.string.spatial_behind, CoreCommonR.string.spatial_behind_desc, taste.behind, SPATIAL_DEPTH_MAX, places) { value -> change { it.copy(behind = value) } }
    ShareSlider(CoreCommonR.string.spatial_drums_behind, CoreCommonR.string.spatial_drums_behind_desc, taste.drumsBehind, enabled = places) { value -> change { it.copy(drumsBehind = value) } }
    ShareSlider(CoreCommonR.string.spatial_open, CoreCommonR.string.spatial_open_desc, taste.open, SPATIAL_DEPTH_MAX, places) { value -> change { it.copy(open = value) } }
}

/** 常用的排在前面 */
private val wayOrder = listOf(SpatialWay.PLACED, SpatialWay.AUTO, SpatialWay.PLAIN)

private val SpatialWay.title: Int
    get() = when (this) {
        SpatialWay.AUTO -> CoreCommonR.string.spatial_way_auto
        SpatialWay.PLACED -> CoreCommonR.string.spatial_way_placed
        SpatialWay.PLAIN -> CoreCommonR.string.spatial_way_plain
    }

/** 每种声音多大 */
@Composable
internal fun SpatialStrengthSettings() {
    val connected by HeadphoneCalibration.connected.collectAsStateWithLifecycle(null)
    val headphones by HeadphoneCalibration.headphones.collectAsStateWithLifecycle(null)
    val reach = rememberSpatialReach()
    val last = when {
        rememberSpatialAudioUse().rendersInApp -> SpatialLastSlider.ROOM
        headphones?.profile != null -> SpatialLastSlider.TONE
        else -> null
    }
    SpatialTasteOf(connected) { taste, change -> SpatialStrengthContent(taste, reach, last, SpatialAudio::downloadModel, change) }
}

/** 最后的滑块随谁来渲染而变：应用自己渲染时是房间感和头部大小；交给系统时是音色，耳机校准过才有得调 */
internal enum class SpatialLastSlider { ROOM, TONE }

@Composable
internal fun SpatialStrengthContent(
    taste: SpatialTaste, reach: SpatialReach, last: SpatialLastSlider?, retry: () -> Unit, change: ((SpatialTaste) -> SpatialTaste) -> Unit
) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.spatial_strength),
        description = stringResource(CoreCommonR.string.spatial_strength_desc),
        modifier = Modifier.settingsHighlightTarget("manual:spatial_strength")
    )
    AudioEffectsSwitchRow(
        title = stringResource(CoreCommonR.string.spatial_calibrate),
        description = stringResource(CoreCommonR.string.spatial_calibrate_desc),
        checked = taste.calibrate,
        onCheckedChange = { on -> change { it.copy(calibrate = on) } }
    )
    SpatialReason(reach, taste.way, retry)
    val splits = reach.splits(taste.way)
    StrengthSlider(CoreCommonR.string.spatial_voice_backing, CoreCommonR.string.spatial_voice_backing_desc, taste.voice, splits) { value -> change { it.copy(voice = value) } }
    StrengthSlider(CoreCommonR.string.spatial_drums, CoreCommonR.string.spatial_drums_desc, taste.drums, splits) { value -> change { it.copy(drums = value) } }
    StrengthSlider(CoreCommonR.string.spatial_bass, CoreCommonR.string.spatial_bass_desc, taste.bass, splits) { value -> change { it.copy(bass = value) } }
    StrengthSlider(CoreCommonR.string.spatial_others, CoreCommonR.string.spatial_others_desc, taste.others, splits) { value -> change { it.copy(others = value) } }
    StrengthSlider(CoreCommonR.string.spatial_low, CoreCommonR.string.spatial_low_desc, taste.low) { value -> change { it.copy(low = value) } }
    StrengthSlider(CoreCommonR.string.spatial_high, CoreCommonR.string.spatial_high_desc, taste.high) { value -> change { it.copy(high = value) } }
    StrengthSlider(CoreCommonR.string.spatial_balance, CoreCommonR.string.spatial_balance_desc, taste.balance) { value -> change { it.copy(balance = value) } }
    when (last) {
        SpatialLastSlider.ROOM -> {
            ShareSlider(CoreCommonR.string.spatial_room, CoreCommonR.string.spatial_room_desc, taste.room, SPATIAL_DEPTH_MAX) { value -> change { it.copy(room = value) } }
            HeadSlider(taste.head) { value -> change { it.copy(head = value) } }
        }
        SpatialLastSlider.TONE -> ShareSlider(CoreCommonR.string.spatial_tone, CoreCommonR.string.spatial_tone_desc, taste.tone) { value -> change { it.copy(tone = value) } }
        null -> Unit
    }
    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        HapticTextButton(onClick = { change { SpatialTaste() } }, enabled = taste != SpatialTaste()) {
            Text(stringResource(CoreCommonR.string.spatial_reset))
        }
    }
}

@Composable
private fun StrengthSlider(title: Int, use: Int, value: Float, enabled: Boolean = true, onChange: (Float) -> Unit) = AudioEffectsSliderRow(
    title = stringResource(title),
    description = stringResource(use),
    value = value,
    valueRange = -SPATIAL_STRENGTH_DB..SPATIAL_STRENGTH_DB,
    step = STRENGTH_STEP,
    formatValue = ::formatSignedDb,
    input = AudioEffectsInputs.Db,
    enabled = enabled,
    commitOnRelease = true,
    onValueChange = onChange
)

@Composable
private fun ShareSlider(title: Int, use: Int, value: Float, most: Float = 1f, enabled: Boolean = true, onChange: (Float) -> Unit) = AudioEffectsSliderRow(
    title = stringResource(title),
    description = stringResource(use),
    value = value,
    valueRange = 0f..most,
    step = SHARE_STEP,
    formatValue = ::formatPercent,
    input = AudioEffectsInputs.Percent,
    enabled = enabled,
    commitOnRelease = true,
    onValueChange = onChange
)

@Composable
private fun HeadSlider(value: Float, onChange: (Float) -> Unit) = AudioEffectsSliderRow(
    title = stringResource(CoreCommonR.string.spatial_head),
    description = stringResource(CoreCommonR.string.spatial_head_desc),
    value = value,
    valueRange = 1 - SPATIAL_HEAD_APART..1 + SPATIAL_HEAD_APART,
    step = HEAD_STEP,
    formatValue = ::formatPercent,
    input = AudioEffectsInputs.Percent,
    commitOnRelease = true,
    onValueChange = onChange
)
