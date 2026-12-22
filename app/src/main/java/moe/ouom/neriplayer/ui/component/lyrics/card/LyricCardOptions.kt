package moe.ouom.neriplayer.ui.component.lyrics.card

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardAlign
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardFont
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardRatio
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardTheme
import moe.ouom.neriplayer.ui.component.common.NeriSegmentedTabs
import moe.ouom.neriplayer.ui.component.control.Slider
import moe.ouom.neriplayer.ui.component.overlay.SheetActionRow
import moe.ouom.neriplayer.ui.component.overlay.SheetCard
import moe.ouom.neriplayer.ui.component.overlay.SheetCardInset
import moe.ouom.neriplayer.ui.component.overlay.SheetRowInset
import moe.ouom.neriplayer.ui.component.overlay.SheetSwitchRow
import moe.ouom.neriplayer.ui.component.overlay.insetHairline
import moe.ouom.neriplayer.ui.component.overlay.sheetHairlineColor
import moe.ouom.neriplayer.ui.component.settings.ThemeColorPicker
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

private val CardPresetColors = listOf(
    "1C1B20", "F4F0E6", "B5483E", "D88B4C", "C9A94B", "557B5C", "3F6F8F", "5A5996", "B96C88", "80848E"
)
private val SwatchSize = 36.dp
private val ThumbnailWidth = 68.dp
private val LabelWidth = 48.dp

/** 一排版式小样，选中的描边。 */
@Composable
internal fun LyricCardThemeStrip(
    selected: LyricCardTheme,
    thumbnails: Map<LyricCardTheme, Bitmap>,
    onSelect: (LyricCardTheme) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup()
            .padding(horizontal = SheetCardInset - ThumbnailRing),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        LyricCardTheme.entries.forEach { theme ->
            ThemeTile(theme, theme == selected, thumbnails[theme]) { onSelect(theme) }
        }
    }
}

private val ThumbnailRing = 4.dp

@Composable
private fun ThemeTile(theme: LyricCardTheme, selected: Boolean, thumbnail: Bitmap?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .clip(neriRoundedShape(14.dp))
            .selectable(selected, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .border(2.dp, if (selected) colors.primary else Color.Transparent, neriRoundedShape(14.dp))
                .padding(ThumbnailRing)
                .size(ThumbnailWidth, ThumbnailWidth * 4f / 3f)
                .clip(neriRoundedShape(10.dp))
                .background(colors.onSurface.copy(alpha = 0.06f))
        ) {
            if (thumbnail != null) {
                Image(remember(thumbnail) { thumbnail.asImageBitmap() }, null, contentScale = ContentScale.Crop)
            }
        }
        Text(
            text = stringResource(theme.label),
            modifier = Modifier.padding(bottom = 2.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) colors.primary else colors.onSurfaceVariant
        )
    }
}

private val LyricCardTheme.label: Int
    get() = when (this) {
        LyricCardTheme.COVER -> CoreCommonR.string.lyric_card_theme_cover
        LyricCardTheme.POSTER -> CoreCommonR.string.lyric_card_theme_poster
        LyricCardTheme.INSTANT -> CoreCommonR.string.lyric_card_theme_instant
        LyricCardTheme.VINYL -> CoreCommonR.string.lyric_card_theme_vinyl
        LyricCardTheme.LETTER -> CoreCommonR.string.lyric_card_theme_letter
        LyricCardTheme.SOLID -> CoreCommonR.string.lyric_card_theme_solid
        LyricCardTheme.TICKET -> CoreCommonR.string.lyric_card_theme_ticket
    }

