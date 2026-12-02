@file:Suppress("DEPRECATION")

package moe.ouom.neriplayer.ui.theme.background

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
 * File: moe.ouom.neriplayer.ui.theme.background/CustomBackground
 * Created: 2025/8/19
 */

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.renderscript.Allocation
import android.renderscript.Element
import android.renderscript.RenderScript
import android.renderscript.ScriptIntrinsicBlur
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil.compose.AsyncImage
import coil.request.CachePolicy
import moe.ouom.neriplayer.common.R as CoreCommonR
import coil.request.ImageRequest
import coil.size.Size
import coil.transform.Transformation
import androidx.compose.material3.MaterialTheme
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale


@Composable
fun CustomBackground(
    imageUri: String?,
    blur: Float,
    alpha: Float,
    modifier: Modifier = Modifier
) {
    if (imageUri != null) {
        val context = LocalContext.current
        val composeResources = LocalResources.current
        val backgroundBaseColor = MaterialTheme.colorScheme.background
        val legacyBlur = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0f else blur

        val imageRequest = remember(context, imageUri, legacyBlur) {
            ImageRequest.Builder(context)
                .data(imageUri.toUri())
                .crossfade(false)
                .diskCachePolicy(CachePolicy.ENABLED)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .networkCachePolicy(CachePolicy.ENABLED)
                .transformations(
                    if (legacyBlur > 0f) {
                        listOf(BlurTransformation(context, radius = legacyBlur))
                    } else {
                        emptyList()
                    }
                )
                .build()
        }

        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(backgroundBaseColor)
            )
            AsyncImage(
                model = imageRequest,
                contentDescription = composeResources.getString(CoreCommonR.string.cd_app_background),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .let { base ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blur > 0f) {
                            base.blur(blur.dp)
                        } else {
                            base
                        }
                    }
                    .alpha(alpha)
            )
        }
    }
}

/**
 * 一个利用 RenderScript 实现高性能高斯模糊的 Coil Transformation
 *
 * @param context Context
 * @param radius 模糊强度, 建议范围 [0, 500]
 * 内部会根据强度调整半径与缩放
 */
class BlurTransformation(
    private val context: Context,
    private val radius: Float,
) : Transformation {

    /**
     * 为 Coil 缓存提供一个唯一的 Key
     * 这样不同模糊半径的图片缓存不会冲突
     */
    override val cacheKey: String = "${this::class.java.name}-$radius"

    override fun equals(other: Any?): Boolean {
        return other is BlurTransformation &&
            radius.toBits() == other.radius.toBits()
    }

    override fun hashCode(): Int = radius.toBits()

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val plan = planBitmapBlur(radius, input.width, input.height) ?: return input
        val targetBitmap = if (plan.downscaled) {
            input.scale(plan.width, plan.height, true)
        } else {
            input
        }
        val output = createBitmap(targetBitmap.width, targetBitmap.height, input.config ?: Bitmap.Config.ARGB_8888)
        SharedBlurRenderScript.blur(context, targetBitmap, output, plan.radius)
        // 模糊图本就没有细节，直接把小图交给绘制阶段放大，不再生成整尺寸副本
        return output
    }
}

private const val MAX_RENDER_SCRIPT_BLUR_RADIUS = 25f
private const val MAX_BLUR_DOWNSCALE = 20f

internal data class BitmapBlurPlan(
    val width: Int,
    val height: Int,
    val radius: Float,
    val downscaled: Boolean,
)

/** 强度不大于 0 或非法时返回 null，调用方不必为一次不需要的模糊创建 RenderScript */
internal fun planBitmapBlur(strength: Float, width: Int, height: Int): BitmapBlurPlan? {
    if (!strength.isFinite() || strength <= 0f) return null
    val scaleFactor = (strength / MAX_RENDER_SCRIPT_BLUR_RADIUS).coerceIn(1f, MAX_BLUR_DOWNSCALE)
    val downscaled = scaleFactor > 1f
    return BitmapBlurPlan(
        width = if (downscaled) (width / scaleFactor).toInt().coerceAtLeast(1) else width,
        height = if (downscaled) (height / scaleFactor).toInt().coerceAtLeast(1) else height,
        radius = strength.coerceIn(0.1f, MAX_RENDER_SCRIPT_BLUR_RADIUS),
        downscaled = downscaled,
    )
}

/** RenderScript 上下文要起一组原生线程，进程内只建一份；模糊对象都是小图，串行执行即可 */
private object SharedBlurRenderScript {
    private var renderScript: RenderScript? = null
    private var script: ScriptIntrinsicBlur? = null

    @Synchronized
    fun blur(context: Context, input: Bitmap, output: Bitmap, radius: Float) {
        val rs = renderScript ?: RenderScript.create(context.applicationContext).also { renderScript = it }
        val blur = script ?: ScriptIntrinsicBlur.create(rs, Element.U8_4(rs)).also { script = it }
        val inputAllocation = Allocation.createFromBitmap(rs, input)
        try {
            // 输出分配可能因内存不足失败，输入分配也要在这里释放
            val outputAllocation = Allocation.createTyped(rs, inputAllocation.type)
            try {
                blur.setRadius(radius)
                blur.setInput(inputAllocation)
                blur.forEach(outputAllocation)
                outputAllocation.copyTo(output)
            } finally {
                outputAllocation.destroy()
            }
        } finally {
            inputAllocation.destroy()
        }
    }
}
