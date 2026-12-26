package moe.ouom.neriplayer.ui.bigscreen.phone

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.mod.AppModPorts
import moe.ouom.neriplayer.ui.bigscreen.component.BigBackHandler
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.screen.mod.account.qrBitmap

private const val TAG = "BigPhoneEntry"
private const val PageAsset = "tv/phone_entry.html"
private val CodeSize = 224.dp

/** 网页开着时的网址；[failed] 表示这台设备没连上局域网，或者端口开不起来 */
private class PhoneEntryLink(val address: String? = null, val failed: Boolean = false)

/**
 * 显示一个二维码，手机扫了以后在网页上填 [form]，发过来的内容交给 [onEntered]
 *
 * 手机和电视要在同一个网络里。这一块不显示了，网页也就关了
 */
@Composable
internal fun BigPhoneEntry(form: PhoneEntryForm, onBack: () -> Unit, onEntered: (PhoneEntry) -> Unit) {
    val context = LocalContext.current
    val text = PhoneEntryText(
        language = LocalConfiguration.current.locales[0].toLanguageTag(),
        title = stringResource(if (form.file == null) AppR.string.tv_phone_entry else AppR.string.tv_phone_file),
        send = stringResource(CoreCommonR.string.action_send),
        sent = stringResource(AppR.string.tv_phone_entry_sent),
        failed = stringResource(AppR.string.tv_phone_entry_failed)
    )
    val entered by rememberUpdatedState(onEntered)
    var link by remember { mutableStateOf(PhoneEntryLink()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        // 按主页键离开时网页也关掉，回来以后换一个新的二维码
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            link = PhoneEntryLink()
            servePhoneEntry(context.applicationContext, text, form) { link = it }?.let { entered(it) }
        }
    }
    BigBackHandler(onBack = onBack)
    val back = remember { FocusRequester() }
    LaunchedEffect(Unit) { back.requestWhenLaidOut() }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (!link.failed) PhoneEntryCode(link.address)
        Text(
            stringResource(if (link.failed) CoreCommonR.string.mcp_unavailable else AppR.string.tv_phone_entry_scan),
            style = BigText.body, color = LocalContentColor.current.copy(alpha = 0.82f), textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        BigButton(stringResource(CoreCommonR.string.action_back), onBack, Modifier.focusRequester(back))
    }
}

/** 二维码画在白底上，深色界面里也扫得出来 */
@Composable
private fun PhoneEntryCode(address: String?) = Box(
    Modifier.size(CodeSize).clip(RoundedCornerShape(14.dp)).background(Color.White), contentAlignment = Alignment.Center
) {
    if (address == null) CircularProgressIndicator() else Image(
        remember(address) { qrBitmap(address) }.asImageBitmap(), stringResource(AppR.string.tv_phone_entry_scan),
        Modifier.fillMaxSize().padding(10.dp), filterQuality = FilterQuality.None
    )
}

/** 开着网页等一份内容。开不起来时返回空，原因已经通过 [onLink] 告诉界面 */
private suspend fun servePhoneEntry(
    context: Context, text: PhoneEntryText, form: PhoneEntryForm, onLink: (PhoneEntryLink) -> Unit
): PhoneEntry? {
    val ports = AppModPorts(context)
    val result = CompletableDeferred<PhoneEntry>()
    var server: PhoneEntryServer? = null
    try {
        val address = withContext(Dispatchers.IO) {
            val host = ports.lanAddress() ?: return@withContext null
            val template = context.assets.open(PageAsset).bufferedReader().use { it.readText() }
            val opened = PhoneEntryServer(template, text, form, ports::isLan, result::complete).also { server = it }
            opened.start()
            opened.address(host)
        }
        onLink(PhoneEntryLink(address, failed = address == null))
        return if (address == null) null else result.await()
    } catch (error: IOException) {
        NPLogger.w(TAG, "Opening the phone form failed", error)
        onLink(PhoneEntryLink(failed = true))
        return null
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { server?.stop() }
    }
}
