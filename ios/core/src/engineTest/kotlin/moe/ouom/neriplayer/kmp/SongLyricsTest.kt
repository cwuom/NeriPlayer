package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.app.LyricMatch
import moe.ouom.neriplayer.kmp.app.SongLyrics
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.lyrics.LyricLine
import moe.ouom.neriplayer.kmp.lyrics.LyricPreferences
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.lyrics.LyricWord
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.lyrics.wordTimedLrc
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport

class SongLyricsTest {
    private val http = FakeHttp {
        """{"code":200,"lrc":{"lyric":"[00:01.00]頭の中\n[00:04.50]整理される"},"tlyric":{"lyric":"[00:01.00]脑海里"},"romalrc":{"lyric":"[00:01.00]a ta ma"}}"""
    }
    private val device = Device("手机") { 1_790_000_000_000L }
    private val edits = SongEditStore(device.context)
    private val repository = LyricsRepository(device.context.database, NeteaseApi(NeteaseTransport(http)), BiliApi(http), edits)
    private val lyrics = SongLyrics(repository, edits)

    @Test
    fun platformLyricsAreFetchedOnceAndRemembered() = runTest {
        val first = lyrics.load(song("1"), null)
        assertEquals(listOf("脑海里", null), first.lines.map { it.translation })
        assertEquals("a ta ma", first.lines[0].romanized)
        assertEquals(LyricSource.NETEASE, first.source)
        val asked = http.requests.size
        assertEquals(first, lyrics.load(song("1"), null))
        assertEquals(asked, http.requests.size)
        assertEquals(LyricSource.FILE, lyrics.load(song("1"), LyricTexts("[00:02.00]文件里的词")).source)
    }

    /** 写出去的时间已经提前过，自己再读回来，每个字还是在同一个时刻亮 */
    @Test
    fun wordTimedLyricsCanLeaveAsAnLrcFile() = runTest {
        val words = listOf(LyricWord("春", 1_000, 1_500), LyricWord("风", 1_500, 2_500))
        val timed = Lyrics(listOf(LyricLine("春风", 1_000, 2_500, words, translation = "不导出"), LyricLine("吹", 4_000, 5_000)), isSynced = true)
        val file = assertNotNull(wordTimedLrc(timed, 500))
        assertEquals("[nerishift:500]\n[00:00.50]<00:00.50>春<00:01.00>风<00:02.00>\n[00:03.50]吹", file)
        val reloaded = lyrics.load(song("1.mp3", platform = Platform.LOCAL), LyricTexts(file))
        assertEquals(listOf(500L, 3_500L), reloaded.lines.map { it.startMs })
        assertEquals(listOf(LyricWord("春", 500, 1_000), LyricWord("风", 1_000, 2_000)), reloaded.lines.first().words)
        assertNull(wordTimedLrc(Lyrics(listOf(LyricLine("吹", 4_000, 5_000)), isSynced = true), 0))
    }

    @Test
    fun editedLyricsWinAndCanBeRestored() = runTest {
        val original = lyrics.load(song("1"), null)
        lyrics.setOffset(song("1"), 300)
        lyrics.save(song("1"), LyricTexts("[00:01.00]改过的词", "[00:01.00]改过的译文", ""))
        val edited = lyrics.load(song("1"), LyricTexts("[00:02.00]文件里的词"))
        assertEquals("改过的词", edited.lines.single().text)
        assertEquals("改过的译文", edited.lines.single().translation)
        assertTrue(edited.isEdited)
        assertEquals(300, edited.offsetMs)
        assertEquals("[00:01.00]改过的词", lyrics.texts(song("1"), null).lyric)
        lyrics.reset(song("1"))
        assertEquals(original.copy(offsetMs = 300), lyrics.load(song("1"), null))
    }

