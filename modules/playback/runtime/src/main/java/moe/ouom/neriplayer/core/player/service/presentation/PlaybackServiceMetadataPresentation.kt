package moe.ouom.neriplayer.core.player.service.presentation

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkSnapshot
import moe.ouom.neriplayer.core.player.service.notification.serviceNotificationTitle
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.os.Parcel
import androidx.core.graphics.scale
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothMetadataText
import moe.ouom.neriplayer.core.player.metadata.resolveExternalBluetoothMetadataText
import moe.ouom.neriplayer.core.player.metadata.shouldUseExternalBluetoothLyrics
import moe.ouom.neriplayer.core.player.mods.NowPlayingText
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.identity.playbackVisualKey
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.core.player.audio.isBluetoothOutputType
import moe.ouom.neriplayer.data.model.settings.lyrics.BluetoothMetadataMode
import moe.ouom.neriplayer.core.player.service.car.UCAR_METADATA_COLLECT_STATE
import moe.ouom.neriplayer.core.player.service.car.library.CarMediaIds
import java.util.IdentityHashMap

private const val COLOR_OS_METADATA_MAX_BYTES = 512 * 1024
private val COLOR_OS_METADATA_ARTWORK_DIMENSIONS = intArrayOf(256, 128)
private val COLOR_OS_METADATA_BITMAP_KEYS = arrayOf(
    MediaMetadata.METADATA_KEY_ALBUM_ART,
    MediaMetadata.METADATA_KEY_DISPLAY_ICON,
)

internal fun serviceMetadataText(
    song: SongItem?,
    payload: ExternalBluetoothLyricPayload,
    audioDeviceType: Int?,
    forceSendLyrics: Boolean,
    mode: BluetoothMetadataMode = BluetoothMetadataMode.SongAndLyrics,
    normalAlbum: String? = null,
    colorOsLyricsEnabled: Boolean = false,
    bluetoothTranslationEnabled: Boolean = false,
    bluetoothOutputConnected: Boolean = false,
): ExternalBluetoothMetadataText {
    val bluetoothRoute = audioDeviceType?.let(::isBluetoothOutputType) == true
    val normalTitle = serviceNotificationTitle(song)
    val normalArtist = serviceMetadataArtist(song)
    val album = normalAlbum ?: serviceMetadataAlbum(song)
    val effectiveMode = if (bluetoothRoute) mode else BluetoothMetadataMode.Lyrics
    // 音乐改走有线或扬声器时，已连接的车机仍可能读取强制发送的歌词
    val avrcpPayload = avrcpMetadataPayload(payload, bluetoothRoute || bluetoothOutputConnected, bluetoothTranslationEnabled)
    val avrcpText = resolveExternalBluetoothMetadataText(
        normalTitle = normalTitle,
        normalArtist = normalArtist,
        payload = avrcpPayload,
        useBluetoothLyrics = shouldUseExternalBluetoothLyrics(audioDeviceType, avrcpPayload, forceSendLyrics),
        normalAlbum = album,
        mode = effectiveMode,
    )
    val text = withDisplayTranslation(
        avrcpText = avrcpText,
        payload = payload,
        avrcpPayload = avrcpPayload,
        normalTitle = normalTitle,
        normalArtist = normalArtist,
        album = album,
        audioDeviceType = audioDeviceType,
        forceSendLyrics = forceSendLyrics,
        mode = effectiveMode,
    )
    return if (colorOsLyricsEnabled) text.copy(
        title = normalTitle, artist = normalArtist,
    ) else text
}

/**
 * 换上模组写的两行字，[songKey] 对不上的是上一首歌的，不用
 *
 * 系统按标题和歌手对上 ColorOS 的锁屏歌词，那时只改给人看的两行
 */
internal fun ExternalBluetoothMetadataText.rewrittenByMods(
    text: NowPlayingText?, songKey: String?, colorOsLyricsEnabled: Boolean
): ExternalBluetoothMetadataText {
    if (text == null || text.songKey != songKey) return this
    val shown = copy(displayTitle = text.title ?: displayTitle, displaySubtitle = text.subtitle ?: displaySubtitle)
    return if (colorOsLyricsEnabled) shown else shown.copy(title = text.title ?: title, artist = text.subtitle ?: artist)
}

