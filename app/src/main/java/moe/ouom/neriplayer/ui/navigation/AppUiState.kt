package moe.ouom.neriplayer.ui.navigation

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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.navigation/AppUiState
 * Created: 2025/8/19
 */

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.dp

val LocalMiniPlayerHeight = compositionLocalOf { 0.dp }

/**
 * 导航宿主内页面的 Scaffold 内容 inset。底部避让由 [LocalMiniPlayerHeight] 和列表留白负责，
 * 若再吃一次系统导航栏 inset，滚动视口会停在手势条上方，露出一截背景
 */
val NavigationHostPageContentWindowInsets: WindowInsets
    @Composable get() = ScaffoldDefaults.contentWindowInsets.only(
        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
    )

internal val LocalAppDragBounds = compositionLocalOf<State<AppDragBounds>> {
    mutableStateOf(AppDragBounds(null, null))
}
