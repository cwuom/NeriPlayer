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
 * File: moe.ouom.neriplayer.ui.viewmodel.auth/YouTubeAuthViewModel
 * Created: 2026/3/16
 */

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.youtube.api.auth.fromJson
import moe.ouom.neriplayer.platform.youtube.api.auth.hasEffectiveAuth
import moe.ouom.neriplayer.platform.youtube.api.auth.normalized
import android.app.Application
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
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthHealth
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthState
import moe.ouom.neriplayer.platform.youtube.api.auth.evaluateYouTubeAuthHealth
import moe.ouom.neriplayer.platform.youtube.auth.parseYouTubeAuthBundleFromRaw

private const val TAG = "YouTubeAuthViewModel"

data class YouTubeAuthUiState(
    val health: YouTubeAuthHealth = evaluateYouTubeAuthHealth(YouTubeAuthBundle()),
    val hasSavedAuth: Boolean = false
)

sealed interface YouTubeAuthEvent {
    data class ShowSnack(val message: UiText) : YouTubeAuthEvent
    data object LoginSuccess : YouTubeAuthEvent
}

class YouTubeAuthViewModel(app: Application) : AndroidViewModel(app) {
    private val repo by lazy { AppContainer.youtubeAuthRepo }

    private val _uiState = MutableStateFlow(YouTubeAuthUiState())
    val uiState: StateFlow<YouTubeAuthUiState>
        get() = _uiState.asStateFlow()

    private val _events = Channel<YouTubeAuthEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()
    init {
        viewModelScope.launch(Dispatchers.IO) {
            val initialHealth = repo.getAuthHealth()
            val hasSavedAuth = repo.getAuthOnce().hasEffectiveAuth()
            _uiState.update { current ->
                current.copy(
                    health = initialHealth,
                    hasSavedAuth = hasSavedAuth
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
            repo.authFlow.collect { bundle ->
                _uiState.update { current ->
                    current.copy(hasSavedAuth = bundle.hasEffectiveAuth())
                }
            }
        }
    }

    fun refreshAuthHealth() {
        viewModelScope.launch(Dispatchers.IO) {
            repo.refreshHealth()
            val health = repo.getAuthHealthOnce()
            _uiState.update { current ->
                current.copy(health = health)
            }
        }
    }

    fun clearAuth() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                AppContainer.changeYouTubeAuth { repo.clear() }
            } catch (error: IOException) {
                NPLogger.w(TAG, "YouTube logout failed: saved session not cleared", error)
                emitSnack(UiText.Resource(CoreCommonR.string.auth_storage_clear_failed))
                return@launch
            }
            NPLogger.i(TAG, "YouTube logged out")
            _events.send(
                YouTubeAuthEvent.ShowSnack(
                    UiText.Resource(CoreCommonR.string.auth_cookie_cleared)
                )
            )
        }
    }

    fun importAuthFromJson(json: String) {
        importAuthBundle(YouTubeAuthBundle.fromJson(json))
    }

    fun importCookiesFromRaw(raw: String) {
        if (raw.isBlank()) {
            emitSnack(UiText.Resource(CoreCommonR.string.auth_cookie_empty))
            return
        }

        val parsedBundle = parseYouTubeAuthBundleFromRaw(
            raw = raw,
            savedAt = System.currentTimeMillis()
        )
        if (parsedBundle == null) {
            NPLogger.w(TAG, "YouTube cookie import rejected: nothing parsed, inputLength=${raw.length}")
            emitSnack(UiText.Resource(CoreCommonR.string.auth_cookie_invalid))
            return
        }

        importAuthBundle(parsedBundle)
    }

    private fun importAuthBundle(bundle: YouTubeAuthBundle) {
        viewModelScope.launch(Dispatchers.IO) {
            val normalized = bundle.normalized(
                savedAt = bundle.savedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
            val health = evaluateYouTubeAuthHealth(normalized)
            if (health.state == YouTubeAuthState.Missing) {
                NPLogger.w(TAG, "YouTube login rejected: login cookies missing, found=${health.loginCookieKeys}")
                _events.send(
                    YouTubeAuthEvent.ShowSnack(
                        UiText.Resource(CoreCommonR.string.settings_youtube_auth_missing)
                    )
                )
                return@launch
            }

            try {
                AppContainer.changeYouTubeAuth { repo.saveAuth(normalized) }
            } catch (error: IOException) {
                NPLogger.w(TAG, "YouTube login not saved: state=${health.state}", error)
                emitSnack(UiText.Resource(CoreCommonR.string.auth_storage_save_failed))
                return@launch
            }
            _uiState.value = YouTubeAuthUiState(
                health = repo.getAuthHealthOnce(),
                hasSavedAuth = true
            )
            NPLogger.i(TAG, "YouTube login saved: state=${health.state}, cookieKeys=${health.loginCookieKeys}")
            _events.send(YouTubeAuthEvent.LoginSuccess)
        }
    }

    private fun emitSnack(message: UiText) {
        viewModelScope.launch {
            _events.send(YouTubeAuthEvent.ShowSnack(message))
        }
    }
}
