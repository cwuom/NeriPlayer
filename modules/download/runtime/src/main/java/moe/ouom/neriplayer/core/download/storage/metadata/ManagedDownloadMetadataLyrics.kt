package moe.ouom.neriplayer.core.download.storage.metadata

import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts

/** 一份元数据里匹配歌词、原词、基线和覆盖值通常是同一段文字，曲库目录和歌单里还各有一份 */
internal fun DownloadedAudioMetadata.withSharedLyrics(): DownloadedAudioMetadata = copy(
    matchedLyric = SyncLyricTexts.share(matchedLyric),
    matchedTranslatedLyric = SyncLyricTexts.share(matchedTranslatedLyric),
    matchedRomanizedLyric = SyncLyricTexts.share(matchedRomanizedLyric),
    originalLyric = SyncLyricTexts.share(originalLyric),
    originalTranslatedLyric = SyncLyricTexts.share(originalTranslatedLyric),
    originalRomanizedLyric = SyncLyricTexts.share(originalRomanizedLyric),
    restorableMetadata = restorableMetadata?.let { restorable ->
        restorable.copy(
            baseline = restorable.baseline.copy(
                originalLyric = SyncLyricTexts.share(restorable.baseline.originalLyric),
                translatedLyric = SyncLyricTexts.share(restorable.baseline.translatedLyric),
                romanizedLyric = SyncLyricTexts.share(restorable.baseline.romanizedLyric)
            ),
            overrides = restorable.overrides.copy(
                originalLyric = SyncLyricTexts.share(restorable.overrides.originalLyric),
                translatedLyric = SyncLyricTexts.share(restorable.overrides.translatedLyric),
                romanizedLyric = SyncLyricTexts.share(restorable.overrides.romanizedLyric)
            )
        )
    }
)

/** 只看状态和文件引用的整库处理不需要歌词正文，留着会白占一整份曲库歌词的内存 */
internal fun DownloadedAudioMetadata.withoutLyricContents(): DownloadedAudioMetadata = copy(
    matchedLyric = null,
    matchedTranslatedLyric = null,
    matchedRomanizedLyric = null,
    originalLyric = null,
    originalTranslatedLyric = null,
    originalRomanizedLyric = null,
    restorableMetadata = null
)
