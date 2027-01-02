package moe.ouom.neriplayer.ui.viewmodel.debug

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
 * File: moe.ouom.neriplayer.ui.viewmodel.debug/NeteaseAuthViewModel
 * Created: 2025/8/9
 */

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.auth.web.WebLoginPlatform
import moe.ouom.neriplayer.data.auth.web.clearWebViewLoginState
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthHealth
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthState
import moe.ouom.neriplayer.network.http.parsing.parseRawCookieText
import moe.ouom.neriplayer.platform.netease.api.auth.NeteasePhoneLoginClient
import moe.ouom.neriplayer.platform.netease.api.auth.NeteasePhoneLoginResult
import moe.ouom.neriplayer.platform.netease.api.auth.NeteasePhoneNumber
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.parseNeteaseAccountProfileJson
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.failureReason

private const val TAG = "NeteaseAuthViewModel"
private const val NETEASE_DEFAULT_COUNTRY_CODE = "86"
private const val NETEASE_SMS_RESEND_SECONDS = 60
private const val NETEASE_PASSWORD_MAX_LENGTH = 128

enum class NeteasePhoneLoginMode { SMS, PASSWORD }

data class NeteaseAuthUiState(
    val countryCode: String = NETEASE_DEFAULT_COUNTRY_CODE,
    val phone: String = "",
    val captcha: String = "",
    val password: String = "",
    val phoneLoginMode: NeteasePhoneLoginMode = NeteasePhoneLoginMode.SMS,
    val sending: Boolean = false,
    val loggingIn: Boolean = false,
    val countdownSec: Int = 0,
    val isLoggedIn: Boolean = false,
    val health: SavedCookieAuthHealth = SavedCookieAuthHealth(),
    val hasSavedCookies: Boolean = false
)

sealed interface NeteaseAuthEvent {
    data class ShowSnack(val message: UiText) : NeteaseAuthEvent
    data class AskConfirmSend(val masked: String) : NeteaseAuthEvent
    data object LoginSuccess : NeteaseAuthEvent
}

class NeteaseAuthViewModel(app: Application) : AndroidViewModel(app) {

    private val cookieRepo by lazy { AppContainer.neteaseCookieRepo }

    private val api by lazy { AppContainer.neteaseClient }
    private val phoneLogin by lazy { NeteasePhoneLoginClient(app) }

    val uiState: StateFlow<NeteaseAuthUiState>
        field = MutableStateFlow(NeteaseAuthUiState())

