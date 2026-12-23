package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.control.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_KUGOU_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LRCLIB_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.lyrics.MAX_LYRIC_FONT_SCALE
import moe.ouom.neriplayer.data.settings.lyrics.MIN_LYRIC_FONT_SCALE
import moe.ouom.neriplayer.data.settings.lyrics.normalizeLyricFontScale
import moe.ouom.neriplayer.data.settings.lyrics.scaledLyricFontSize
import moe.ouom.neriplayer.lyrics.offset.LYRIC_DEFAULT_OFFSET_STEP_MS
import moe.ouom.neriplayer.lyrics.offset.MAX_LYRIC_DEFAULT_OFFSET_MS
import moe.ouom.neriplayer.lyrics.offset.MIN_LYRIC_DEFAULT_OFFSET_MS
import moe.ouom.neriplayer.lyrics.offset.resolveEffectiveLyricOffsetMs
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.screen.lyrics.LyricsSecondaryLineMode
import moe.ouom.neriplayer.ui.screen.lyrics.resolveLyricsSecondaryLineMode
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.script.LyricChineseConversionToggle
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

private val LyricOffsetStepMsFloat = LYRIC_DEFAULT_OFFSET_STEP_MS.toFloat()

@Composable
internal fun rememberNowPlayingLyricOffset(
    repository: SettingsRepository,
    song: SongItem?,
    preferredSource: LyricSourcePreference?,
    isBiliCcSubtitleLyrics: Boolean
): Long {
    val cloudMusicOffset by repository.cloudMusicLyricDefaultOffsetMsFlow
        .collectAsStateWithLifecycle(initialValue = DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS)
    val qqMusicOffset by repository.qqMusicLyricDefaultOffsetMsFlow
        .collectAsStateWithLifecycle(initialValue = DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS)
    val kugouOffset by repository.kugouLyricDefaultOffsetMsFlow
        .collectAsStateWithLifecycle(initialValue = DEFAULT_KUGOU_LYRIC_OFFSET_MS)
    val lrclibOffset by repository.lrclibLyricDefaultOffsetMsFlow
        .collectAsStateWithLifecycle(initialValue = DEFAULT_LRCLIB_LYRIC_OFFSET_MS)
    val amllOffset by repository.amllTtmlLyricDefaultOffsetMsFlow
        .collectAsStateWithLifecycle(initialValue = DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS)
    val biliOffset by repository.biliCcSubtitleLyricDefaultOffsetMsFlow
        .collectAsStateWithLifecycle(initialValue = DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS)
    return resolveEffectiveLyricOffsetMs(
        lyricSource = song?.matchedLyricSource,
        cloudMusicDefaultOffsetMs = cloudMusicOffset,
        qqMusicDefaultOffsetMs = qqMusicOffset,
        userLyricOffsetMs = song?.userLyricOffsetMs ?: 0L,
        kugouDefaultOffsetMs = kugouOffset,
        lrclibDefaultOffsetMs = lrclibOffset,
        amllTtmlDefaultOffsetMs = amllOffset,
        preferredLyricSource = preferredSource,
        biliCcSubtitleDefaultOffsetMs = biliOffset,
        isBiliCcSubtitleLyrics = isBiliCcSubtitleLyrics
    )
}

internal data class LyricOffsetSliderRange(val min: Long, val max: Long) {
    val steps: Int get() = (((max - min) / LYRIC_DEFAULT_OFFSET_STEP_MS).toInt() - 1).coerceAtLeast(0)

    fun reaching(offset: Long) = LyricOffsetSliderRange(minOf(min, offset), maxOf(max, offset))
}

internal fun resolveLyricOffsetSliderRange(currentOffset: Long): LyricOffsetSliderRange =
    LyricOffsetSliderRange(MIN_LYRIC_DEFAULT_OFFSET_MS, MAX_LYRIC_DEFAULT_OFFSET_MS).reaching(currentOffset)

internal fun snapLyricOffset(value: Float): Long =
    (value / LyricOffsetStepMsFloat).roundToInt() * LYRIC_DEFAULT_OFFSET_STEP_MS

internal fun formatLyricOffset(value: Long): String =
    "${if (value > 0) "+" else ""}$value ms"

internal fun lyricSecondaryToggleTitle(hasTranslation: Boolean, hasPhonetic: Boolean): Int =
    if (!hasTranslation && hasPhonetic) CoreCommonR.string.lyrics_secondary_mode_phonetic
    else CoreCommonR.string.settings_show_lyric_translation

