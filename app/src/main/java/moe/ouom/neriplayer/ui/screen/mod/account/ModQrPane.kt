package moe.ouom.neriplayer.ui.screen.mod.account

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.account.ModQrState
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.viewmodel.mod.ModLoginViewModel

internal val ModLoginViewModel.State.canRenewCode: Boolean
    get() = error != null || code?.state == ModQrState.Expired

/** 二维码画在白底上，深色主题下也扫得出来 */
@Composable
internal fun ModQrPane(state: ModLoginViewModel.State) = Column(
    Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)
) {
    val code = state.code
    if (code != null || state.busy) Box(
        Modifier.size(208.dp).clip(RoundedCornerShape(12.dp)).background(Color.White), contentAlignment = Alignment.Center
    ) {
        if (code == null) CircularProgressIndicator() else Image(
            remember(code.text) { qrBitmap(code.text) }.asImageBitmap(), stringResource(CoreCommonR.string.mod_login_way_qr),
            Modifier.fillMaxSize().padding(8.dp).alpha(if (code.state == ModQrState.Expired) 0.15f else 1f),
            filterQuality = FilterQuality.None
        )
    }
    if (code != null) Text(
        code.hint.takeIf { it.isNotBlank() && code.state == ModQrState.Waiting } ?: stringResource(qrMessage(code.state)),
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
    )
}

private fun qrMessage(state: ModQrState): Int = when (state) {
    ModQrState.Scanned -> CoreCommonR.string.mod_login_qr_scanned
    ModQrState.Expired -> CoreCommonR.string.mod_login_qr_expired
    ModQrState.Waiting, ModQrState.Done -> CoreCommonR.string.mod_login_qr_waiting
}

/** 一格一个像素，放大交给显示的时候做 */
internal fun qrBitmap(text: String): Bitmap {
    val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 1)
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    val pixels = IntArray(matrix.width * matrix.height) { index ->
        if (matrix[index % matrix.width, index / matrix.width]) AndroidColor.BLACK else AndroidColor.WHITE
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.RGB_565)
}
