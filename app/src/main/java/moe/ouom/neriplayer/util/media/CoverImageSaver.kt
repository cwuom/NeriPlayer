package moe.ouom.neriplayer.util.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.local.media.cover.readEmbeddedPicture
import moe.ouom.neriplayer.data.model.SongItem
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLConnection
import java.text.Normalizer

private val coverRelativePath = "${Environment.DIRECTORY_PICTURES}/NeriPlayer"

/**
 * 把封面保存到系统图片目录，便于相册直接可见
 *
 * 在线封面重新下载，本地封面直接读取。[song] 的内嵌封面落盘的可能只是缩略图，
 * 传了 [song] 就先用 [readOriginal] 从音频里取原图，取不到再用落盘的那张
 */
suspend fun saveCoverToPictures(
    context: Context,
    imageUrl: String,
    suggestedName: String,
    song: SongItem? = null,
    readOriginal: suspend (Context, EmbeddedCoverOriginal) -> ByteArray? = ::readEmbeddedPicture
): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        require(imageUrl.isNotBlank()) { "cover url is blank" }

        if (isRemoteImageSource(imageUrl)) {
            saveRemoteCover(context, imageUrl, suggestedName)
        } else {
            val original = EmbeddedCoverOriginal.of(song, imageUrl)?.let { readOriginal(context, it) }
            saveLocalCover(context, imageUrl.trim(), suggestedName, original)
        }
    }.logFailure("CoverImageSaver") { "Save cover to pictures failed: sdk=${Build.VERSION.SDK_INT}" }
}

private fun saveRemoteCover(context: Context, imageUrl: String, suggestedName: String): String {
    val request = Request.Builder()
        .url(imageUrl)
        .build()

    return AppContainer.sharedOkHttpClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
            throw IOException("HTTP ${response.code}")
        }

        val mimeType = resolveMimeType(response.header("Content-Type"), imageUrl)
        response.body.byteStream().use { saveCover(context, it, suggestedName, mimeType) }
    }
}

private fun saveLocalCover(context: Context, reference: String, suggestedName: String, original: ByteArray?): String {
    val originalMimeType = original?.inputStream()?.use(::sniffImageMimeType)
    if (original != null && originalMimeType != null) {
        return original.inputStream().use { saveCover(context, it, suggestedName, originalMimeType) }
    }

    val uri = if (reference.startsWith("/")) File(reference).toUri() else reference.toUri()
    // 内嵌封面的缩略图不管什么格式都叫 .jpg，所以先看内容，认不出来才看类型和文件名
    val mimeType = openCover(context, uri).use(::sniffImageMimeType)
        ?: resolveMimeType(context.contentResolver.getType(uri), reference)
    return openCover(context, uri).use { saveCover(context, it, suggestedName, mimeType) }
}

private fun openCover(context: Context, uri: Uri): InputStream =
    context.contentResolver.openInputStream(uri) ?: throw IOException("failed to open cover")

private fun sniffImageMimeType(image: InputStream): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeStream(image, null, bounds)
    return bounds.outMimeType
}

private fun saveCover(context: Context, image: InputStream, suggestedName: String, mimeType: String): String =
    savePicture(context, image, buildDisplayName(suggestedName, mimeTypeToExtension(mimeType)), mimeType)

/** 把应用自己画的图片存进相册，返回文件名；安卓 9 及更早需要先有存储权限。 */
suspend fun saveBitmapToPictures(
    context: Context,
    bitmap: Bitmap,
    suggestedName: String
): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        savePicture(context, png.inputStream(), buildDisplayName(suggestedName, "png"), "image/png")
    }.logFailure("CoverImageSaver") { "Save picture failed: sdk=${Build.VERSION.SDK_INT}" }
}

private fun savePicture(context: Context, inputStream: InputStream, displayName: String, mimeType: String): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        saveWithMediaStore(context, inputStream, displayName, mimeType)
    } else {
        saveToLegacyPictures(context, inputStream, displayName, mimeType)
    }

private fun saveWithMediaStore(
    context: Context,
    inputStream: InputStream,
    displayName: String,
    mimeType: String
): String {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
        put(MediaStore.MediaColumns.RELATIVE_PATH, coverRelativePath)
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }

    val uri = resolver.insert(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        values
    ) ?: throw IOException("failed to create media store record")

    try {
        resolver.openOutputStream(uri)?.use { outputStream ->
            inputStream.copyTo(outputStream)
        } ?: throw IOException("failed to open output stream")

        resolver.update(
            uri,
            ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            },
            null,
            null
        )
        return displayName
    } catch (error: Exception) {
        resolver.delete(uri, null, null)
        throw error
    }
}

private fun saveToLegacyPictures(
    context: Context,
    inputStream: InputStream,
    displayName: String,
    mimeType: String
): String {
    val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
    val targetDir = File(picturesDir, "NeriPlayer").apply {
        if (!exists() && !mkdirs()) {
            throw IOException("failed to create pictures directory")
        }
    }
    val targetFile = uniqueFile(targetDir, displayName)

    targetFile.outputStream().use { outputStream ->
        inputStream.copyTo(outputStream)
    }

    MediaScannerConnection.scanFile(
        context,
        arrayOf(targetFile.absolutePath),
        arrayOf(mimeType),
        null
    )
    return targetFile.name
}

private fun uniqueFile(directory: File, displayName: String): File {
    val extension = displayName.substringAfterLast('.', "")
    val baseName = if (extension.isBlank()) {
        displayName
    } else {
        displayName.removeSuffix(".$extension")
    }

    var index = 0
    var candidate = File(directory, displayName)
    while (candidate.exists()) {
        index += 1
        val fileName = if (extension.isBlank()) {
            "$baseName ($index)"
        } else {
            "$baseName ($index).$extension"
        }
        candidate = File(directory, fileName)
    }
    return candidate
}

private fun buildDisplayName(suggestedName: String, extension: String): String {
    val safeName = sanitizeFileName(suggestedName)
        .replace(Regex("""\.(jpe?g|png|webp|gif|bmp|avif|heic)$""", RegexOption.IGNORE_CASE), "")
    return "$safeName.$extension"
}

private fun sanitizeFileName(name: String): String {
    val normalized = Normalizer.normalize(name, Normalizer.Form.NFKD)
    return normalized
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .trim()
        .trimEnd('.')
        .ifBlank { "cover" }
}

private fun resolveMimeType(contentType: String?, imageUrl: String): String {
    val headerMimeType = contentType
        ?.substringBefore(';')
        ?.trim()
        ?.lowercase()
        ?.takeIf { it.startsWith("image/") }
    if (headerMimeType != null) {
        return headerMimeType
    }

    val guessedMimeType = URLConnection.guessContentTypeFromName(
        imageUrl.substringBefore('?').substringBefore('#')
    )?.lowercase()

    return guessedMimeType?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
}

private fun mimeTypeToExtension(mimeType: String): String = when (mimeType.lowercase()) {
    "image/png" -> "png"
    "image/webp" -> "webp"
    "image/gif" -> "gif"
    "image/bmp" -> "bmp"
    "image/avif" -> "avif"
    "image/heic", "image/heif" -> "heic"
    else -> "jpg"
}
