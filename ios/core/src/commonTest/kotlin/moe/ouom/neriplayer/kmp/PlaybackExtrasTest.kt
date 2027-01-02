package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsProfile
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettingsCodec
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSound
import moe.ouom.neriplayer.data.model.playback.effects.NeriDspParams
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.bilibili.BiliMatcher
import moe.ouom.neriplayer.kmp.bilibili.SponsorBlock
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.sound.SoundStudio
import moe.ouom.neriplayer.kmp.sound.TextCache

class PlaybackExtrasTest {
    @Test
    fun onlySkippableSegmentsOfThisPartAreUsed() {
        fun segment(id: String, category: String = "intro", cid: String = "7", type: String = "skip", duration: String = "200", from: Int = 1, to: Int = 9) =
            """{"UUID":"$id","category":"$category","cid":"$cid","actionType":"$type","videoDuration":$duration,"segment":[$from,$to.5]}"""
        val body = """[{"videoID":"BV1","segments":[${segment("ok")},${segment("poi", category = "poi_highlight")},${segment("other", cid = "8")},
            ${segment("mute", type = "mute")},${segment("replaced", duration = "150")},${segment("long", category = "OUTRO", from = 190, to = 250)}]},
            {"videoID":"BV2","segments":[${segment("wrong video")}]}]"""
        val found = SponsorBlock.parse(body, "BV1", 7, 200_000)
        assertEquals(listOf("ok", "long"), found.map { it.uuid })
        assertEquals(1_000L to 9_500L, found[0].startMs to found[0].endMs)
        assertEquals(200_000L, found[1].endMs)
        assertTrue(SponsorBlock.parse("oops", "BV1", 7, 0).isEmpty())
    }

    @Test
    fun theReplacementIsTheClosestVideoNotTheFirst() = runTest {
        val wanted = song("1", durationMs = 240_000).copy(title = "晴天", artist = "周杰伦")
        val http = FakeHttp { request ->
            when {
                "search/type" in request.url -> """{"code":0,"data":{"result":[
                    {"type":"video","bvid":"BV1aaaaaaaaa","title":"吉他教学 三天学会弹唱","author":"老师","duration":"30:00"},
                    {"type":"video","bvid":"BV1bbbbbbbbb","title":"周杰伦《晴天》无损","author":"音乐","duration":"4:01"}]}}"""
                "wbi/view" in request.url -> """{"code":0,"data":{"title":"周杰伦《晴天》无损","owner":{"name":"音乐"},"pages":[
                    {"cid":5,"part":"花絮","duration":20},{"cid":6,"part":"晴天","duration":241}]}}"""
                "nav" in request.url -> NAV
                else -> """{"code":0,"data":{"b_3":"x","b_4":"y"}}"""
            }
        }
        val matcher = BiliMatcher(BiliApi(http))
        val found = matcher.find(wanted)
        assertEquals("BV1bbbbbbbbb" to 6L, found?.id to found?.partId)
        val asked = http.requests.size
        matcher.find(wanted)
        assertEquals(asked, http.requests.size)
        assertNull(matcher.find(song("2", durationMs = 100_000).copy(title = "完全没有关系", artist = "别人")))
    }

    /** 整个视频的标题里列着好几首歌，别的那一 P 时长还更接近，要按这一 P 自己的名字挑 */
    @Test
    fun theRightPartOfACollectionIsChosen() = runTest {
        val wanted = song("1", durationMs = 240_000).copy(title = "晴天", artist = "周杰伦")
        val matcher = BiliMatcher(BiliApi(FakeHttp { request ->
            when {
                "search/type" in request.url -> """{"code":0,"data":{"result":[
                    {"type":"video","bvid":"BV1bbbbbbbbb","title":"周杰伦 晴天 七里香","author":"音乐","duration":"8:01"}]}}"""
                "wbi/view" in request.url -> """{"code":0,"data":{"title":"周杰伦 晴天 七里香","owner":{"name":"音乐"},"pages":[
                    {"cid":5,"part":"七里香","duration":240},{"cid":6,"part":"晴天","duration":252}]}}"""
                "nav" in request.url -> NAV
                else -> """{"code":0,"data":{"b_3":"x","b_4":"y"}}"""
            }
        }))
        assertEquals(6L, matcher.find(wanted)?.partId)
    }

