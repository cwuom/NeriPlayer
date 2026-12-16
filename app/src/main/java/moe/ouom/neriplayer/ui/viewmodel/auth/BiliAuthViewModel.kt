package moe.ouom.neriplayer.ui.viewmodel.auth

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
 * File: moe.ouom.neriplayer.ui.viewmodel.auth/BiliAuthViewModel
 * Created: 2025/8/13
 */

import android.app.Application
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.ui.i18n.UiText
import java.io.IOException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.network.http.parsing.parseRawCookieText
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthHealth
import moe.ouom.neriplayer.data.auth.web.clearWebViewLoginState
import moe.ouom.neriplayer.data.auth.web.WebLoginPlatform
import org.json.JSONObject

private const val TAG = "BiliAuthViewModel"

data class BiliAuthUiState(
    val health: SavedCookieAuthHealth = SavedCookieAuthHealth(),
    val hasSavedCookies: Boolean = false
)

sealed interface BiliAuthEvent {
    data class ShowSnack(val message: UiText) : BiliAuthEvent
    data object LoginSuccess : BiliAuthEvent
}

class BiliAuthViewModel(app: Application) : AndroidViewModel(app) {
    private val repo by lazy { AppContainer.biliCookieRepo }

    private val _uiState = MutableStateFlow(BiliAuthUiState())
    val uiState: StateFlow<BiliAuthUiState> = _uiState.asStateFlow()

    private val _events = Channel<BiliAuthEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val initialHealth = repo.getAuthHealth()
            val hasSavedCookies = repo.getCookiesOnce().isNotEmpty()
            _uiState.update { current ->
                current.copy(
                    health = initialHealth,
                    hasSavedCookies = hasSavedCookies
                )
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            repo.authHealthFlow.collect { health ->
                _uiState.update { current ->
                    current.copy(health = health)
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            repo.cookieFlow.collect { cookies ->
                _uiState.update { current ->
                    current.copy(hasSavedCookies = cookies.isNotEmpty())
                }
            }
        }
    }

    fun refreshAuthHealth() {
        viewModelScope.launch(Dispatchers.IO) {
            repo.refreshHealth()
            _uiState.update { current ->
                current.copy(health = repo.getAuthHealthOnce())
            }
        }
    }

    fun clearCookies() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                repo.clear()
            } catch (error: IOException) {
                NPLogger.w(TAG, "Bilibili logout failed: saved session not cleared", error)
                _events.send(
                    BiliAuthEvent.ShowSnack(
                        UiText.Resource(CoreCommonR.string.auth_storage_clear_failed)
                    )
                )
                return@launch
            }
            NPLogger.i(TAG, "Bilibili logged out")
            clearWebViewLoginState(
                context = getApplication(),
                platform = WebLoginPlatform.BILI
            )
            _events.send(
                BiliAuthEvent.ShowSnack(
                    UiText.Resource(CoreCommonR.string.auth_cookie_cleared)
                )
            )
        }
    }

    fun importCookiesFromRaw(raw: String) {
        importCookiesFromMap(parseRawCookieText(raw))
    }

    fun importCookiesFromMap(map: Map<String, String>) {
        viewModelScope.launch(Dispatchers.IO) {
            if (map.isEmpty()) {
                NPLogger.w(TAG, "Bilibili login rejected: no cookies")
                _events.send(
                    BiliAuthEvent.ShowSnack(
                        UiText.Resource(CoreCommonR.string.auth_cookie_empty)
                    )
                )
                return@launch
            }
            if (map["SESSDATA"].isNullOrBlank()) {
                NPLogger.w(TAG, "Bilibili login rejected: session cookie missing, keys=${map.keys}")
                _events.send(
                    BiliAuthEvent.ShowSnack(
                        UiText.Resource(CoreCommonR.string.auth_cookie_invalid)
                    )
                )
                return@launch
            }

            try {
                repo.saveCookies(map)
            } catch (error: IOException) {
                NPLogger.w(TAG, "Bilibili login not saved: keys=${map.keys}", error)
                _events.send(
                    BiliAuthEvent.ShowSnack(
                        UiText.Resource(CoreCommonR.string.auth_storage_save_failed)
                    )
                )
                return@launch
            }
            NPLogger.i(TAG, "Bilibili login saved: keys=${map.keys}")
            _events.send(BiliAuthEvent.LoginSuccess)
        }
    }

    fun parseJsonToMap(json: String): Map<String, String> {
        return runCatching {
            val obj = JSONObject(json)
            val out = linkedMapOf<String, String>()
            val it = obj.keys()
            while (it.hasNext()) {
                val key = it.next()
                out[key] = obj.optString(key, "")
            }
            out
        }.logFailure(TAG) { "Parse Bilibili login cookies failed, length=${json.length}" }.getOrElse { emptyMap() }
    }
}