/** 有翻译时标题已经说清楚了，不再重复一遍 */
internal fun lyricSecondaryToggleDescription(hasTranslation: Boolean, hasPhonetic: Boolean): Int? =
    if (!hasTranslation && hasPhonetic) CoreCommonR.string.lyrics_phonetic_only_desc else null

internal data class LyricTranslationToggleCopy(val title: Int, val description: Int?)

internal fun lyricTranslationToggleCopy(
    hasTranslation: Boolean,
    hasPhonetic: Boolean
): LyricTranslationToggleCopy = LyricTranslationToggleCopy(
    title = lyricSecondaryToggleTitle(hasTranslation, hasPhonetic),
    description = lyricSecondaryToggleDescription(hasTranslation, hasPhonetic)
)

internal fun lyricPhoneticHint(translationEnabled: Boolean, hasPhonetic: Boolean): Int = when {
    !translationEnabled -> CoreCommonR.string.lyrics_translation_use_phonetic_requires_translation
    !hasPhonetic -> CoreCommonR.string.lyrics_translation_use_phonetic_unavailable
    else -> CoreCommonR.string.lyrics_translation_use_phonetic_desc
}

internal fun isLyricPhoneticSwitchEnabled(translationEnabled: Boolean, hasPhonetic: Boolean): Boolean =
    translationEnabled && hasPhonetic

internal fun isLyricPhoneticSwitchChecked(
    translationEnabled: Boolean,
    hasPhonetic: Boolean,
    phoneticSelected: Boolean
): Boolean = isLyricPhoneticSwitchEnabled(translationEnabled, hasPhonetic) && phoneticSelected

internal fun lyricPhoneticSwitchAction(
    hasPhonetic: Boolean,
    onCheckedChange: (Boolean) -> Unit
): (Boolean) -> Unit = if (hasPhonetic) onCheckedChange else { _ -> }

internal fun booleanToggleClick(checked: Boolean, onCheckedChange: (Boolean) -> Unit): () -> Unit =
    { onCheckedChange(!checked) }

@Composable
internal fun Modifier.lyricToggleModifier(
    enabled: Boolean,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
): Modifier = this
    .fillMaxWidth()
    .clickable(enabled = enabled, onClick = booleanToggleClick(checked, onCheckedChange))

internal class LyricBehaviorSheetState(initialOffset: Long) {
    var currentOffset by mutableLongStateOf(initialOffset)
        private set

    private var committedOffset = initialOffset

    val sliderRange: LyricOffsetSliderRange get() = resolveLyricOffsetSliderRange(currentOffset)

    /** 只有真正变过的值才需要写库，避免「完成」重复提交同一偏移 */
    val hasPendingOffsetCommit: Boolean get() = currentOffset != committedOffset

    fun setSliderValue(value: Float) {
        currentOffset = snapLyricOffset(value)
    }

    fun markOffsetCommitted() {
        committedOffset = currentOffset
    }
}

internal class LyricBehaviorActionOwner(
    private val scope: CoroutineScope,
    private val settingsRepo: SettingsRepository,
    private val song: SongItem,
    private val offsetState: LyricBehaviorSheetState,
    private val onOffsetCommitted: () -> Unit
) {
    fun setTranslation(enabled: Boolean) {
        scope.launch { settingsRepo.setShowLyricTranslation(enabled) }
    }

    fun setPhonetic(enabled: Boolean) {
        scope.launch { settingsRepo.setLyricTranslationUsePhonetic(enabled) }
    }

    fun commitOffset() {
        if (!offsetState.hasPendingOffsetCommit) return
        val offset = offsetState.currentOffset
        offsetState.markOffsetCommitted()
        // 面板关闭会回收 rememberCoroutineScope，最后一次拖动触发的写入会被取消，
        // 表现成「保存的总是上一次的数值」，所以提交必须挂在应用级作用域上
        AppContainer.launchBackgroundIo {
            PlayerManager.updateUserLyricOffset(song, offset)
        }
        onOffsetCommitted()
    }
}

internal class LyricFontSizeSheetState(initialLyric: Float, initialTranslation: Float) {
    private var lastExternalLyric = initialLyric
    private var lastExternalTranslation = initialTranslation
    var lyricValue by mutableFloatStateOf(normalizeLyricFontScale(initialLyric))
        private set
    var translationValue by mutableFloatStateOf(normalizeLyricFontScale(initialTranslation))
        private set

