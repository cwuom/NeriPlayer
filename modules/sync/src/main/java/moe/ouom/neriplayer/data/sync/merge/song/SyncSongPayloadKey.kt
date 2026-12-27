package moe.ouom.neriplayer.data.sync.merge.song

import moe.ouom.neriplayer.data.model.sync.SyncSong

/**
 * 没有先后关系时的裁决顺序，各端必须一致：把每个字段写成“长度:内容”再依次连接，比较得到的文本。
 *
 * 逐字段比较的结果与比较整段文本相同，遇到第一处不同就停止，不必为每次裁决复制歌词全文。
 */
internal class SyncPayloadOrder(private vararg val fields: (SyncSong) -> String?) : Comparator<SyncSong> {
    override fun compare(left: SyncSong, right: SyncSong): Int {
        for (field in fields) {
            val order = compareField(field(left), field(right))
            if (order != 0) return order
        }
        return 0
    }

    private fun compareField(left: String?, right: String?): Int {
        val leftLength = left?.length ?: MISSING
        val rightLength = right?.length ?: MISSING
        if (leftLength != rightLength) return "$leftLength:".compareTo("$rightLength:")
        return left.orEmpty().compareTo(right.orEmpty())
    }

    companion object {
        private const val MISSING = -1

        val lyrics = SyncPayloadOrder(
            { it.matchedLyric }, { it.matchedTranslatedLyric }, { it.matchedRomanizedLyric },
            { it.originalLyric }, { it.originalTranslatedLyric }, { it.originalRomanizedLyric },
            { it.matchedLyricSource }, { it.matchedSongId }
        )

        /** 缺失与空串在旧版本的键里相同，这里保持一致 */
        val songs = SyncPayloadOrder(
            { it.id.toString() }, { it.name }, { it.artist }, { it.album }, { it.albumId.toString() }, { it.durationMs.toString() },
            { it.coverUrl.orEmpty() }, { it.mediaUri.orEmpty() }, { it.addedAt.toString() }, { it.matchedLyric.orEmpty() },
            { it.matchedTranslatedLyric.orEmpty() }, { it.matchedLyricSource.orEmpty() }, { it.matchedSongId.orEmpty() },
            { it.userLyricOffsetMs.toString() }, { it.customCoverUrl.orEmpty() }, { it.customName.orEmpty() },
            { it.customArtist.orEmpty() }, { it.originalName.orEmpty() }, { it.originalArtist.orEmpty() },
            { it.originalCoverUrl.orEmpty() }, { it.originalLyric.orEmpty() }, { it.originalTranslatedLyric.orEmpty() },
            { it.channelId.orEmpty() }, { it.audioId.orEmpty() }, { it.subAudioId.orEmpty() }, { it.playlistContextId.orEmpty() },
            { it.syncMetadataVersion.toString() }, { it.lyricSyncRevision.toString() }, { it.lyricSyncEdited?.toString().orEmpty() },
            { it.matchedRomanizedLyric.orEmpty() }
        )

        /** 只比较用户自己能改的几项，先后与 [songs] 相同：旧版比较整首歌，别的都一样时才会和它选出同一个 */
        val details = SyncPayloadOrder(
            { it.userLyricOffsetMs.toString() }, { it.customCoverUrl.orEmpty() }, { it.customName.orEmpty() },
            { it.customArtist.orEmpty() }
        )
    }
}
