package moe.ouom.neriplayer.ui.component.playback.roaming

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.component.playback.roaming/NeteaseRoamingLabels
 * Created: 2026/12/16
 */

import androidx.annotation.StringRes
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode

private val RoamingModeTitles: Map<String, Int> = mapOf(
    "DEFAULT" to CoreCommonR.string.roaming_mode_default,
    "FAMILIAR" to CoreCommonR.string.roaming_mode_familiar,
    "EXPLORE" to CoreCommonR.string.roaming_mode_explore,
    "EXERCISE" to CoreCommonR.string.roaming_mode_exercise,
    "FOCUS" to CoreCommonR.string.roaming_mode_focus,
    "SLEEP_HELP" to CoreCommonR.string.roaming_mode_sleep_help,
    "COMMUTE" to CoreCommonR.string.roaming_mode_commute,
    "TAKE_SHOWER" to CoreCommonR.string.roaming_mode_take_shower,
    "COFFEE_SHOP" to CoreCommonR.string.roaming_mode_coffee_shop,
    "RAINY" to CoreCommonR.string.roaming_mode_rainy,
    "GAMES" to CoreCommonR.string.roaming_mode_games,
    "DANCE" to CoreCommonR.string.roaming_mode_dance,
    "NIGHT_EMO" to CoreCommonR.string.roaming_mode_night_emo,
    "RELAX" to CoreCommonR.string.roaming_mode_relax,
    "CHEERFUL" to CoreCommonR.string.roaming_mode_cheerful,
    "LYRICAL" to CoreCommonR.string.roaming_mode_lyrical,
    "CURE" to CoreCommonR.string.roaming_mode_cure,
    "SWEET" to CoreCommonR.string.roaming_mode_sweet,
    "INSPIRATIONAL" to CoreCommonR.string.roaming_mode_inspirational,
    "RHYTHM_BLUES" to CoreCommonR.string.roaming_mode_rhythm_blues,
    "RAP" to CoreCommonR.string.roaming_mode_rap,
    "ELECTRONIC" to CoreCommonR.string.roaming_mode_electronic,
    "ROCK" to CoreCommonR.string.roaming_mode_rock,
    "FOLK" to CoreCommonR.string.roaming_mode_folk,
    "GUOFENG" to CoreCommonR.string.roaming_mode_guofeng,
    "LIGHT" to CoreCommonR.string.roaming_mode_light,
    "JAZZ" to CoreCommonR.string.roaming_mode_jazz,
    "GUDIAN" to CoreCommonR.string.roaming_mode_gudian,
    "BLUE" to CoreCommonR.string.roaming_mode_blue,
    "PUNK" to CoreCommonR.string.roaming_mode_punk,
    "LATIN" to CoreCommonR.string.roaming_mode_latin,
    "COUNTRY" to CoreCommonR.string.roaming_mode_country,
    "K_POP" to CoreCommonR.string.roaming_mode_k_pop,
    "ACG" to CoreCommonR.string.roaming_mode_acg,
    "MANYAO" to CoreCommonR.string.roaming_mode_manyao,
    "JINGDIAN" to CoreCommonR.string.roaming_mode_jingdian,
    "ORIGINAL_MUSICIAL" to CoreCommonR.string.roaming_mode_original_musicial,
    "MUSICAL" to CoreCommonR.string.roaming_mode_musical,
    "YINGSHI" to CoreCommonR.string.roaming_mode_yingshi,
    "CHINESE" to CoreCommonR.string.roaming_mode_chinese,
    "ENGLISH" to CoreCommonR.string.roaming_mode_english,
    "YUEYU" to CoreCommonR.string.roaming_mode_yueyu,
    "JAPANESE" to CoreCommonR.string.roaming_mode_japanese,
    "FRANCH" to CoreCommonR.string.roaming_mode_franch,
    "GLOBAL" to CoreCommonR.string.roaming_mode_global
)

/** 模式的显示名。目录里新增了模式却没配名字时退回「默认」，不让界面崩掉 */
@StringRes
internal fun neteaseRoamingModeTitleRes(mode: NeteaseRoamingMode): Int =
    RoamingModeTitles[mode.id] ?: CoreCommonR.string.roaming_mode_default

internal fun hasNeteaseRoamingModeTitle(mode: NeteaseRoamingMode): Boolean = mode.id in RoamingModeTitles