    fun updateLyricFromSlider(value: Float) {
        lyricValue = value
    }

    fun updateTranslationFromSlider(value: Float) {
        translationValue = value
    }

    fun syncExternalInputs(lyric: Float, translation: Float) {
        if (lastExternalLyric != lyric) {
            lastExternalLyric = lyric
            lyricValue = normalizeLyricFontScale(lyric)
        }
        if (lastExternalTranslation != translation) {
            lastExternalTranslation = translation
            translationValue = normalizeLyricFontScale(translation)
        }
    }
}

@Composable
fun LyricOffsetSheet(song: SongItem, onDismiss: () -> Unit) {
    LyricBehaviorSheet(
        song = song,
        hasPhoneticLyrics = false,
        onDismiss = onDismiss
    )
}

@Composable
fun LyricBehaviorSheet(
    song: SongItem,
    hasTranslationLyrics: Boolean = true,
    hasPhoneticLyrics: Boolean,
    onDismiss: () -> Unit
) {
    // 面板开着时也会换歌，不能把上一首的偏移带给下一首
    val offsetState = remember(song.stableKey()) { LyricBehaviorSheetState(song.userLyricOffsetMs) }
    LyricTranslationSettingLayer(song, offsetState, hasTranslationLyrics, hasPhoneticLyrics, onDismiss)
}

@Composable
private fun LyricTranslationSettingLayer(
    song: SongItem,
    offsetState: LyricBehaviorSheetState,
    hasTranslationLyrics: Boolean,
    hasPhoneticLyrics: Boolean,
    onDismiss: () -> Unit
) {
    val settingsRepo = AppContainer.settingsRepo
    val showLyricTranslation by settingsRepo.showLyricTranslationFlow.collectAsStateWithLifecycle(initialValue = true)
    LyricPhoneticSettingLayer(
        song,
        offsetState,
        hasTranslationLyrics,
        hasPhoneticLyrics,
        showLyricTranslation,
        onDismiss
    )
}

@Composable
private fun LyricPhoneticSettingLayer(
    song: SongItem,
    offsetState: LyricBehaviorSheetState,
    hasTranslationLyrics: Boolean,
    hasPhoneticLyrics: Boolean,
    showLyricTranslation: Boolean,
    onDismiss: () -> Unit
) {
    val settingsRepo = AppContainer.settingsRepo
    val lyricTranslationUsePhonetic by settingsRepo
        .lyricTranslationUsePhoneticFlow
        .collectAsStateWithLifecycle(initialValue = false)
    LyricBehaviorActionLayer(
        song,
        offsetState,
        hasTranslationLyrics,
        hasPhoneticLyrics,
        showLyricTranslation,
        lyricTranslationUsePhonetic,
        onDismiss
    )
}

@Composable
private fun LyricBehaviorActionLayer(
    song: SongItem,
    offsetState: LyricBehaviorSheetState,
    hasTranslationLyrics: Boolean,
    hasPhoneticLyrics: Boolean,
    showLyricTranslation: Boolean,
    lyricTranslationUsePhonetic: Boolean,
    onDismiss: () -> Unit
) {
    val scope = rememberStorageSafeScope()
    val alignment = LocalShownLyrics.current?.wordAlignment
    val actions = remember(song, offsetState, alignment) {
        LyricBehaviorActionOwner(scope, AppContainer.settingsRepo, song, offsetState) { alignment?.onOffsetCommitted() }
    }
    // 尺子还在滑的时候面板就关了，也要记住停下的位置
    DisposableEffect(actions) { onDispose(actions::commitOffset) }
    val phoneticSwitchEnabled = isLyricPhoneticSwitchEnabled(showLyricTranslation, hasPhoneticLyrics)
    val phoneticSwitchChecked = isLyricPhoneticSwitchChecked(
        showLyricTranslation,
        hasPhoneticLyrics,
        lyricTranslationUsePhonetic
    )

    LyricBehaviorContent(
        offsetState = offsetState,
        hasTranslationLyrics = hasTranslationLyrics,
        hasPhoneticLyrics = hasPhoneticLyrics,
        showLyricTranslation = showLyricTranslation,
        phoneticSwitchEnabled = phoneticSwitchEnabled,
        phoneticSwitchChecked = phoneticSwitchChecked,
        onTranslationChange = actions::setTranslation,
        onPhoneticChange = actions::setPhonetic,
        onOffsetCommit = actions::commitOffset,
        onDismiss = {
            // 直接点「完成」时也要落库，不能只依赖松手回调
            actions.commitOffset()
            onDismiss()
        },
        chineseConversion = { LyricChineseConversionToggle() },
        wordAlignment = { LyricWordAlignmentToggle() },
        calibration = { onCalibrated -> LyricOffsetCalibration(song, offsetState, onCalibrated) },
        preview = {
            LyricBehaviorLivePreview(
                song = song,
                offsetState = offsetState,
                mode = resolveLyricsSecondaryLineMode(
                    showLyricTranslation, phoneticSwitchChecked, hasTranslationLyrics, hasPhoneticLyrics
                )
            )
        }
    )
}

