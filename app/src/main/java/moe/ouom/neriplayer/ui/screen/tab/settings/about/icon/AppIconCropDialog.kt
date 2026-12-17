package moe.ouom.neriplayer.ui.screen.tab.settings.about.icon

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.appicon.IconCrop
import moe.ouom.neriplayer.ui.component.appicon.appIconShape
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

@Composable
internal fun AppIconCropDialog(image: Bitmap, onConfirm: (IconCrop) -> Unit, onDismiss: () -> Unit) {
    val state = remember(image) { AppIconCropState(image.width, image.height) }
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_icon_crop_title)) },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AppIconCropViewport(image, state)
                Text(
                    text = stringResource(R.string.app_icon_crop_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            HapticTextButton(onClick = { onConfirm(state.crop) }) { Text(stringResource(R.string.app_icon_crop_confirm)) }
        },
        dismissButton = {
            HapticTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) }
        }
    )
}

@Composable
private fun AppIconCropViewport(image: Bitmap, state: AppIconCropState) {
    val bitmap = remember(image) { image.asImageBitmap() }
    // 连续圆角和普通圆角都按边长取比例，画的时候再按实际尺寸生成轮廓
    val shape = appIconShape(CROP_VIEWPORT_REFERENCE)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clipToBounds()
            .pointerInput(state) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val side = size.width.toFloat()
                    state.transform(centroid / side, pan / side, zoom)
                }
            }
    ) {
        val crop = state.crop
        val scale = size.width / crop.size
        withTransform({
            scale(scale, scale, pivot = Offset.Zero)
            translate(-crop.left, -crop.top)
        }) { drawImage(bitmap) }
        val reference = CROP_VIEWPORT_REFERENCE.toPx()
        val outline = shape.createOutline(Size(reference, reference), layoutDirection, this)
        val outside = Path().apply {
            op(Path().apply { addRect(Rect(0f, 0f, reference, reference)) }, Path().apply { addOutline(outline) }, PathOperation.Difference)
        }
        // 只压暗图标形状以外的四个角，看得出成品会裁掉哪里
        withTransform({ scale(size.width / reference, size.width / reference, pivot = Offset.Zero) }) {
            drawPath(outside, Color.Black.copy(alpha = 0.55f))
        }
    }
}

private val CROP_VIEWPORT_REFERENCE = 100.dp