/** 图片本身：比例、颜色、用哪张图。 */
@Composable
internal fun LyricCardLookOptions(
    style: LyricCardStyle,
    assets: LyricCardAssets?,
    ownPicture: Boolean,
    onStyleChange: (LyricCardStyle) -> Unit,
    onPickPicture: () -> Unit,
    onResetPicture: () -> Unit
) {
    SheetCard {
        ChoiceRow(
            label = stringResource(CoreCommonR.string.lyric_card_ratio),
            options = LyricCardRatio.entries,
            selected = style.ratio,
            text = { if (it == LyricCardRatio.AUTO) stringResource(CoreCommonR.string.lyric_card_ratio_auto) else it.id },
            onSelect = { onStyleChange(style.copy(ratio = it)) }
        )
        ColorRow(style, assets) { onStyleChange(style.copy(colorHex = it)) }
        if (style.theme == LyricCardTheme.COVER) {
            PercentRow(
                label = stringResource(CoreCommonR.string.lyric_card_blur),
                value = style.blurPercent,
                range = LyricCardStyle.BlurPercentRange,
                onChange = { onStyleChange(style.copy(blurPercent = it)) }
            )
        }
        SheetActionRow(
            title = stringResource(CoreCommonR.string.lyric_card_picture_pick),
            icon = Icons.Outlined.PhotoLibrary,
            onClick = onPickPicture
        )
        if (ownPicture) {
            SheetActionRow(
                title = stringResource(CoreCommonR.string.lyric_card_picture_reset),
                icon = Icons.Outlined.Image,
                onClick = onResetPicture,
                trailing = {}
            )
        }
    }
}

@Composable
internal fun LyricCardTextOptions(style: LyricCardStyle, onStyleChange: (LyricCardStyle) -> Unit) {
    SheetCard {
        ChoiceRow(
            label = stringResource(CoreCommonR.string.lyric_card_font),
            options = LyricCardFont.entries,
            selected = style.effectiveFont,
            text = {
                stringResource(
                    if (it == LyricCardFont.SANS) CoreCommonR.string.lyric_card_font_sans
                    else CoreCommonR.string.lyric_card_font_serif
                )
            },
            onSelect = { onStyleChange(style.copy(font = it)) }
        )
        ChoiceRow(
            label = stringResource(CoreCommonR.string.lyric_card_align),
            options = LyricCardAlign.entries,
            selected = style.effectiveAlign,
            text = {
                stringResource(
                    if (it == LyricCardAlign.START) CoreCommonR.string.lyric_card_align_start
                    else CoreCommonR.string.lyric_card_align_center
                )
            },
            onSelect = { onStyleChange(style.copy(align = it)) }
        )
        PercentRow(
            label = stringResource(CoreCommonR.string.lyric_card_text_size),
            value = style.textPercent,
            range = LyricCardStyle.TextPercentRange,
            onChange = { onStyleChange(style.copy(textPercent = it)) }
        )
    }
}

@Composable
internal fun LyricCardContentOptions(
    style: LyricCardStyle,
    hasTranslation: Boolean,
    onStyleChange: (LyricCardStyle) -> Unit
) {
    SheetCard {
        if (hasTranslation) {
            SheetSwitchRow(
                stringResource(CoreCommonR.string.lyric_card_show_translation),
                style.showTranslation,
                { onStyleChange(style.copy(showTranslation = it)) }
            )
        }
        SheetSwitchRow(
            stringResource(CoreCommonR.string.lyric_card_show_song),
            style.showSongInfo,
            { onStyleChange(style.copy(showSongInfo = it)) }
        )
        SheetSwitchRow(
            stringResource(CoreCommonR.string.lyric_card_show_brand),
            style.showBrand,
            { onStyleChange(style.copy(showBrand = it)) }
        )
    }
}

/** 左边是名称、右边是控件的一行；各行的控件从同一条线开始。[toEdge] 用于能横滑的内容，一直排到卡片边缘。 */
@Composable
private fun ColumnScope.OptionRow(label: String, toEdge: Boolean = false, content: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .insetHairline(sheetHairlineColor, start = SheetRowInset)
            .heightIn(min = 60.dp)
            .padding(start = SheetRowInset, end = if (toEdge) 0.dp else SheetRowInset)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            modifier = Modifier.width(LabelWidth),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
        Box(Modifier.weight(1f).padding(start = 12.dp), contentAlignment = Alignment.CenterStart) { content() }
    }
}