/** 播放页用的偏移里已经含有这首歌存下的那一份，拖动时换成尺子上的 */
@Composable
private fun LyricBehaviorLivePreview(
    song: SongItem,
    offsetState: LyricBehaviorSheetState,
    mode: LyricsSecondaryLineMode
) {
    val shown = LocalShownLyrics.current ?: return
    LyricBehaviorPreview(shown, offsetState.currentOffset - song.userLyricOffsetMs, mode)
}

@Composable
internal fun LyricBehaviorContent(
    offsetState: LyricBehaviorSheetState,
    hasTranslationLyrics: Boolean,
    hasPhoneticLyrics: Boolean,
    showLyricTranslation: Boolean,
    phoneticSwitchEnabled: Boolean,
    phoneticSwitchChecked: Boolean,
    onTranslationChange: (Boolean) -> Unit,
    onPhoneticChange: (Boolean) -> Unit,
    onOffsetCommit: () -> Unit,
    onDismiss: () -> Unit,
    calibration: @Composable (onCalibrated: (Long) -> Unit) -> Unit,
    chineseConversion: @Composable () -> Unit = {},
    wordAlignment: @Composable () -> Unit = {},
    preview: @Composable () -> Unit = {}
) {
    LyricSettingsPanel(CoreCommonR.string.lyrics_adjust_behavior, onDismiss) {
        preview()
        LyricSettingsCard {
            LyricTranslationToggle(
                copy = lyricTranslationToggleCopy(hasTranslationLyrics, hasPhoneticLyrics),
                checked = showLyricTranslation,
                onCheckedChange = onTranslationChange
            )
            LyricPhoneticToggle(
                visible = hasTranslationLyrics,
                translationEnabled = showLyricTranslation,
                hasPhonetic = hasPhoneticLyrics,
                enabled = phoneticSwitchEnabled,
                checked = phoneticSwitchChecked,
                onCheckedChange = onPhoneticChange
            )
            chineseConversion()
            wordAlignment()
        }
        LyricOffsetControls(offsetState, onOffsetCommit, calibration)
    }
}

@Composable
private fun LyricTranslationToggle(
    copy: LyricTranslationToggleCopy,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    LyricSettingRow(stringResource(copy.title), checked, onCheckedChange, divider = false) {
        LyricRowHint(copy.description?.let { stringResource(it) })
    }
}

@Composable
private fun LyricPhoneticToggle(
    visible: Boolean,
    translationEnabled: Boolean,
    hasPhonetic: Boolean,
    enabled: Boolean,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    if (!visible) return
    LyricSettingRow(
        title = stringResource(CoreCommonR.string.lyrics_translation_use_phonetic),
        checked = checked,
        onCheckedChange = lyricPhoneticSwitchAction(hasPhonetic, onCheckedChange),
        enabled = enabled
    ) {
        LyricRowHint(stringResource(lyricPhoneticHint(translationEnabled, hasPhonetic)))
    }
}

@Composable
fun LyricFontSizeSheet(
    currentLyricScale: Float,
    currentTranslationScale: Float,
    onLyricScaleCommit: (Float) -> Unit,
    onTranslationScaleCommit: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    LyricFontSizeStateContent(
        currentLyricScale,
        currentTranslationScale,
        onLyricScaleCommit,
        onTranslationScaleCommit,
        onDismiss
    )
}