    val events: SharedFlow<NeteaseAuthEvent>
        field = MutableSharedFlow<NeteaseAuthEvent>(extraBufferCapacity = 8)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val initialHealth = cookieRepo.getAuthHealth()
            val initialCookies = cookieRepo.getCookiesOnce()
            uiState.update {
                it.copy(
                    health = initialHealth,
                    isLoggedIn = initialHealth.state != SavedCookieAuthState.Missing,
                    hasSavedCookies = initialCookies.isNotEmpty()
                )
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            cookieRepo.cookieFlow.collect { saved ->
                uiState.update {
                    it.copy(
                        hasSavedCookies = saved.isNotEmpty()
                    )
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            cookieRepo.getAccountsOnce()
                .filter { it.userId == null && it.nickname == null && it.avatarUrl == null }
                .forEach { account -> refreshAccountProfile(account.accountId) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            cookieRepo.authHealthFlow.collect { health ->
                uiState.update {
                    it.copy(
                        health = health,
                        isLoggedIn = health.state != SavedCookieAuthState.Missing
                    )
                }
            }
        }
    }

    fun refreshAuthHealth() {
        viewModelScope.launch(Dispatchers.IO) {
            cookieRepo.refreshHealth()
            val health = cookieRepo.getAuthHealthOnce()
            uiState.update {
                it.copy(
                    health = health,
                    isLoggedIn = health.state != SavedCookieAuthState.Missing
                )
            }
        }
    }

    fun clearCookies() {
        viewModelScope.launch(Dispatchers.IO) {
            NPLogger.i(TAG, "NetEase logout requested: state=${uiState.value.health.state}")
            runCatching { api.logout() }.logFallback(TAG) { "NetEase server logout failed, clearing local session only" }
            try {
                val activeId = cookieRepo.getActiveAccountIdOnce()
                if (activeId != null) {
                    // 多账号下旧「退出登录」只退出当前账号，其余账号保留
                    cookieRepo.removeAccount(activeId)
                } else {
                    cookieRepo.clear()
                }
            } catch (_: IOException) {
                emitSnack(UiText.Resource(CoreCommonR.string.auth_storage_clear_failed))
                return@launch
            }
            clearWebViewLoginState(
                context = getApplication(),
                platform = WebLoginPlatform.NETEASE
            )
            events.tryEmit(
                NeteaseAuthEvent.ShowSnack(
                    UiText.Resource(CoreCommonR.string.auth_cookie_cleared)
                )
            )
        }
    }

    /** 切换当前账号；客户端通过 cookieFlow 观察者自动跟随 */
    fun switchAccount(accountId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val account = cookieRepo.getAccountsOnce().firstOrNull { it.accountId == accountId }
            if (cookieRepo.switchAccount(accountId)) {
                NPLogger.i(TAG, "NetEase account switched: ${accountId.take(8)}")
                val name = account?.nickname?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
                    ?: account?.userId?.takeIf { it > 0L }?.toString()
                    ?: accountId.take(8)
                emitSnack(
                    UiText.Resource(
                        CoreCommonR.string.settings_netease_account_switch_success,
                        listOf(name)
                    )
                )
            } else {
                emitSnack(UiText.Resource(CoreCommonR.string.auth_storage_save_failed))
            }
        }
    }

    /** 移除单个账号，不影响其余账号；移除主账号时第一个剩余账号自动补位 */
    fun removeAccount(accountId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                cookieRepo.removeAccount(accountId)
            } catch (_: IOException) {
                emitSnack(UiText.Resource(CoreCommonR.string.auth_storage_clear_failed))
            }
        }
    }

    /** 把某个账号设为主账号，用于主页个性化内容 */
    fun setPrimaryAccount(accountId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!cookieRepo.setPrimaryAccount(accountId)) {
                emitSnack(UiText.Resource(CoreCommonR.string.auth_storage_save_failed))
            }
        }
    }

    fun onCountryCodeChange(new: String) {
        uiState.update { it.copy(countryCode = new.filter(Char::isDigit).take(4)) }
    }

    fun onPhoneChange(new: String) {
        uiState.update { it.copy(phone = new.filter(Char::isDigit).take(15)) }
    }

    fun onCaptchaChange(new: String) {
        uiState.update { it.copy(captcha = new.filter(Char::isDigit).take(10)) }
    }

    fun onPasswordChange(new: String) {
        uiState.update { it.copy(password = new.take(NETEASE_PASSWORD_MAX_LENGTH)) }
    }

    fun onPhoneLoginModeChange(mode: NeteasePhoneLoginMode) {
        uiState.update { it.copy(phoneLoginMode = mode) }
    }

    fun askConfirmSendCaptcha() {
        val phone = currentPhoneOrNull() ?: return
        events.tryEmit(NeteaseAuthEvent.AskConfirmSend("+${phone.countryCode} ${phone.masked}"))
    }

    fun sendCaptcha() {
        val phone = currentPhoneOrNull() ?: return
        val state = uiState.value
        if (state.countdownSec > 0 || state.sending) return
        uiState.update { it.copy(sending = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                when (val result = phoneLogin.sendSmsCode(phone)) {
                    NeteasePhoneLoginResult.CodeSent -> {
                        NPLogger.i(TAG, "NetEase SMS code sent")
                        emitSnack(UiText.Resource(AppR.string.auth_captcha_sent))
                        startCountdown()
                    }
                    else -> emitPhoneLoginFailure(AppR.string.auth_captcha_send_failed, result)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "NetEase SMS code request failed", error)
                emitSnack(UiText.Resource(AppR.string.auth_captcha_send_failed, listOf(failureMessage(error))))
            } finally {
                uiState.update { it.copy(sending = false) }
            }
        }
    }

    fun loginByPhone() {
        val phone = currentPhoneOrNull() ?: return
        val state = uiState.value
        val secret = when (state.phoneLoginMode) {
            NeteasePhoneLoginMode.SMS -> state.captcha.trim()
            NeteasePhoneLoginMode.PASSWORD -> state.password
        }
        if (secret.isEmpty()) {
            emitSnack(UiText.Resource(missingSecretMessage(state.phoneLoginMode)))
            return
        }
        if (state.loggingIn) return
        uiState.update { it.copy(loggingIn = true) }
        NPLogger.i(TAG, "NetEase phone login started: mode=${state.phoneLoginMode}")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = when (state.phoneLoginMode) {
                    NeteasePhoneLoginMode.SMS -> phoneLogin.loginWithSmsCode(phone, secret)
                    NeteasePhoneLoginMode.PASSWORD -> phoneLogin.loginWithPassword(phone, secret)
                }
                if (result is NeteasePhoneLoginResult.Success) {
                    if (saveLoginCookies(result.cookies)) {
                        uiState.update { it.copy(captcha = "", password = "") }
                    }
                } else {
                    emitPhoneLoginFailure(AppR.string.auth_login_failed, result)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "NetEase phone login failed: mode=${state.phoneLoginMode}", error)
                emitSnack(UiText.Resource(AppR.string.auth_login_failed, listOf(failureMessage(error))))
            } finally {
                uiState.update { it.copy(loggingIn = false) }
            }
        }
    }

    private fun emitPhoneLoginFailure(@StringRes template: Int, result: NeteasePhoneLoginResult) {
        NPLogger.w(TAG, "NetEase phone login rejected: ${describePhoneLoginResult(result)}")
        emitSnack(UiText.Resource(template, listOf(neteasePhoneLoginFailureReason(result))))
    }

    fun importCookiesFromMap(map: Map<String, String>) {
        viewModelScope.launch(Dispatchers.IO) {
            if (map.isEmpty()) {
                emitSnack(UiText.Resource(CoreCommonR.string.auth_cookie_empty))
                return@launch
            }
            saveLoginCookies(map)
        }
    }

    fun importCookiesFromRaw(raw: String) {
        val parsed = parseRawCookieText(raw)
        if (parsed.isEmpty()) {
            NPLogger.w(TAG, "NetEase cookie import rejected: nothing parsed, inputLength=${raw.length}")
            emitSnack(UiText.Resource(CoreCommonR.string.auth_cookie_invalid))
            return
        }
        importCookiesFromMap(parsed)
    }

    private fun saveLoginCookies(cookies: Map<String, String>): Boolean {
        val validation = cookieRepo.validateCookies(cookies)
        if (!validation.isAccepted) {
            NPLogger.w(TAG, "NetEase login cookies rejected: keys=${cookies.keys}")
            emitSnack(UiText.Resource(CoreCommonR.string.auth_cookie_invalid))
            return false
        }

        val sanitizedCookies = validation.sanitizedCookies
        val accountId = cookieRepo.saveAccount(sanitizedCookies)
        if (accountId == null) {
            emitSnack(UiText.Resource(CoreCommonR.string.auth_storage_save_failed))
            return false
        }

        uiState.update { it.copy(isLoggedIn = true) }
        NPLogger.i(TAG, "NetEase login saved: accountId=${accountId.take(8)}, keys=${sanitizedCookies.keys}")
        events.tryEmit(NeteaseAuthEvent.LoginSuccess)
        refreshAccountProfile(accountId)
        return true
    }

    /** 登录后异步回填账号资料，让多账号列表能显示昵称与头像 */
    private fun refreshAccountProfile(accountId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val cookies = cookieRepo.getAccountsOnce()
                .firstOrNull { it.accountId == accountId }
                ?.cookies
                .orEmpty()
            if (cookies.isEmpty()) return@launch
            // 独立只读会话避免共享客户端尚未切换授权时读到旧账号
            val client = NeteaseClient.withCookies(cookies)
            try {
                val profile = parseNeteaseAccountProfileJson(client.getCurrentUserAccount()) ?: return@launch
                cookieRepo.updateAccountProfile(
                    accountId,
                    userId = profile.userId,
                    nickname = profile.nickname,
                    avatarUrl = profile.avatarUrl
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.fallback(TAG, "NetEase account profile refresh failed", error)
            } finally {
                client.evictConnections()
            }
        }
    }

    private fun startCountdown() {
        viewModelScope.launch {
            var left = NETEASE_SMS_RESEND_SECONDS
            while (left >= 0) {
                uiState.update { it.copy(countdownSec = left) }
                delay(1000.milliseconds)
                left--
            }
        }
    }

    private fun currentPhoneOrNull(): NeteasePhoneNumber? {
        val state = uiState.value
        if (state.phone.isBlank()) {
            emitSnack(UiText.Resource(AppR.string.auth_phone_required))
            return null
        }
        return NeteasePhoneNumber.parseOrNull(state.countryCode, state.phone)
            ?: null.also { emitSnack(UiText.Resource(AppR.string.auth_phone_invalid)) }
    }

    private fun emitSnack(msg: UiText) {
        events.tryEmit(NeteaseAuthEvent.ShowSnack(msg))
    }

    private fun failureMessage(error: Exception): UiText =
        if (error is IOException) UiText.Resource(AppR.string.auth_network_error)
        else failureReason(error)
}

