package moe.ouom.neriplayer.platform.youtube.api.web

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.youtube.api.transport.isYouTubeSessionRotationRequest

/**
 * 后台 WebView 只借用存档里的会话, 不许自己续期
 *
 * 页面脚本续出来的新 *PSIDTS 只会留在 WebView, 存档拿着被顶掉的旧值继续发请求,
 * 两条线并存一段时间后 Google 会让其中一方失效, 表现就是登录态莫名其妙掉了;
 * 续期统一走 HTTP 轮换, 结果写回存档再同步给 WebView
 */
fun interceptYouTubeSessionRotation(request: WebResourceRequest?): WebResourceResponse? {
    val url = request?.url ?: return null
    if (!isYouTubeSessionRotationRequest(url.host, url.path)) return null
    return WebResourceResponse(
        "text/plain",
        "utf-8",
        204,
        "No Content",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0))
    )
}

internal val YOUTUBE_BACKGROUND_WEBVIEW_GUARD_ORIGIN_RULES: Set<String> = setOf(
    "https://www.youtube.com",
    "https://music.youtube.com"
)

internal fun buildYouTubeBackgroundMediaSessionGuardScript(): String {
    return """
        (() => {
          try {
            const mediaSession = globalThis.navigator?.mediaSession;
            if (!mediaSession) {
              return;
            }
            const noop = function() {};
            const patch = (target) => {
              if (!target || typeof target.setPositionState !== 'function') {
                return;
              }
              Object.defineProperty(target, 'setPositionState', {
                configurable: true,
                writable: true,
                value: noop
              });
            };
            patch(globalThis.MediaSession?.prototype);
            patch(mediaSession);
          } catch (error) {}
        })();
    """.trimIndent()
}

fun installYouTubeBackgroundWebViewGuard(
    webView: WebView,
    logTag: String
): ScriptHandler? {
    val scriptHandler = if (
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    ) {
        runCatching {
            WebViewCompat.addDocumentStartJavaScript(
                webView,
                buildYouTubeBackgroundMediaSessionGuardScript(),
                YOUTUBE_BACKGROUND_WEBVIEW_GUARD_ORIGIN_RULES
            )
        }.onFailure { error ->
            NPLogger.w(logTag, "Failed to install YouTube background WebView guard", error)
        }.getOrNull()
    } else {
        NPLogger.d(logTag, "Document-start script unsupported for YouTube background WebView guard")
        null
    }

    if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
        runCatching {
            WebViewCompat.setAudioMuted(webView, true)
        }.onFailure { error ->
            NPLogger.w(logTag, "Failed to mute YouTube background WebView audio", error)
        }
    }

    return scriptHandler
}

fun removeYouTubeBackgroundWebViewGuard(scriptHandler: ScriptHandler?) {
    if (scriptHandler == null) {
        return
    }
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        return
    }
    runCatching {
        scriptHandler.remove()
    }
}