    /** 各家默认提前的不一样多，改几个字不该让整首歌的时间变了 */
    @Test
    fun editedLyricsKeepTheTimingOfWhereTheyCameFrom() = runTest {
        val file = song("1", platform = Platform.LOCAL)
        val embedded = LyricTexts("[00:01.00]文件里的词", "[00:01.00]文件里的译文", "wen jian")
        val opened = lyrics.texts(file, embedded)
        assertEquals(LyricSource.FILE, opened.source)
        assertEquals("[00:01.00]文件里的译文", opened.translation)
        assertEquals("wen jian", lyrics.load(file, embedded).lines.single().romanized)
        lyrics.save(file, opened.copy(lyric = "[00:01.00]改过的词"))
        assertEquals(LyricSource.FILE, lyrics.load(file, embedded).source)
        // 再改一次还是它
        lyrics.save(file, lyrics.texts(file, embedded).copy(lyric = "[00:01.00]又改了"))
        assertEquals(LyricSource.FILE, lyrics.load(file, null).source)

        val match = LyricMatch(LyricSource.KUGOU, "k", "歌", "人", "", 0, null, "[00:01.00]酷狗的词", null, Lyrics.EMPTY)
        lyrics.use(file, match)
        assertEquals(LyricSource.KUGOU, lyrics.load(file, embedded).source)
        lyrics.reset(file)
        assertEquals(LyricSource.FILE, lyrics.load(file, embedded).source)
        // 以前存的没有记来历
        edits.save(song("2"), SongEdit(lyric = "[00:01.00]词", lyricSource = "QQ_MUSIC"))
        edits.save(song("3"), SongEdit(lyric = "[00:01.00]词"))
        assertEquals(LyricSource.QQ, lyrics.load(song("2"), null).source)
        assertEquals(LyricSource.NETEASE, lyrics.load(song("3"), null).source)
    }

    @Test
    fun plainTranslationsGoLineByLine() = runTest {
        val file = song("1", platform = Platform.LOCAL)
        lyrics.save(file, LyricTexts("故事的小黄花\n\n从出生那年就飘着", "The little yellow flower\nhas been drifting"))
        assertEquals(listOf("The little yellow flower", "has been drifting"), lyrics.load(file, null).lines.map { it.translation })
        // 少了一行就不知道是哪一句的
        lyrics.save(file, LyricTexts("一\n二\n三", "one\ntwo"))
        assertEquals(listOf(null, null, null), lyrics.load(file, null).lines.map { it.translation })
    }

    /** 原文有时间、译文只有文字的，以前译文整份不见了 */
    @Test
    fun plainTranslationsAlsoFitTimedLyrics() = runTest {
        val file = song("1", platform = Platform.LOCAL)
        lyrics.save(file, LyricTexts("[00:01.00]一\n[00:02.00]二", "one\n\ntwo"))
        assertEquals(listOf("one", "two"), lyrics.load(file, null).lines.map { it.translation })
        lyrics.save(file, LyricTexts("[00:01.00]一\n[00:02.00]二", "one"))
        assertEquals(listOf(null, null), lyrics.load(file, null).lines.map { it.translation })
        lyrics.save(file, LyricTexts("[00:01.00]一\n[00:02.00]二", "[00:02.00]two"))
        assertEquals(listOf(null, "two"), lyrics.load(file, null).lines.map { it.translation })
    }

    /** 编辑器开着的时候别的设备同步来了新译文，只改原文不能把旧译文又写回去 */
    @Test
    fun savingOneTextKeepsTheOthersThatArrivedMeanwhile() = runTest {
        lyrics.save(song("1"), LyricTexts("[00:01.00]词", "[00:01.00]旧译文", "ci"))
        val opened = lyrics.texts(song("1"), null)
        lyrics.save(song("1"), opened.copy(translation = "[00:01.00]新译文"))
        val saved = lyrics.save(song("1"), opened.copy(lyric = "[00:01.00]新词"), opened)
        assertEquals(LyricTexts("[00:01.00]新词", "[00:01.00]新译文", "ci", saved.source), saved)
        assertEquals("[00:01.00]新译文", edits.edit("netease:1")?.translation)
        assertEquals("[00:01.00]新词", edits.edit("netease:1")?.lyric)
    }