private fun avrcpMetadataPayload(
    payload: ExternalBluetoothLyricPayload,
    bluetoothReceiver: Boolean,
    bluetoothTranslationEnabled: Boolean,
): ExternalBluetoothLyricPayload {
    if (!bluetoothReceiver || bluetoothTranslationEnabled) return payload
    return payload.copy(translation = null)
}

/**
 * 把未过滤的展示面字段合回 AVRCP 文本。
 * 翻译开关只作用于车机, 系统展示面(灵动岛、锁屏歌词等)仍要显示译文。
 */
private fun withDisplayTranslation(
    avrcpText: ExternalBluetoothMetadataText,
    payload: ExternalBluetoothLyricPayload,
    avrcpPayload: ExternalBluetoothLyricPayload,
    normalTitle: String,
    normalArtist: String,
    album: String?,
    audioDeviceType: Int?,
    forceSendLyrics: Boolean,
    mode: BluetoothMetadataMode,
): ExternalBluetoothMetadataText {
    if (avrcpPayload === payload) return avrcpText
    val displayText = resolveExternalBluetoothMetadataText(
        normalTitle = normalTitle,
        normalArtist = normalArtist,
        payload = payload,
        useBluetoothLyrics = shouldUseExternalBluetoothLyrics(audioDeviceType, payload, forceSendLyrics),
        normalAlbum = album,
        mode = mode,
    )
    return avrcpText.copy(
        displayTitle = displayText.displayTitle,
        displaySubtitle = displayText.displaySubtitle,
        displayDescription = displayText.displayDescription,
    )
}

private fun serviceMetadataArtist(song: SongItem?): String = song?.displayArtist().orEmpty()

private fun serviceMetadataAlbum(song: SongItem?): String? = song?.album?.trim()?.takeIf(String::isNotBlank)

internal fun serviceMetadataMediaId(song: SongItem?, queue: List<SongItem>, index: Int): String? {
    val queuedSong = queue.getOrNull(index) ?: return null
    val songKey = song?.stableKey() ?: return null
    if (queuedSong.stableKey() != songKey) return null
    return CarMediaIds.song(CarMediaIds.QUEUE, index, songKey)
}

internal fun serviceMetadataSnapshot(
    song: SongItem?,
    text: ExternalBluetoothMetadataText,
    artwork: PlaybackArtworkSnapshot,
    queueSize: Int = 0,
    queueIndex: Int = -1,
    artworkUri: String? = null,
    mediaId: String? = null,
    colorOsLyricInfo: String? = null,
    ucarCollectState: String? = null,
): PlaybackMetadataSnapshot = PlaybackMetadataSnapshot(
    songKey = song?.playbackVisualKey(),
    title = text.title,
    artist = text.artist,
    album = text.album,
    displayTitle = text.displayTitle,
    displaySubtitle = text.displaySubtitle,
    displayDescription = text.displayDescription,
    durationMs = (song?.durationMs ?: 0L).coerceAtLeast(0L),
    coverSource = artwork.coverSource,
    largeIconReady = artwork.mediaReady,
    mediaId = mediaId,
    trackNumber = if (queueIndex in 0 until queueSize) queueIndex.toLong() + 1L else 0L,
    numTracks = queueSize.toLong(),
    artworkUri = artworkUri,
    colorOsLyricInfo = colorOsLyricInfo,
    ucarCollectState = ucarCollectState,
)

internal fun serviceMediaMetadata(
    snapshot: PlaybackMetadataSnapshot,
    artwork: PlaybackArtworkSnapshot,
    includeBitmaps: Boolean = true,
): MediaMetadata {
    // ALBUM_ART 已被系统 UI、车机和蓝牙作为 ART 的回退, 同一张大图只写一次以控制 Binder 负载
    val mediaBitmap = artwork.mediaBitmap.takeIf { includeBitmaps && artwork.mediaReady }
    val iconBitmap = artwork.notificationBitmap.takeIf { includeBitmaps && artwork.notificationReady }
    val builder = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, snapshot.title)
        .putString(MediaMetadata.METADATA_KEY_ARTIST, snapshot.artist)
        .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, snapshot.displayTitle)
        .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, snapshot.displaySubtitle)
        .putLong(MediaMetadata.METADATA_KEY_DURATION, snapshot.durationMs)
        .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, snapshot.mediaId)
        .putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, snapshot.trackNumber)
        .putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, snapshot.numTracks)
        .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, mediaBitmap)
        .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, iconBitmap)
    addOptionalAlbum(builder, snapshot.album)
    addOptionalDescription(builder, snapshot.displayDescription)
    addArtworkUri(builder, snapshot.artworkUri)
    addUcarCollectState(builder, snapshot.ucarCollectState)
    val baseline = builder.build()
    val lyricInfo = snapshot.colorOsLyricInfo ?: return baseline
    val candidate = builder.putString("lyricInfo", lyricInfo)
        .putString("oplus.media.config", "1")
        .build()
    return if (fitsColorOsMetadataBudget(candidate)) candidate else fitColorOsMetadataArtwork(candidate, baseline)
}