@Composable
private fun LyricFontSizeStateContent(
    currentLyricScale: Float,
    currentTranslationScale: Float,
    onLyricScaleCommit: (Float) -> Unit,
    onTranslationScaleCommit: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    val state = remember { LyricFontSizeSheetState(currentLyricScale, currentTranslationScale) }
    SyncExternalLyricFontInputs(state, currentLyricScale, currentTranslationScale)
    LyricFontSizeContent(state, onLyricScaleCommit, onTranslationScaleCommit, onDismiss)
}

@Composable
private fun SyncExternalLyricFontInputs(
    state: LyricFontSizeSheetState,
    currentLyricScale: Float,
    currentTranslationScale: Float
) {
    SideEffect(lyricFontInputSyncAction(state, currentLyricScale, currentTranslationScale))
}

internal fun lyricFontInputSyncAction(
    state: LyricFontSizeSheetState,
    lyric: Float,
    translation: Float
): () -> Unit = { state.syncExternalInputs(lyric, translation) }

@Composable
private fun LyricFontSizeContent(
    state: LyricFontSizeSheetState,
    onLyricScaleCommit: (Float) -> Unit,
    onTranslationScaleCommit: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    LyricSettingsPanel(
        title = CoreCommonR.string.lyrics_font_size,
        onDone = lyricFontSizeDoneAction(state, onLyricScaleCommit, onTranslationScaleCommit, onDismiss)
    ) {
        Text(
            text = stringResource(CoreCommonR.string.settings_lyrics_font_scale_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LyricScaleSlider(state, onLyricScaleCommit)
        TranslationScaleSlider(state, onTranslationScaleCommit)
    }
}

@Composable
private fun LyricScaleSlider(state: LyricFontSizeSheetState, onCommit: (Float) -> Unit) {
    SheetLyricFontScaleSlider(
        title = stringResource(CoreCommonR.string.settings_lyrics_lyric_font_size),
        currentScale = state.lyricValue,
        onScaleChange = state::updateLyricFromSlider,
        onScaleCommit = { onCommit(normalizeLyricFontScale(state.lyricValue)) },
        sampleText = stringResource(CoreCommonR.string.nowplaying_lyrics_sample),
        sampleBaseSizeSp = 18f
    )
}

@Composable
private fun TranslationScaleSlider(state: LyricFontSizeSheetState, onCommit: (Float) -> Unit) {
    SheetLyricFontScaleSlider(
        title = stringResource(CoreCommonR.string.settings_lyrics_translation_font_size),
        currentScale = state.translationValue,
        onScaleChange = state::updateTranslationFromSlider,
        onScaleCommit = { onCommit(normalizeLyricFontScale(state.translationValue)) },
        sampleText = stringResource(CoreCommonR.string.settings_lyrics_translation_sample),
        sampleBaseSizeSp = 14f
    )
}

internal fun lyricFontSizeDoneAction(
    state: LyricFontSizeSheetState,
    onLyricScaleCommit: (Float) -> Unit,
    onTranslationScaleCommit: (Float) -> Unit,
    onDismiss: () -> Unit
): () -> Unit = {
        onLyricScaleCommit(normalizeLyricFontScale(state.lyricValue))
        onTranslationScaleCommit(normalizeLyricFontScale(state.translationValue))
        onDismiss()
}

@Composable
private fun SheetLyricFontScaleSlider(
    title: String,
    currentScale: Float,
    onScaleChange: (Float) -> Unit,
    onScaleCommit: () -> Unit,
    sampleText: String,
    sampleBaseSizeSp: Float
) {
    LyricSettingsCard {
        Column(Modifier.padding(horizontal = LyricRowPadding, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                RollingText(
                    text = "${(currentScale * 100).roundToInt()}%",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold)
                )
            }
            LyricSettingsSlider(
                value = currentScale,
                onValueChange = onScaleChange,
                onValueChangeFinished = onScaleCommit,
                valueRange = MIN_LYRIC_FONT_SCALE..MAX_LYRIC_FONT_SCALE,
                steps = 10
            )
            Text(
                text = sampleText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                textAlign = TextAlign.Center,
                fontSize = scaledLyricFontSize(sampleBaseSizeSp, currentScale).sp
            )
        }
    }
}

@Composable
private fun LyricSettingsSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int
) {
    if (NeriDesign.isClean) {
        MiuixSettingsSlider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps
        )
    } else {
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps
        )
    }
}