    /** 编辑器开着的时候换成了 QQ 音乐的词，这边只改译文：词留新来的，也还是 QQ 音乐的，默认提前多少跟着它 */
    @Test
    fun lyricsThatArrivedMeanwhileKeepTheirSource() = runTest {
        lyrics.save(song("1"), LyricTexts("[00:01.00]网易云的词", "", "", LyricSource.NETEASE))
        val opened = lyrics.texts(song("1"), null)
        lyrics.save(song("1"), LyricTexts("[00:01.00]QQ 的词", "", "", LyricSource.QQ))
        val saved = lyrics.save(song("1"), opened.copy(translation = "[00:01.00]译文"), opened)
        assertEquals(LyricTexts("[00:01.00]QQ 的词", "[00:01.00]译文", "", LyricSource.QQ), saved)
        assertEquals(LyricSource.QQ, lyrics.load(song("1"), null).source)
        // 接着再存一次也一样
        lyrics.save(song("1"), saved.copy(translation = "[00:01.00]改过的译文"), saved)
        assertEquals(LyricSource.QQ, lyrics.load(song("1"), null).source)
    }

    /** 两家的词一字不差，换过来以后也还是换成的那家，默认提前多少跟着它 */
    @Test
    fun theSameWordsFromAnotherSourceKeepThatSource() = runTest {
        val words = "[00:01.00]词"
        lyrics.save(song("1"), LyricTexts(words, "", "", LyricSource.NETEASE))
        val opened = lyrics.texts(song("1"), null)
        lyrics.use(song("1"), LyricMatch(LyricSource.QQ, "9", "歌", "人", "", 1000, null, words, null, Lyrics()))
        val saved = lyrics.save(song("1"), opened.copy(translation = "[00:01.00]译文"), opened)
        assertEquals(LyricTexts(words, "[00:01.00]译文", "", LyricSource.QQ), saved)
        // 别的设备换的也一样。那边没说是哪家的，就沿用本机记着的
        val mine = SongEdit(lyric = words, lyricOrigin = "NETEASE")
        assertEquals(LyricSource.QQ, repository.sourceOf(SongEdit(lyric = words, lyricSource = "QQ_MUSIC").withOriginOf(mine)))
        assertEquals("KUGOU", SongEdit(lyric = words, translation = "译").withOriginOf(mine.copy(lyricOrigin = "KUGOU")).lyricOrigin)
    }

    /** 新换上的那份没有音译，旧词的音译不能又配到它上面 */
    @Test
    fun lyricsThatArrivedMeanwhileDoNotGetTheOldRomanization() = runTest {
        lyrics.save(song("1"), LyricTexts("[00:01.00]旧词", "[00:01.00]旧译文", "jiu ci"))
        val opened = lyrics.texts(song("1"), null)
        lyrics.use(song("1"), LyricMatch(LyricSource.QQ, "9", "歌", "人", "", 1000, null, "[00:01.00]新词", null, Lyrics()))
        val saved = lyrics.save(song("1"), opened.copy(translation = "[00:01.00]译文"), opened)
        assertEquals(LyricTexts("[00:01.00]新词", "[00:01.00]译文", "", LyricSource.QQ), saved)
        assertEquals(null, lyrics.load(song("1"), null).lines.single().romanized)
    }

    /** 写回文件的就是编辑器里的这几份，读出来时少了什么，文件里就会少什么 */
    @Test
    fun lyricsInAFileOpenAsTheyAre() = runTest {
        val file = song("1", platform = Platform.LOCAL)
        val embedded = LyricTexts("[ti:歌]\n[00:01.234]文件里的词\n[00:05.678]第二句", "[00:01.234]译\n[00:09.000]没有对应的一句", "")
        val opened = lyrics.texts(file, embedded)
        assertEquals(embedded.lyric, opened.lyric)
        assertEquals(embedded.translation, opened.translation)
        lyrics.save(file, opened.copy(romanization = "[00:01.234]wen jian"), opened)
        assertEquals(embedded.lyric, lyrics.texts(file, embedded).lyric)
        assertEquals("wen jian", lyrics.load(file, embedded).lines.first().romanized)
    }

