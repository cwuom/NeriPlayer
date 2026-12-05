package moe.ouom.neriplayer.core.player.download


internal data class DownloadedSidecarReferences(
    val coverReference: String? = null,
    val lyricReference: String? = null,
    val translatedLyricReference: String? = null,
    val romanizedLyricReference: String? = null,
    val expectedCover: Boolean = false,
    val expectedLyric: Boolean = false,
    val expectedTranslatedLyric: Boolean = false,
    val expectedRomanizedLyric: Boolean = false,
    val createdCover: Boolean = false,
    val createdLyric: Boolean = false,
    val createdTranslatedLyric: Boolean = false,
    val createdRomanizedLyric: Boolean = false,
    /** 保留当前流程已经读到的歌词，嵌入元信息时不再重复读取 SAF 旁车 */
    val lyricContent: String? = null,
    val translatedLyricContent: String? = null,
    val romanizedLyricContent: String? = null
) {
    val isEmpty: Boolean
        get() = coverReference.isNullOrBlank() &&
            lyricReference.isNullOrBlank() &&
            translatedLyricReference.isNullOrBlank() &&
            romanizedLyricReference.isNullOrBlank() &&
            !expectedCover &&
            !expectedLyric &&
            !expectedTranslatedLyric &&
            !expectedRomanizedLyric

    fun retainCreatedOnly(): DownloadedSidecarReferences {
        return DownloadedSidecarReferences(
            coverReference = coverReference.takeIf { createdCover },
            lyricReference = lyricReference.takeIf { createdLyric },
            translatedLyricReference = translatedLyricReference.takeIf { createdTranslatedLyric },
            romanizedLyricReference = romanizedLyricReference.takeIf { createdRomanizedLyric },
            expectedCover = expectedCover,
            expectedLyric = expectedLyric,
            expectedTranslatedLyric = expectedTranslatedLyric,
            expectedRomanizedLyric = expectedRomanizedLyric,
            createdCover = createdCover && !coverReference.isNullOrBlank(),
            createdLyric = createdLyric && !lyricReference.isNullOrBlank(),
            createdTranslatedLyric = createdTranslatedLyric && !translatedLyricReference.isNullOrBlank(),
            createdRomanizedLyric = createdRomanizedLyric && !romanizedLyricReference.isNullOrBlank(),
            lyricContent = lyricContent.takeIf { createdLyric },
            translatedLyricContent = translatedLyricContent.takeIf {
                createdTranslatedLyric
            },
            romanizedLyricContent = romanizedLyricContent.takeIf {
                createdRomanizedLyric
            }
        )
    }
}

internal fun createdSidecarReferencesForDelete(
    vararg stages: DownloadedSidecarReferences?
): Set<String> = stages.mapNotNull { it?.retainCreatedOnly() }
    .flatMap { stage ->
        listOfNotNull(
            stage.coverReference,
            stage.lyricReference,
            stage.translatedLyricReference,
            stage.romanizedLyricReference
        )
    }.toSet()