private fun fitColorOsMetadataArtwork(candidate: MediaMetadata, baseline: MediaMetadata): MediaMetadata {
    val withoutBitmaps = MediaMetadata.Builder(candidate).apply {
        COLOR_OS_METADATA_BITMAP_KEYS.forEach { putBitmap(it, null) }
    }.build()
    if (!fitsColorOsMetadataBudget(withoutBitmaps)) {
        NPLogger.d("NERI-APS", "ColorOS lyric payload exceeds the metadata budget, publish without lyrics")
        return baseline
    }
    for (maxDimensionPx in COLOR_OS_METADATA_ARTWORK_DIMENSIONS) {
        scaledColorOsMetadata(candidate, maxDimensionPx)?.let { return it }
    }
    return withoutBitmaps
}

private fun scaledColorOsMetadata(candidate: MediaMetadata, maxDimensionPx: Int): MediaMetadata? {
    val scaledBitmaps = IdentityHashMap<Bitmap, Bitmap>()
    var accepted = false
    return try {
        val builder = MediaMetadata.Builder(candidate)
        for (key in COLOR_OS_METADATA_BITMAP_KEYS) {
            val bitmap = candidate.getBitmap(key) ?: continue
            builder.putBitmap(key, scaledBitmaps.getOrPut(bitmap) { bitmap.scaledForMetadata(maxDimensionPx) })
        }
        builder.build().takeIf(::fitsColorOsMetadataBudget).also { accepted = it != null }
    } catch (error: RuntimeException) {
        NPLogger.fallback("NERI-APS", "scale ColorOS metadata artwork failed: maxDimensionPx=$maxDimensionPx", error)
        null
    } finally {
        // 成功发布的缩略图由元数据持有，失败候选只回收本次创建的副本，保留封面 owner 的原图
        if (!accepted) recycleMetadataBitmapCopies(scaledBitmaps)
    }
}

private fun Bitmap.scaledForMetadata(maxDimensionPx: Int): Bitmap {
    val longestSide = maxOf(width, height)
    if (longestSide <= maxDimensionPx) return this
    val scale = maxDimensionPx.toFloat() / longestSide
    return scale((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), true)
}

private fun recycleMetadataBitmapCopies(scaledBitmaps: IdentityHashMap<Bitmap, Bitmap>) {
    scaledBitmaps.forEach { original, scaled -> if (scaled !== original) scaled.recycle() }
}

private fun fitsColorOsMetadataBudget(metadata: MediaMetadata): Boolean {
    val parcel = Parcel.obtain()
    return try {
        metadata.writeToParcel(parcel, 0)
        parcel.dataSize() <= COLOR_OS_METADATA_MAX_BYTES
    } catch (error: RuntimeException) {
        NPLogger.fallback("NERI-APS", "measure ColorOS metadata failed, treat as oversized", error)
        false
    } finally {
        parcel.recycle()
    }
}

private fun addOptionalAlbum(builder: MediaMetadata.Builder, album: String?) {
    if (album != null) builder.putString(MediaMetadata.METADATA_KEY_ALBUM, album)
}

private fun addOptionalDescription(builder: MediaMetadata.Builder, description: String?) {
    if (description != null) builder.putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, description)
}

/** UCar 车联宿主按这个键是否存在决定要不要显示收藏按钮，不能收藏时不写入 */
private fun addUcarCollectState(builder: MediaMetadata.Builder, collectState: String?) {
    if (collectState != null) builder.putString(UCAR_METADATA_COLLECT_STATE, collectState)
}

private fun addArtworkUri(builder: MediaMetadata.Builder, artworkUri: String?) {
    if (artworkUri == null) return
    builder.putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, artworkUri)
    builder.putString(MediaMetadata.METADATA_KEY_ART_URI, artworkUri)
    builder.putString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI, artworkUri)
}
