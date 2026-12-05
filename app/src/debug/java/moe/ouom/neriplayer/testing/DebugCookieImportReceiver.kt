package moe.ouom.neriplayer.testing

import moe.ouom.neriplayer.platform.youtube.api.auth.isUsable
import moe.ouom.neriplayer.platform.youtube.api.auth.normalized

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import java.io.IOException
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.network.http.parsing.parseRawCookieText
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository

class DebugCookieImportReceiver(
    private val biliCookieRepo: () -> BiliCookieRepository = { AppContainer.biliCookieRepo },
    private val neteaseCookieRepo: () -> NeteaseCookieRepository = { AppContainer.neteaseCookieRepo }
) : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            when (intent.action) {
                ACTION_IMPORT_AUTH -> handleImport(intent)
                ACTION_CLEAR_AUTH -> handleClear(intent)
                else -> {
                    resultCode = Activity.RESULT_CANCELED
                    resultData = "unsupported action"
                }
            }
        } catch (_: IOException) {
            fail(PERSISTENCE_FAILURE)
        }
    }

    private fun handleImport(intent: Intent) {
        val platform = intent.getStringExtra(EXTRA_PLATFORM)
            ?.trim()
            ?.lowercase()
            .orEmpty()
        val cookies = parseRawCookieText(
            resolveCookiePayload(intent)
        )
        if (cookies.isEmpty()) {
            resultCode = Activity.RESULT_CANCELED
            resultData = "empty cookie payload"
            return
        }

        when (platform) {
            PLATFORM_BILI -> {
                if (cookies["SESSDATA"].isNullOrBlank()) {
                    fail("missing SESSDATA")
                    return
                }
                biliCookieRepo().saveCookies(cookies)
                succeed(platform, cookies.keys)
            }

            PLATFORM_NETEASE -> {
                val validation = neteaseCookieRepo().validateCookies(cookies)
                if (!validation.isAccepted) {
                    fail("invalid netease cookies")
                    return
                }
                if (!neteaseCookieRepo().saveCookies(validation.sanitizedCookies)) {
                    fail(PERSISTENCE_FAILURE)
                    return
                }
                succeed(platform, validation.sanitizedCookies.keys)
            }

            PLATFORM_YOUTUBE -> {
                val normalized = YouTubeAuthBundle(
                    cookieHeader = cookies.entries.joinToString("; ") { (key, value) -> "$key=$value" },
                    cookies = cookies,
                    savedAt = System.currentTimeMillis()
                ).normalized()
                if (!normalized.isUsable()) {
                    fail("invalid youtube cookies")
                    return
                }
                AppContainer.youtubeAuthRepo.saveAuth(normalized)
                succeed(platform, normalized.cookies.keys)
            }

            else -> fail("unknown platform: $platform")
        }
    }

    private fun handleClear(intent: Intent) {
        when (
            intent.getStringExtra(EXTRA_PLATFORM)
                ?.trim()
                ?.lowercase()
                .orEmpty()
        ) {
            PLATFORM_BILI -> biliCookieRepo().clear()
            PLATFORM_NETEASE -> neteaseCookieRepo().clear()
            PLATFORM_YOUTUBE -> AppContainer.youtubeAuthRepo.clear()
            PLATFORM_ALL, "" -> {
                biliCookieRepo().clear()
                neteaseCookieRepo().clear()
                AppContainer.youtubeAuthRepo.clear()
            }

            else -> {
                fail("unknown platform")
                return
            }
        }
        resultCode = Activity.RESULT_OK
        resultData = "cleared"
    }

    private fun succeed(platform: String, keys: Iterable<String>) {
        resultCode = Activity.RESULT_OK
        resultData = "imported $platform cookies: ${keys.joinToString(",")}"
    }

    private fun fail(message: String) {
        resultCode = Activity.RESULT_CANCELED
        resultData = message
    }

    private fun resolveCookiePayload(intent: Intent): String {
        val encoded = intent.getStringExtra(EXTRA_COOKIE_BASE64).orEmpty()
        if (encoded.isNotBlank()) {
            return runCatching {
                String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrDefault("")
        }
        return intent.getStringExtra(EXTRA_COOKIE).orEmpty()
    }

    companion object {
        private const val PERSISTENCE_FAILURE = "failed to persist auth"

        const val ACTION_IMPORT_AUTH = "moe.ouom.neriplayer.debug.IMPORT_AUTH"
        const val ACTION_CLEAR_AUTH = "moe.ouom.neriplayer.debug.CLEAR_AUTH"

        const val EXTRA_PLATFORM = "platform"
        const val EXTRA_COOKIE = "cookie"
        const val EXTRA_COOKIE_BASE64 = "cookie_base64"

        const val PLATFORM_BILI = "bili"
        const val PLATFORM_NETEASE = "netease"
        const val PLATFORM_YOUTUBE = "youtube"
        const val PLATFORM_ALL = "all"
    }
}