/** 成功结果带着 Cookie，只能逐类取字段，不能直接拼整个对象 */
private fun describePhoneLoginResult(result: NeteasePhoneLoginResult): String = when (result) {
    is NeteasePhoneLoginResult.RiskControlled -> "risk control, code=${result.code}"
    is NeteasePhoneLoginResult.VerificationRequired -> "verification required, code=${result.code}, message=${result.message}"
    is NeteasePhoneLoginResult.Rejected -> "rejected, code=${result.code}, message=${result.message}"
    NeteasePhoneLoginResult.CodeSent -> "code sent"
    is NeteasePhoneLoginResult.Success -> "success"
}

@StringRes
private fun missingSecretMessage(mode: NeteasePhoneLoginMode): Int = when (mode) {
    NeteasePhoneLoginMode.SMS -> AppR.string.auth_captcha_required
    NeteasePhoneLoginMode.PASSWORD -> AppR.string.auth_password_required
}

/** 风控和额外验证在这里都无法完成，给出下一步该怎么做；普通拒绝原样展示服务端提示 */
internal fun neteasePhoneLoginFailureReason(result: NeteasePhoneLoginResult): UiText = when (result) {
    is NeteasePhoneLoginResult.RiskControlled ->
        UiText.Resource(AppR.string.auth_netease_risk_control, listOf(result.code))
    is NeteasePhoneLoginResult.VerificationRequired ->
        UiText.Resource(AppR.string.auth_netease_verify_unavailable)
    is NeteasePhoneLoginResult.Rejected -> result.message?.let(UiText::Literal)
        ?: UiText.Resource(AppR.string.auth_login_retry)
    NeteasePhoneLoginResult.CodeSent,
    is NeteasePhoneLoginResult.Success -> UiText.Resource(AppR.string.auth_login_retry)
}
