package moe.ouom.neriplayer.data.local.media.inspection

import android.net.Uri
import java.io.File

internal data class ResolvedInspectableLocalMedia(
    val queried: QueriedContentInfo,
    val resolvedPath: String?,
    val file: File?,
    val playableUri: Uri,
    val displayName: String,
    val fallbackTitle: String,
    val fileExtension: String?
)
