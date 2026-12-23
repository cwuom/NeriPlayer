package moe.ouom.neriplayer.ui.screen.tab.settings.auth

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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.auth/SettingsAuthComponents
 * Updated: 2026/3/23
 */

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSegmentedTabs
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.screen.tab.settings.state.collectAsStateWithLifecycleCompat
import moe.ouom.neriplayer.ui.viewmodel.debug.NeteaseAuthViewModel
import moe.ouom.neriplayer.ui.viewmodel.debug.NeteasePhoneLoginMode

@Composable
internal fun NeteaseLoginContent(
    vm: NeteaseAuthViewModel,
    requestLogin: (() -> Unit) -> Unit,
    loginEnabled: Boolean
) {
    val state by vm.uiState.collectAsStateWithLifecycleCompat()
    val busy = state.sending || state.loggingIn
    val modes = NeteasePhoneLoginMode.entries

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MiuixSettingsSegmentedTabs(
            labels = listOf(
                stringResource(CoreCommonR.string.login_phone_mode_sms),
                stringResource(CoreCommonR.string.login_phone_mode_password)
            ),
            selectedIndex = modes.indexOf(state.phoneLoginMode),
            onSelectedIndexChange = { vm.onPhoneLoginModeChange(modes[it]) }
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MiuixSettingsTextField(
                value = state.countryCode,
                onValueChange = vm::onCountryCodeChange,
                label = { Text(stringResource(CoreCommonR.string.login_country_code)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.width(96.dp)
            )
            MiuixSettingsTextField(
                value = state.phone,
                onValueChange = vm::onPhoneChange,
                label = { Text(stringResource(CoreCommonR.string.login_phone_number)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.weight(1f)
            )
        }

        when (state.phoneLoginMode) {
            NeteasePhoneLoginMode.SMS -> {
                MiuixSettingsTextField(
                    value = state.captcha,
                    onValueChange = vm::onCaptchaChange,
                    label = { Text(stringResource(CoreCommonR.string.login_sms_code)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                MiuixSettingsButton(
                    enabled = !busy && state.countdownSec <= 0,
                    onClick = vm::askConfirmSendCaptcha,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ProgressLabel(
                        inProgress = state.sending,
                        progressText = stringResource(CoreCommonR.string.login_sending),
                        text = if (state.countdownSec > 0) {
                            stringResource(CoreCommonR.string.settings_resend_code_countdown, state.countdownSec)
                        } else {
                            stringResource(CoreCommonR.string.login_send_code)
                        }
                    )
                }
            }

            NeteasePhoneLoginMode.PASSWORD -> MiuixSettingsTextField(
                value = state.password,
                onValueChange = vm::onPasswordChange,
                label = { Text(stringResource(CoreCommonR.string.login_password)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        val secretReady = when (state.phoneLoginMode) {
            NeteasePhoneLoginMode.SMS -> state.captcha.isNotBlank()
            NeteasePhoneLoginMode.PASSWORD -> state.password.isNotEmpty()
        }
        MiuixSettingsButton(
            enabled = loginEnabled && !busy && state.phone.isNotBlank() && secretReady,
            onClick = { requestLogin(vm::loginByPhone) },
            modifier = Modifier.fillMaxWidth()
        ) {
            ProgressLabel(
                inProgress = state.loggingIn,
                progressText = stringResource(CoreCommonR.string.login_logging_in),
                text = stringResource(CoreCommonR.string.login_title)
            )
        }

        Text(
            stringResource(CoreCommonR.string.login_phone_privacy_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ProgressLabel(inProgress: Boolean, progressText: String, text: String) {
    if (inProgress) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(modifier = Modifier.size(8.dp))
        Text(progressText)
    } else {
        Text(text)
    }
}
