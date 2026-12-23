package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.mod.ModManager

/** 用户让模组做的事。可能要联网，离开页面以后也继续做完，失败时提示是哪个模组 */
internal class ModActs(private val manager: ModManager, private val screen: HostScreen, private val work: CoroutineScope) {
    fun run(id: String, what: String, action: suspend () -> Unit): Job = work.launch {
        try {
            action()
        } catch (error: IOException) {
            manager.logs.append(id, 'e', "$what failed: ${error.message.orEmpty()}")
            if (!error.isDeclined) screen.say(ModNotice(ModNoticeKind.FAILED, manager.find(id)?.manifest?.name.orEmpty(), trouble = troubleOf(error)))
        }
    }
}
