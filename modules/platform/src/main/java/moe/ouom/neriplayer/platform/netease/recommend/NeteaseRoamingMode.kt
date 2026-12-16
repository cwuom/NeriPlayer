package moe.ouom.neriplayer.platform.netease.recommend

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
 * File: moe.ouom.neriplayer.platform.netease.recommend/NeteaseRoamingMode
 * Created: 2026/12/16
 */

/** 私人漫游模式在选择面板里的分组 */
enum class NeteaseRoamingGroup { MODE, SCENE, MOOD, GENRE, LANGUAGE }

/**
 * 一个私人漫游模式。
 *
 * [id] 是持久化和界面使用的稳定标识；[mode] / [subMode] 是发给网易云的参数。
 * 场景类模式统一走 `SCENE_RCMD`，由 [subMode] 区分具体场景。
 */
data class NeteaseRoamingMode(
    val id: String,
    val group: NeteaseRoamingGroup,
    val mode: String,
    val subMode: String? = null
)

/**
 * 私人漫游模式目录。
 *
 * 网易云没有公开的模式列表接口，各开源客户端都是内置同一张表；
 * 个别代码的拼写（`ORIGINAL_MUSICIAL`、`FRANCH`）是服务端的原样，不能改正。
 */
object NeteaseRoamingModes {
    private const val SCENE_MODE = "SCENE_RCMD"

    val DEFAULT = NeteaseRoamingMode("DEFAULT", NeteaseRoamingGroup.MODE, "DEFAULT")
    val FAMILIAR = NeteaseRoamingMode("FAMILIAR", NeteaseRoamingGroup.MODE, "FAMILIAR")
    val EXPLORE = NeteaseRoamingMode("EXPLORE", NeteaseRoamingGroup.MODE, "EXPLORE")

    private fun scenes(group: NeteaseRoamingGroup, vararg codes: String) =
        codes.map { NeteaseRoamingMode(id = it, group = group, mode = SCENE_MODE, subMode = it) }

    val all: List<NeteaseRoamingMode> = listOf(DEFAULT, FAMILIAR, EXPLORE) +
        scenes(
            NeteaseRoamingGroup.SCENE,
            "EXERCISE", "FOCUS", "SLEEP_HELP", "COMMUTE", "TAKE_SHOWER",
            "COFFEE_SHOP", "RAINY", "GAMES", "DANCE"
        ) +
        scenes(
            NeteaseRoamingGroup.MOOD,
            "NIGHT_EMO", "RELAX", "CHEERFUL", "LYRICAL", "CURE", "SWEET", "INSPIRATIONAL"
        ) +
        scenes(
            NeteaseRoamingGroup.GENRE,
            "RHYTHM_BLUES", "RAP", "ELECTRONIC", "ROCK", "FOLK", "GUOFENG", "LIGHT", "JAZZ",
            "GUDIAN", "BLUE", "PUNK", "LATIN", "COUNTRY", "K_POP", "ACG", "MANYAO",
            "JINGDIAN", "ORIGINAL_MUSICIAL", "MUSICAL", "YINGSHI"
        ) +
        scenes(
            NeteaseRoamingGroup.LANGUAGE,
            "CHINESE", "ENGLISH", "YUEYU", "JAPANESE", "FRANCH", "GLOBAL"
        )

    private val byId = all.associateBy { it.id }

    fun byId(id: String?): NeteaseRoamingMode? = byId[id]

    fun inGroup(group: NeteaseRoamingGroup): List<NeteaseRoamingMode> = all.filter { it.group == group }
}
