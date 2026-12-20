package moe.ouom.neriplayer.data.sync.merge.song

import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts
import moe.ouom.neriplayer.data.model.sync.SyncSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncLyricCandidatesTest {
    private val song = SyncSong(id = 1, album = "netease", matchedLyric = "正文", matchedTranslatedLyric = "译文",
        matchedLyricSource = "CLOUD_MUSIC", matchedSongId = "42", originalLyric = "原词")

    @Test fun displayFieldsNeverMultiplyTheSameLyrics() {
        val candidates = listOf(song.copy(name = "旧歌名", addedAt = 1), song.copy(name = "新歌名", artist = "歌手", addedAt = 2))
        assertEquals(listOf(song), SyncLyricCandidates.compact(candidates.asSequence()))
    }

    @Test fun everyFieldThatTakesPartInTheMergeKeepsItsOwnCandidate() {
        val variants = listOf(song, song.copy(matchedLyric = ""), song.copy(matchedTranslatedLyric = null),
            song.copy(matchedRomanizedLyric = "romaji"), song.copy(matchedLyricSource = "QQ"), song.copy(matchedSongId = null),
            song.copy(originalLyric = "另一份原词"), song.copy(originalTranslatedLyric = "原译"), song.copy(originalRomanizedLyric = "原音"),
            song.copy(id = 2), song.copy(album = "bilibili"), song.copy(channelId = "bilibili", audioId = "av1", subAudioId = "p1"),
            song.copy(channelId = "bilibili", audioId = "av1", subAudioId = "p2"))
        assertEquals(variants, SyncLyricCandidates.compact((variants + variants.reversed()).asSequence()))
    }

    @Test fun aBaselineOnlyCandidateEqualsTheFullTextItNormalizesTo() {
        val baseline = song.copy(matchedLyric = null, matchedTranslatedLyric = null)
        val expanded = song.copy(matchedLyric = "原词", matchedTranslatedLyric = null)
        assertEquals(listOf(baseline), SyncLyricCandidates.compact(sequenceOf(baseline, expanded)))
    }

    @Test fun onlyTheLegacyFormOfARegistryEntryCoversACandidate() {
        val stored = SyncSongLyricMergePolicy.normalize(song)
        assertTrue(SyncLyricCandidates.compact(sequenceOf(song), listOf(stored)).isEmpty())
        for (other in listOf(stored.copy(lyricSyncRevision = 2), stored.copy(matchedSongId = "43"),
            SyncSong(id = 1, album = "netease", lyricSyncEdited = false, lyricSyncRevision = 1)))
            assertEquals(listOf(song), SyncLyricCandidates.compact(sequenceOf(song), listOf(other)))
    }

    @Test fun compactionIsIdempotentAndNeverChangesTheMergeWinner() {
        val variants = (0 until 60).map { index ->
            song.copy(matchedLyric = "第${index % 7}份", matchedLyricSource = if (index % 3 == 0) null else "SOURCE-${index % 2}",
                originalLyric = if (index % 5 == 0) null else "原词${index % 4}", name = "名称$index")
        }
        val compacted = SyncLyricCandidates.compact(variants.asSequence())
        assertTrue(compacted.size < variants.size)
        assertEquals(compacted, SyncLyricCandidates.compact(compacted.asSequence()))
        assertEquals(SyncSongLyricMergePolicy.mergeOverrides(variants), SyncSongLyricMergePolicy.mergeOverrides(compacted))
        val remote = SyncSongLyricMergePolicy.normalize(song.copy(matchedLyric = "远端"))
        assertEquals(SyncSongLyricMergePolicy.mergeOverrides(variants + remote),
            SyncSongLyricMergePolicy.mergeOverrides(compacted + remote))
    }

    @Test fun onlyLegacyTextThatLeavesTheRegistryIsHandedBack() {
        val stored = SyncSongLyricMergePolicy.normalize(song)
        val edited = stored.copy(matchedLyric = "用户编辑", lyricSyncRevision = 100)
        assertEquals(listOf(SyncLyricCandidates.record(stored)), SyncLyricCandidates.displaced(listOf(stored), listOf(edited)))
        assertEquals(listOf(SyncLyricCandidates.record(stored)), SyncLyricCandidates.displaced(listOf(stored), emptyList()))
        assertTrue(SyncLyricCandidates.displaced(listOf(stored), listOf(stored.copy(name = "只改展示名"))).isEmpty())
        assertTrue(SyncLyricCandidates.displaced(listOf(edited), emptyList()).isEmpty())
        assertEquals(stored, SyncSongLyricMergePolicy.prepareLegacy(SyncLyricCandidates.record(stored)))
    }

    @Test fun equalLongLyricsShareOneInstance() {
        val text = "[00:01.00]同一段歌词".repeat(20)
        val first = checkNotNull(SyncLyricTexts.share(text))
        val copy = String(text.toCharArray())
        assertNotSame(first, copy)
        assertSame(first, SyncLyricTexts.share(copy))
        val shared = SyncLyricTexts.share(SyncSong(id = 1, matchedLyric = copy, originalLyric = String(text.toCharArray())))
        assertSame(first, shared.matchedLyric)
        assertSame(first, shared.originalLyric)
        val unchanged = SyncSong(id = 2, matchedLyric = "短", originalLyric = null)
        assertSame(unchanged, SyncLyricTexts.share(unchanged))
    }
}