@Composable
private fun <T> ColumnScope.ChoiceRow(
    label: String,
    options: List<T>,
    selected: T,
    text: @Composable (T) -> String,
    onSelect: (T) -> Unit
) = OptionRow(label) {
    NeriSegmentedTabs(
        labels = options.map { text(it) },
        selectedIndex = options.indexOf(selected),
        onSelected = { onSelect(options[it]) }
    )
}

@Composable
private fun ColumnScope.PercentRow(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) = OptionRow(label) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            modifier = Modifier.weight(1f).semantics { contentDescription = label },
            valueRange = range.first.toFloat()..range.last.toFloat()
        )
        Text(
            text = stringResource(CoreCommonR.string.lyric_card_percent, value),
            modifier = Modifier.width(58.dp).padding(start = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun ColumnScope.ColorRow(style: LyricCardStyle, assets: LyricCardAssets?, onChange: (String?) -> Unit) {
    val current = style.colorHex
    val custom = current != null && current !in CardPresetColors
    var pickerStart by rememberSaveable { mutableStateOf<String?>(null) }
    OptionRow(stringResource(CoreCommonR.string.lyric_card_color), toEdge = true) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(end = SheetRowInset),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Swatch(stringResource(CoreCommonR.string.lyric_card_color_auto), current == null, Color.Black, {
                pickerStart = null
                onChange(null)
            }) { FromPicture(assets) }
            CardPresetColors.forEach { hex ->
                val color = hex.toCardColor()
                Swatch(stringResource(CoreCommonR.string.lyric_card_color_value, hex), current == hex, color, {
                    pickerStart = null
                    onChange(hex)
                }) { Box(Modifier.size(SwatchSize).background(color)) }
            }
            Swatch(stringResource(CoreCommonR.string.lyric_card_color_custom), custom, current?.toCardColor() ?: Color.Black, {
                pickerStart = current ?: assets.seedHex()
            }) { Box(Modifier.size(SwatchSize).background(if (custom) SolidOf(current) else Rainbow)) }
        }
    }
    AnimatedVisibility(visible = pickerStart != null) {
        Box(Modifier.padding(start = SheetRowInset, end = SheetRowInset, bottom = 16.dp)) {
            ThemeColorPicker(onColorChanged = onChange, initialHex = pickerStart ?: return@Box)
        }
    }
}

private val Rainbow = Brush.sweepGradient(
    listOf(0xFFE5645A, 0xFFE5B95A, 0xFF7BC26B, 0xFF5AB7C9, 0xFF6C77D6, 0xFFC76BB5, 0xFFE5645A).map { Color(it) }
)

private fun SolidOf(hex: String?): Brush = Brush.linearGradient(List(2) { hex?.toCardColor() ?: Color.Black })

private fun String.toCardColor(): Color = Color(parseCardColor(this) ?: DefaultCardSeed)

private fun LyricCardAssets?.seedHex(): String = "%06X".format((this?.seed ?: DefaultCardSeed) and 0xFFFFFF)

/** 用图片本身当色块，一看就知道颜色从哪来。 */
@Composable
private fun FromPicture(assets: LyricCardAssets?) {
    val art = assets?.art
    if (art == null) {
        Box(Modifier.size(SwatchSize).background(Color(assets?.seed ?: DefaultCardSeed)))
    } else {
        Image(remember(art) { art.asImageBitmap() }, null, Modifier.size(SwatchSize), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun Swatch(
    description: String,
    selected: Boolean,
    color: Color,
    onClick: () -> Unit,
    fill: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(SwatchSize)
            .clip(CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f), CircleShape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        fill()
        if (selected) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (color.luminance() > 0.5f) Color.Black else Color.White
            )
        }
    }
}
