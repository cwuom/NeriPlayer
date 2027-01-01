package moe.ouom.neriplayer.data.sync.store.state.lyrics

import android.content.SharedPreferences
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.sync.store.state.SyncDeletionStateStorage
import moe.ouom.neriplayer.data.sync.store.state.KEY_LEGACY_LYRIC_RECOVERY
import moe.ouom.neriplayer.data.sync.store.state.KEY_LYRIC_OVERRIDES
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.hasSyncLyricText
import moe.ouom.neriplayer.data.sync.merge.song.SyncLyricCandidates
import moe.ouom.neriplayer.data.sync.policy.withoutLocalPath
import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts

internal class SyncLegacyLyricRecoveryStore(private val files: SyncDeletionStateStorage) {
    fun retain(candidates: List<SyncSong>): Boolean {
        val unknown = candidates.filter(::hasUnconfirmedLegacyLyrics)
        if (unknown.isEmpty()) return false
        check(files.commitEdit {}) { "Failed to confirm legacy lyric recovery state" }
        return rewrite(unknown)
    }

    /**
     * 账本会随每次导入和应用增长，同步前把它整理回每种歌词状态一份。
     * 登记表和账本都没有变化时直接跳过，避免每次同步重复解析大文件。
     */
    fun compactIfChanged(): Boolean {
        if (markers() == compactedMarkers) return false
        val changed = rewrite(emptyList())
        compactedMarkers = markers()
        return changed
    }

    /** 与登记表的改写同批提交，旧全文不会出现两边都不存在的瞬间 */
    fun retainDisplaced(editor: SharedPreferences.Editor, before: List<SyncSong>, after: List<SyncSong>) {
        val displaced = SyncLyricCandidates.displaced(before, after)
        if (displaced.isEmpty()) return
        val current = readLyricSongs(files, KEY_LEGACY_LYRIC_RECOVERY)
        val retained = compact(current, displaced, after)
        if (retained != current) files.write(editor, KEY_LEGACY_LYRIC_RECOVERY, retained)
    }

    private fun rewrite(added: List<SyncSong>): Boolean {
        val current = readLyricSongs(files, KEY_LEGACY_LYRIC_RECOVERY)
        val registry = readLyricSongs(files, KEY_LYRIC_OVERRIDES)
        val retained = compact(current, added, registry)
        if (retained == current) return false
        check(files.commitEdit { files.write(this, KEY_LEGACY_LYRIC_RECOVERY, retained) }) {
            "Failed to persist legacy lyric recovery"
        }
        NPLogger.i(TAG, "Legacy lyric ledger: before=${current.size}, added=${added.size}, after=${retained.size}")
        return true
    }

    /** 账本跟着归档上传，旧桌面版留下的电脑路径不能带出去 */
    private fun compact(current: List<SyncSong>, added: List<SyncSong>, registry: List<SyncSong>): List<SyncSong> =
        SyncLyricCandidates.compact((current.asSequence() + added).mapNotNull { it.withoutLocalPath() }, registry)

    private fun markers(): String =
        "${files.marker(KEY_LYRIC_OVERRIDES)}|${files.marker(KEY_LEGACY_LYRIC_RECOVERY)}"

    private companion object {
        const val TAG = "SyncLyricLedger"
        // 标记包含内容摘要，多个存储实例可以安全共用同一条整理记录
        @Volatile var compactedMarkers: String? = null
    }
}

internal fun readLyricSongs(files: SyncDeletionStateStorage, key: String): List<SyncSong> {
    // 先取标记，安全存储暂不可用时按原异常上报，调用方据此等待恢复
    if (files.marker(key) == null) return emptyList()
    val songs = ArrayList<SyncSong>()
    files.visitObjectArray(key, SyncSong::class.java, {}) { songs += SyncLyricTexts.share(it) }
    return songs
}

internal fun hasUnconfirmedLegacyLyrics(song: SyncSong): Boolean {
    if (song.lyricSyncEdited != null) return false
    return song.hasSyncLyricText()
}
