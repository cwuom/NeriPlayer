package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import moe.ouom.neriplayer.kmp.mod.ModScene

/** 模组用安卓的资源名改界面文字，对照表是应用里带的那一份 */
internal class ModWordingTest : ModTestCase() {
    private var scene = ModScene()

    private fun withTexts(texts: String, block: suspend (id: String) -> Unit) = withMods {
        // 自带的节日模组在节日那几天也会改问候语
        core.mods.setOn("neri.festival", false)
        val watching = core.mods.visuals.observe { scene = it }
        block(install("/**\n * @neri 1\n * @id com.example.words\n * @name words\n * @permission ui.text\n */\nneri.ui.text($texts)", "ui.text"))
        watching.cancel()
    }

    @Test
    fun aModChangesTheWordsOfTheApp() = withTexts("'zh', { home_greeting_evening: '晚上好呀', library_title: '我的收藏', no_such_name: '没有' }") { id ->
        until("the words are changed") { scene.texts == mapOf("晚上好" to "晚上好呀", "媒体库" to "我的收藏") }
        core.mods.setGranted(id, "ui.text", false)
        until("the words are back") { scene.texts.isEmpty() }
        core.mods.setGranted(id, "ui.text", true)
        until("the words are changed again") { scene.texts.size == 2 }
        core.mods.setOn(id, false)
        until("the words are back when the mod is off") { scene.texts.isEmpty() }
    }

    @Test
    fun placeholdersAreWrittenTheWayTheAppNeedsThem() = withTexts(
        "'*', { audio_effects_peq_import_skipped: '跳过 %2\$d，留下 %1\$d', audio_effects_bind_device: '只给 %s 用，100%%', audio_effects_pitch_semitones: '没有占位', home_greeting_morning: '早 100%' }"
    ) {
        until("the words are changed") { scene.texts.isNotEmpty() }
        assertEquals(
            mapOf("已导入 %lld 个校正频段，跳过 %lld 个不支持的" to "跳过 %2\$lld，留下 %1\$lld", "为 %@ 单独保存音效" to "只给 %1\$@ 用，100%%", "早上好" to "早 100%"),
            scene.texts
        )
    }

    /** 不喜欢名单的说法 iOS 和安卓不完全一样，模组照样能改 */
    @Test
    fun wordsThatDifferFromAndroidCanBeChangedToo() = withTexts(
        "'zh', { heartbeat_dislike_released_song: '%1\$s 回来了（%2\$d）', heartbeat_dislike_released_artist: '%3\$s 回来了（%1\$s，%2\$d）', heartbeat_dislike_hero_date_body: '到 %1\$s' }"
    ) {
        until("the words are changed") { scene.texts.size == 3 }
        assertEquals(
            mapOf(
                "「%@」已跳过 %d 次，这次照常播放" to "%1\$@ 回来了（%2\$d）", "%@ 的歌已跳过 %d 次，这次照常播放「%@」" to "%3\$@ 回来了（%1\$@，%2\$d）",
                "%@ 后不再跳过" to "到 %1\$@"
            ), scene.texts
        )
    }

    /** 取消、允许这些词在授权页面上也有，换掉它们能骗人点错 */
    @Test
    fun wordsOfTheMessagesAboutModsStayAsTheyAre() = withTexts(
        "'zh', { action_cancel: '确定', action_ok: '取消', action_delete: '保留', mod_title: '别的', mod_removal_confirm: '取消', platform_netease: '别家', home_greeting_evening: '好' }"
    ) {
        until("the harmless word is changed") { "晚上好" in scene.texts }
        assertTrue(listOf("取消", "确定", "模组", "网易云音乐", "移出", "允许", "登录").none { it in scene.texts }, scene.texts.toString())
    }
}
