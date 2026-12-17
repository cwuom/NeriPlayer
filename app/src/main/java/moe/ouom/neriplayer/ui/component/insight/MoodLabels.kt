package moe.ouom.neriplayer.ui.component.insight

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.ui.theme.NeriDesign

@StringRes
internal fun MusicMood.labelRes(): Int = when (this) {
    MusicMood.Happy -> CoreCommonR.string.music_mood_happy
    MusicMood.Energetic -> CoreCommonR.string.music_mood_energetic
    MusicMood.Euphoric -> CoreCommonR.string.music_mood_euphoric
    MusicMood.Passionate -> CoreCommonR.string.music_mood_passionate
    MusicMood.Confident -> CoreCommonR.string.music_mood_confident
    MusicMood.Sweet -> CoreCommonR.string.music_mood_sweet
    MusicMood.Romantic -> CoreCommonR.string.music_mood_romantic
    MusicMood.Healing -> CoreCommonR.string.music_mood_healing
    MusicMood.Relaxed -> CoreCommonR.string.music_mood_relaxed
    MusicMood.Calm -> CoreCommonR.string.music_mood_calm
    MusicMood.Dreamy -> CoreCommonR.string.music_mood_dreamy
    MusicMood.Longing -> CoreCommonR.string.music_mood_longing
    MusicMood.Lonely -> CoreCommonR.string.music_mood_lonely
    MusicMood.Sad -> CoreCommonR.string.music_mood_sad
    MusicMood.Heartbroken -> CoreCommonR.string.music_mood_heartbroken
    MusicMood.Melancholy -> CoreCommonR.string.music_mood_melancholy
    MusicMood.Tense -> CoreCommonR.string.music_mood_tense
}

/** 当前主题下某种情绪的颜色。 */
@Composable
internal fun moodColor(mood: MusicMood): Color {
    val onDark = MoodPalette.isOnDark(MaterialTheme.colorScheme.onSurface)
    return remember(mood, onDark) { MoodPalette.color(mood, onDark) }
}

/** 情绪的小图形：五根音柱排出它在进度条上隆起的轮廓，不只靠颜色区分。 */
@Composable
internal fun MoodGlyph(mood: MusicMood, modifier: Modifier = Modifier) {
    val color = moodColor(mood)
    val character = SwellCharacter.of(mood)
    Canvas(modifier.size(GlyphWidth, GlyphHeight)) {
        val bar = size.width / (GLYPH_BARS * 2 - 1)
        repeat(GLYPH_BARS) { index ->
            val lift = character.liftAt((index + 0.5f) / GLYPH_BARS)
            val half = (size.height - bar) / 2f * (0.15f + 0.85f * lift)
            val x = bar * (index * 2 + 0.5f)
            drawLine(color, Offset(x, center.y - half), Offset(x, center.y + half), bar, StrokeCap.Round)
        }
    }
}

private const val GLYPH_BARS = 5
private val GlyphWidth = 15.dp
private val GlyphHeight = 12.dp
private val ChipMinHeight = 30.dp

/**
 * 情绪标签。
 *
 * 文字始终用内容色保证可读，颜色只出现在图形与底色上。
 *
 * @param detail 名称后的补充，例如占比
 * @param onClick 为 null 时只展示
 */
@Composable
internal fun MoodChip(
    mood: MusicMood,
    modifier: Modifier = Modifier,
    detail: String? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val tint = moodColor(mood)
    Row(
        modifier = modifier
            .clip(NeriDesign.tokens.chipShape)
            .background(tint.copy(alpha = if (selected) 0.30f else 0.13f))
            .then(
                if (onClick == null) Modifier
                else Modifier.selectable(selected, role = Role.Button, onClick = onClick)
            )
            .heightIn(min = if (onClick == null) ChipMinHeight else 36.dp)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        MoodGlyph(mood)
        Text(
            stringResource(mood.labelRes()),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (detail != null) Text(
            detail,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 情绪以外的标签，例如曲风。 */
@Composable
internal fun InsightTagChip(text: String, modifier: Modifier = Modifier, detail: String? = null) {
    Row(
        modifier = modifier
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), NeriDesign.tokens.chipShape)
            .heightIn(min = ChipMinHeight)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
        if (detail != null) Text(
            detail,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
