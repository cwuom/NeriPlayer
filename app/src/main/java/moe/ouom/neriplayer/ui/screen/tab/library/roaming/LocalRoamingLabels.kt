package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingKind
import moe.ouom.neriplayer.data.roaming.RoamingLanguage
import moe.ouom.neriplayer.data.roaming.RoamingScene
import moe.ouom.neriplayer.ui.component.insight.labelRes

/** 平台的曲风只有中文名，常见的换成界面语言，其余照原样显示 */
private val GenreLabels: Map<String, Int> = mapOf(
    "摇滚" to CoreCommonR.string.roaming_mode_rock,
    "民谣" to CoreCommonR.string.roaming_mode_folk,
    "电子" to CoreCommonR.string.roaming_mode_electronic,
    "说唱" to CoreCommonR.string.roaming_mode_rap,
    "嘻哈说唱" to CoreCommonR.string.roaming_mode_rap,
    "节奏布鲁斯" to CoreCommonR.string.roaming_mode_rhythm_blues,
    "R&B" to CoreCommonR.string.roaming_mode_rhythm_blues,
    "爵士" to CoreCommonR.string.roaming_mode_jazz,
    "古典" to CoreCommonR.string.roaming_mode_gudian,
    "布鲁斯" to CoreCommonR.string.roaming_mode_blue,
    "蓝调" to CoreCommonR.string.roaming_mode_blue,
    "乡村" to CoreCommonR.string.roaming_mode_country,
    "拉丁" to CoreCommonR.string.roaming_mode_latin,
    "国风" to CoreCommonR.string.roaming_mode_guofeng,
    "流行" to CoreCommonR.string.local_roaming_pop
)

@StringRes
private fun RoamingLanguage.labelRes(): Int = when (this) {
    RoamingLanguage.CHINESE -> CoreCommonR.string.local_roaming_chinese
    RoamingLanguage.JAPANESE -> CoreCommonR.string.roaming_mode_japanese
    RoamingLanguage.KOREAN -> CoreCommonR.string.local_roaming_korean
    RoamingLanguage.WESTERN -> CoreCommonR.string.roaming_mode_english
}

@StringRes
internal fun RoamingScene.labelRes(): Int = when (this) {
    RoamingScene.STUDY -> CoreCommonR.string.local_roaming_study
    RoamingScene.WORKOUT -> CoreCommonR.string.roaming_mode_exercise
    RoamingScene.COMMUTE -> CoreCommonR.string.roaming_mode_commute
    RoamingScene.CAFE -> CoreCommonR.string.roaming_mode_coffee_shop
    RoamingScene.SLEEP -> CoreCommonR.string.roaming_mode_sleep_help
}

@Composable
internal fun roamingKindLabel(kind: RoamingKind): String = when (kind) {
    RoamingKind.Instrumental -> stringResource(CoreCommonR.string.local_roaming_instrumental)
    is RoamingKind.Language -> stringResource(kind.language.labelRes())
    is RoamingKind.Genre -> GenreLabels[kind.name]?.let { stringResource(it) } ?: kind.name
}

/** 自动歌单的名字，也是正在漫游什么；哪一项都没限时就叫本地漫游 */
@Composable
internal fun roamingChoiceLabel(choice: RoamingChoice): String = listOfNotNull(
    choice.feeling?.let { stringResource(it.face.labelRes()) },
    choice.scene?.let { stringResource(it.labelRes()) },
    // 类型之间是“或”，和其他几项的“且”分开写
    choice.kinds.sortedWith(RoamingKind.Order).map { roamingKindLabel(it) }.joinToString("/").ifEmpty { null }
).joinToString(" · ").ifEmpty { stringResource(CoreCommonR.string.local_roaming_title) }
