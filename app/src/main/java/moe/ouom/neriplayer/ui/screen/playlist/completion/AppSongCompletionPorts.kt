package moe.ouom.neriplayer.ui.screen.playlist.completion

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lyrics.align.LibraryLyricTiming
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.toStoredLyricsText
import moe.ouom.neriplayer.platform.completion.CompletedLyrics
import moe.ouom.neriplayer.platform.completion.CompletedTrack
import moe.ouom.neriplayer.platform.completion.PlatformSongCompletionSources
import moe.ouom.neriplayer.platform.completion.SongCompletion
import moe.ouom.neriplayer.platform.completion.SongCompletionFinder
import moe.ouom.neriplayer.platform.completion.SongCompletionQuery
import moe.ouom.neriplayer.platform.completion.completedBy
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.screen.playlist.curation.clampLocalCurationParallelism
import moe.ouom.neriplayer.ui.screen.playlist.curation.enumValueOrDefault
import moe.ouom.neriplayer.R as AppR

internal object SongCompletionRuntime {
    val coordinator: SongCompletionCoordinator by lazy {
        SongCompletionCoordinator(
            ports = AppSongCompletionPorts(AppContainer.applicationContext),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        )
    }
}

internal class AppSongCompletionPorts(private val context: Context) : SongCompletionPorts {
    private val finder by lazy {
        SongCompletionFinder(
            PlatformSongCompletionSources(
                searchApis = listOf(AppContainer.cloudMusicSearchApi, AppContainer.qqMusicSearchApi),
                lyrics = AppContainer.editableLyricsMatcher
            )
        )
    }
    private val preferences by lazy { context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE) }

    override suspend fun canListen(): Boolean = withContext(Dispatchers.IO) {
        LyricWordAlignment.libraryOrNull()?.installed?.first() == true
    }

    override suspend fun withSaved(songs: List<SongItem>): List<SongItem> = PlayerManager.songCompletion.withSaved(songs)

    override suspend fun findTracks(query: SongCompletionQuery): List<CompletedTrack> =
        withContext(Dispatchers.IO) { finder.findTracks(query) }

    override suspend fun findLyrics(query: SongCompletionQuery, track: CompletedTrack, preferWordTimed: Boolean): List<CompletedLyrics> =
        withContext(Dispatchers.IO) {
            finder.findLyrics(query, track, preferWordTimed || AppContainer.settingsRepo.preferWordTimedLyricsFlow.first())
        }

    override suspend fun timeLyrics(song: SongItem, candidates: List<CompletedLyrics>): SongLyricTiming = withContext(Dispatchers.IO) {
        val library = LyricWordAlignment.libraryOrNull() ?: return@withContext SongLyricTiming.Unavailable
        library.time(
            // 播放时用的默认偏移跟着歌词来源走，要按补全以后的样子算
            song = { index -> song.completedBy(SongCompletion(lyrics = candidates[index].asWritten()), song.lyricSyncRevision) },
            candidates = candidates.map { parseNeteaseLyricsAuto(it.lyrics) }
        ).forSaving(candidates)
    }

    override suspend fun save(songs: List<Pair<SongItem, SongCompletion>>): List<Boolean> = PlayerManager.songCompletion.complete(songs)

    override fun notifyFinished(saved: Int, failed: Int) {
        if (saved == 0 && failed == 0) return
        AppFeedback.show(context = context, message = context.getString(AppR.string.song_completion_notify_finished, saved, failed))
    }

    override fun loadOptions(): SongCompletionOptions? {
        val scope = preferences.getString(KEY_SCOPE, null) ?: return null
        val defaults = SongCompletionOptions()
        return SongCompletionOptions(
            scope = enumValueOrDefault(scope, defaults.scope),
            parts = SongCompletionPart.entries.filterTo(LinkedHashSet()) { preferences.getBoolean(KEY_PART + it.name, true) },
            timeWords = preferences.getBoolean(KEY_TIME_WORDS, defaults.timeWords),
            parallelism = clampLocalCurationParallelism(preferences.getInt(KEY_PARALLELISM, defaults.parallelism))
        )
    }

    /** 重新找只管这一次，记下来下次会把手动改过的也换掉 */
    override fun saveOptions(options: SongCompletionOptions) = preferences.edit {
        putString(KEY_SCOPE, options.scope.name)
        SongCompletionPart.entries.forEach { putBoolean(KEY_PART + it.name, it in options.parts) }
        putBoolean(KEY_TIME_WORDS, options.timeWords)
        putInt(KEY_PARALLELISM, options.parallelism)
    }

    private companion object {
        const val PREFERENCES_NAME = "song_completion"
        const val KEY_SCOPE = "scope"
        const val KEY_PART = "part_"
        const val KEY_TIME_WORDS = "time_words"
        const val KEY_PARALLELISM = "parallelism"
    }
}

/** 把听出来的时间写成可以存的歌词，翻译和音译跟着原文那一行走 */
internal fun LibraryLyricTiming.forSaving(candidates: List<CompletedLyrics>): SongLyricTiming = when (this) {
    LibraryLyricTiming.NoMatch -> SongLyricTiming.NoMatch
    LibraryLyricTiming.Unavailable -> SongLyricTiming.Unavailable
    is LibraryLyricTiming.Timed -> SongLyricTiming.Timed(
        index = index,
        lyrics = lyrics.lyrics.toStoredLyricsText(),
        translation = lyrics.translation(candidates[index].translatedLyrics),
        romanization = lyrics.followedBy(candidates[index].romanizedLyrics),
        alignedLines = alignedLines,
        totalLines = totalLines
    )
}

private fun AlignedLyrics.followedBy(secondary: String?): String? =
    secondary?.let { follow(parseNeteaseLyricsAuto(it)).toStoredLyricsText() }?.takeIf(String::isNotBlank)

/** 原文和译文写在一起的歌词，对齐时译文并进了原文那一行，存的时候要单独拿出来，否则就丢了 */
private fun AlignedLyrics.translation(separate: String?): String? {
    val given = separate?.let { follow(parseNeteaseLyricsAuto(it)) }.orEmpty()
    val translated = given.mapTo(HashSet()) { it.startTimeMs }
    val folded = lyrics.filter { !it.translation.isNullOrBlank() && it.startTimeMs !in translated }
        .map { LyricEntry(it.translation.orEmpty().replace('\n', ' '), it.startTimeMs, it.endTimeMs) }
    return (given + folded).sortedBy { it.startTimeMs }.toStoredLyricsText().takeIf(String::isNotBlank)
}