    /** 连不上时一次就够了，不能每个关键词都等到超时 */
    @Test
    fun anUnreachablePlatformIsAskedOnce() = runTest {
        var searches = 0
        val matcher = BiliMatcher(BiliApi(object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResponse {
                if ("search/type" !in request.url) return HttpResponse(200, emptyMap(), emptyMap(), NAV.encodeToByteArray())
                searches++
                throw NeriException(ErrorKind.TIMEOUT, "slow")
            }
        }))
        assertNull(matcher.find(song("1", durationMs = 240_000).copy(title = "晴天", artist = "周杰伦")))
        assertEquals(1, searches)
    }

    @Test
    fun onlyRealHeadphoneEntriesAreRead() {
        val index = """
            # Index
            - [AirPods Pro](./Rtings/in-ear/AirPods%20Pro) by Rtings
            - [Out (v2)](./oratory1990/over-ear/Out%20(v2)) by oratory1990
            - [Escape](./../secret/file) by nobody
            - [Too short](./only/two) by nobody
            some other text
        """
        val found = SoundStudio.parseHeadphones(index)
        assertEquals(listOf("AirPods Pro", "Out (v2)"), found.map { it.name })
        assertEquals("Rtings/in-ear/AirPods%20Pro/AirPods%20Pro%20ParametricEQ.txt", found[0].path)
        assertEquals("oratory1990", found[1].source)
    }

    /** 空间音频开着时，空间一类和低音先停，高音照旧 */
    @Test
    fun widthAndReverbAreLeftToSpatialAudio() {
        val studio = SoundStudio(FakeHttp { error("no network") }, NoCache)
        fun plan(beside: Boolean) = studio.plan(settings(AudioEffectsSound(stereoWidth = 1.6f, reverb = 0.4f, bassDb = 5f, trebleDb = 3f)), "bluetooth", null, beside)
        val alone = plan(false)
        val beside = plan(true)
        assertEquals(1.6f, alone.params[NeriDspParams.STEREO_WIDTH])
        assertEquals(0.4f, alone.params[NeriDspParams.REVERB_AMOUNT])
        assertEquals(1f, beside.params[NeriDspParams.STEREO_WIDTH])
        assertEquals(0f, beside.params[NeriDspParams.REVERB_AMOUNT])
        assertEquals(5f, alone.params[NeriDspParams.BASS_GAIN_DB])
        assertEquals(0f, beside.params[NeriDspParams.BASS_GAIN_DB])
        assertEquals(3f, beside.params[NeriDspParams.TREBLE_GAIN_DB])
        assertTrue(alone.isActive && beside.isActive)
    }

    /** 左右重新混过的声音和摆法对不上，要告诉播放器；音效整个关着就不算 */
    @Test
    fun remixedSoundIsReportedOnlyWhileTheEffectsAreOn() {
        val studio = SoundStudio(FakeHttp { error("no network") }, NoCache)
        fun remixes(sound: AudioEffectsSound, enabled: Boolean = true) = studio.plan(settings(sound, enabled), "bluetooth", null, false).remixesChannels
        assertTrue(remixes(AudioEffectsSound(mono = true)))
        assertTrue(remixes(AudioEffectsSound(swapChannels = true)))
        assertTrue(remixes(AudioEffectsSound(vocalRemoval = 0.5f)))
        assertFalse(remixes(AudioEffectsSound(stereoWidth = 1.6f)))
        assertFalse(remixes(AudioEffectsSound(mono = true, spaceEnabled = false)))
        assertFalse(remixes(AudioEffectsSound(mono = true), enabled = false))
    }

    private fun settings(sound: AudioEffectsSound, enabled: Boolean = true) =
        AudioEffectsSettingsCodec.encode(AudioEffectsSettings(main = AudioEffectsProfile(enabled = enabled, sound = sound)))

    private object NoCache : TextCache {
        override suspend fun load(name: String): String? = null
        override suspend fun save(name: String, value: String?) = Unit
    }

    private companion object {
        val NAV = """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/${"a".repeat(32)}.png","sub_url":"https://i0.hdslb.com/${"b".repeat(32)}.png"}}}"""
    }
}
