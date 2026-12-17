package moe.ouom.neriplayer.ui.screen.tab.settings.about.icon

import androidx.annotation.StringRes
import java.io.File
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconSelection

@get:StringRes
internal val AppIconPreset.titleRes: Int
    get() = when (this) {
        AppIconPreset.CLASSIC -> R.string.app_icon_classic
        AppIconPreset.SAKURA -> R.string.app_icon_sakura
        AppIconPreset.MINIMAL -> R.string.app_icon_minimal
        AppIconPreset.WAVE -> R.string.app_icon_wave
        AppIconPreset.RIBBON -> R.string.app_icon_ribbon
        AppIconPreset.GOLD -> R.string.app_icon_gold
        AppIconPreset.VINYL -> R.string.app_icon_vinyl
        AppIconPreset.CASSETTE -> R.string.app_icon_cassette
        AppIconPreset.INK -> R.string.app_icon_ink
    }

@get:StringRes
private val AppIconPreset.descriptionRes: Int
    get() = when (this) {
        AppIconPreset.CLASSIC -> R.string.app_icon_classic_desc
        AppIconPreset.SAKURA -> R.string.app_icon_sakura_desc
        AppIconPreset.MINIMAL -> R.string.app_icon_minimal_desc
        AppIconPreset.WAVE -> R.string.app_icon_wave_desc
        AppIconPreset.RIBBON -> R.string.app_icon_ribbon_desc
        AppIconPreset.GOLD -> R.string.app_icon_gold_desc
        AppIconPreset.VINYL -> R.string.app_icon_vinyl_desc
        AppIconPreset.CASSETTE -> R.string.app_icon_cassette_desc
        AppIconPreset.INK -> R.string.app_icon_ink_desc
    }

@get:StringRes
internal val AppIconSelection.titleRes: Int
    get() = if (activeCustomImage != null) R.string.app_icon_custom else preset.titleRes

@get:StringRes
internal val AppIconSelection.descriptionRes: Int
    get() = if (activeCustomImage != null) R.string.app_icon_custom_desc else preset.descriptionRes

private const val CUSTOM_DRAFT = "custom"

/**
 * 面板里点过但还没有应用的选择，用字符串保存，选图返回时界面重建也不会丢
 *
 * @param staged 刚裁好还没有启用的图片，优先于已经在用的那张
 */
internal fun appIconDraft(current: AppIconSelection, draftId: String?, staged: File?): AppIconSelection = when {
    draftId == null -> current
    draftId == CUSTOM_DRAFT -> customIconDraft(current, staged) ?: current
    else -> current.copy(preset = AppIconPreset.fromId(draftId), useCustomImage = false)
}

/** 自选图片那一格代表的选择，还没有选过图片时为空 */
internal fun customIconDraft(current: AppIconSelection, staged: File?): AppIconSelection? =
    (staged ?: current.customImage)?.let { current.copy(customImage = it, useCustomImage = true) }

internal fun appIconDraftId(preset: AppIconPreset?): String = preset?.id ?: CUSTOM_DRAFT

/** 恢复面板时，之前的草稿可能已经启用，也可能被系统连同缓存清掉，这两种都当作没有草稿 */
internal fun usableStagedIcon(current: AppIconSelection, path: String?): File? =
    path?.let(::File)?.takeIf { it.name != current.customImage?.name && it.isFile }