    /** 安卓导出的 LRC 已经按音频的时间写好，这里的文件歌词不会再提前，照文件里的时间显示才对得上唱的 */
    @Test
    fun aFileExportedOnAndroidIsShownAtTheTimesWrittenInIt() = runTest {
        val file = song("1", platform = Platform.LOCAL)
        val exported = "[nerishift:1000]\n[00:09.00]<00:09.00>云<00:09.50>和<00:10.00>\n[00:13.00]普通一句"
        val lyric = lyrics.load(file, LyricTexts(exported, "[00:10.00]clouds and\n[00:14.00]a plain line"))
        assertEquals(LyricSource.FILE, lyric.source)
        assertEquals(listOf(9_000L, 13_000L), lyric.lines.map { it.startMs })
        assertEquals(listOf(9_000L to 9_500L, 9_500L to 10_000L), lyric.lines.first().words.map { it.startMs to it.endMs })
        assertEquals(listOf("clouds and", "a plain line"), lyric.lines.map { it.translation }, "译文是按原来的时间写的，也要对得上")
        val embedded = LyricTexts(repository.saved(file, exported)?.lyric.orEmpty())
        assertEquals(listOf(9_000L, 13_000L), lyrics.load(file, embedded).lines.map { it.startMs }, "嵌进音频文件以后还是这个时间")

        lyrics.save(file, lyrics.texts(file, LyricTexts(exported)).copy(translation = "[00:10.00]改过的译文"))
        assertEquals(listOf(9_000L to "改过的译文", 13_000L to null), lyrics.load(file, null).lines.map { it.startMs to it.translation })

        val plain = LyricTexts("[00:09.00]别的播放器导出的\n[00:13.00]普通一句")
        assertEquals(listOf(9_000L, 13_000L), lyrics.load(song("2", platform = Platform.LOCAL), plain).lines.map { it.startMs })
    }

    /** 网易云的歌词播放时会照设置提前，已经提前过的要先还原，不然会早两次 */
    @Test
    fun anExportedFilePastedIntoAnOnlineSongIsNotAdvancedTwice() = runTest {
        lyrics.load(song("1"), null)
        lyrics.save(song("1"), lyrics.texts(song("1"), null).copy(lyric = "[nerishift:1000]\n[00:09.00]改过的词", translation = "", romanization = ""))
        val pasted = lyrics.load(song("1"), null)
        assertEquals(LyricSource.NETEASE to listOf(10_000L), pasted.source to pasted.lines.map { it.startMs })
    }

    @Test
    fun clearedLyricsStayEmpty() = runTest {
        lyrics.save(song("1"), LyricTexts("", "", ""))
        assertTrue(lyrics.load(song("1"), null).lines.isEmpty())
        assertFalse(lyrics.texts(song("1"), null).lyric.isNotEmpty())
    }

    /** 默认中文优先；点名要哪种就用哪种，没有的话退回自动；不要自动生成的就一条都不用 */
    @Test
    fun subtitleLanguageIsUpToTheUser() = runTest {
        val video = song("BV1xx411c7mD", platform = Platform.BILIBILI)
        val site = FakeHttp {
            fun cues(text: String) = """{"body":[{"from":1.0,"to":3.0,"content":"$text"},{"from":3.0,"to":5.0,"content":"$text 2"}]}"""
            when {
                "nav" in it.url -> """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}"""
                "pagelist" in it.url -> """{"code":0,"data":[{"cid":7}]}"""
                "zh.json" in it.url -> cues("自动中文")
                "ja.json" in it.url -> cues("日本語")
                "player/wbi/v2" in it.url -> """{"code":0,"data":{"subtitle":{"subtitles":[
                    {"id":1,"lan":"ai-zh","lan_doc":"中文（自动生成）","subtitle_url":"//aisubtitle.hdslb.com/zh.json"},
                    {"id":2,"lan":"ja","lan_doc":"日本語","subtitle_url":"//aisubtitle.hdslb.com/ja.json"}]}}}"""
                else -> """{"code":0,"data":{}}"""
            }
        }
        val api = BiliApi(site).also { it.setCookies(mapOf("SESSDATA" to "test")) }
        val repository = LyricsRepository(device.context.database, NeteaseApi(NeteaseTransport(http)), api, edits)
        val videos = SongLyrics(repository, edits)
        assertEquals(listOf("ai-zh" to true, "ja" to false), videos.subtitles(video).map { it.language to it.isAiGenerated })
        assertEquals("自动中文", videos.load(video, null).lines.first().text)
        videos.setPreferences(LyricPreferences(subtitleLanguage = "ja"))
        assertEquals("日本語", videos.load(video, null).lines.first().text)
        videos.setPreferences(LyricPreferences(subtitleLanguage = "ko", usesAiSubtitles = false))
        assertEquals(listOf("日本語" to null), videos.load(video, null).lines.take(1).map { it.text to it.translation })
        assertTrue(videos.subtitles(song("1")).isEmpty())
    }

    @Test
    fun editorTextGivesBackTheSameLyrics() = runTest {
        val original = lyrics.load(song("1"), null)
        val texts = lyrics.texts(song("1"), null)
        lyrics.save(song("1"), texts)
        val again = lyrics.load(song("1"), null)
        assertEquals(original.lines.map { listOf(it.text, it.translation, it.romanized, it.startMs) }, again.lines.map { listOf(it.text, it.translation, it.romanized, it.startMs) })
    }

    /** 网上的罗马音常常没有时间。显示时跟着原文走，编辑器里还是用户贴进去的样子 */
    @Test
    fun romajiWithoutTimesIsShownAndStaysAsTyped() = runTest {
        val typed = "atama no naka\n\n seiri sareru "
        val before = lyrics.texts(song("1"), null)
        lyrics.save(song("1"), before.copy(romanization = typed))
        val shown = lyrics.load(song("1"), null)
        assertEquals(listOf("atama no naka", "seiri sareru"), shown.lines.map { it.romanized })
        assertEquals(listOf("脑海里", null), shown.lines.map { it.translation })
        assertEquals(listOf(1_000L, 4_500L), shown.lines.map { it.startMs })
        val again = lyrics.texts(song("1"), null)
        assertEquals(before.copy(romanization = typed), again)
        lyrics.save(song("1"), again)
        assertEquals(shown, lyrics.load(song("1"), null))
        assertEquals(again, lyrics.texts(song("1"), null))
        // 清空以后不再显示
        lyrics.save(song("1"), again.copy(romanization = ""))
        assertFalse(lyrics.load(song("1"), null).hasRomanized)
        assertEquals("", lyrics.texts(song("1"), null).romanization)
    }

    /** 模组按时间读音译，没有时间的给配好的，配不上的不给 */
    @Test
    fun modsGetRomajiWithTimes() = runTest {
        val before = lyrics.texts(song("1"), null)
        for ((typed, given) in listOf(
            "atama no naka\nseiri sareru" to "[00:01.00]atama no naka\n[00:04.50]seiri sareru",
            "//\nseiri sareru" to "[00:04.50]seiri sareru", "//\n//" to "", "" to "", "[00:04.00]seiri sareru" to "[00:04.00]seiri sareru"
        )) {
            lyrics.save(song("1"), before.copy(romanization = typed))
            assertEquals(before.copy(romanization = given), repository.timedTexts(song("1")), typed)
        }
    }

    /** 电脑或安卓上只补了音译，原文仍用平台的 */
    @Test
    fun romajiWithoutTimesFollowsThePlatformsOriginal() = runTest {
        edits.save(song("1"), SongEdit(romanization = "seiri sareru"))
        assertEquals(listOf(null, "seiri sareru"), lyrics.load(song("1"), null).lines.map { it.romanized })
        assertEquals("seiri sareru", lyrics.texts(song("1"), null).romanization)
    }

    /** 只从别的设备同步来了音译，平台原来的翻译不能跟着没了 */
    @Test
    fun aSyncedRomajiKeepsThePlatformsTranslation() = runTest {
        edits.save(song("1"), SongEdit(romanization = "[00:01.00]atama no naka"))
        val loaded = lyrics.load(song("1"), null)
        assertEquals("脑海里" to "atama no naka", loaded.lines[0].translation to loaded.lines[0].romanized)
        assertEquals("[00:01.00]脑海里", lyrics.texts(song("1"), null).translation)
        // 自己清空的翻译还是空的
        edits.save(song("1"), SongEdit(translation = ""))
        val cleared = lyrics.load(song("1"), null)
        assertEquals(null to "a ta ma", cleared.lines[0].translation to cleared.lines[0].romanized)
    }

    /** 断网时改用下载的文件里那份，还是原来那家的歌词，默认提前多少也要照那家的 */
    @Test
    fun lyricsKeptInADownloadKeepTheirSource() = runTest {
        val kept = LyricTexts("[00:01.00]文件里的词", "[00:01.00]文件里的译文", "wen jian", LyricSource.NETEASE)
        assertEquals(LyricSource.NETEASE, lyrics.load(song("1"), kept).source)
        assertEquals(kept, lyrics.texts(song("1"), kept))
    }
}
