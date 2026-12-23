package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModFile
import moe.ouom.neriplayer.mod.store.ModStore

/** 一个模组给首页的内容，[signIn] 是哪一次登录时取的 */
class ModHomeContent(private val signIn: Long?, private val sections: List<ModExploreSection>) {
    /** 换了账号以后，上一个账号的就不能再给人看 */
    fun of(mod: InstalledMod): List<ModExploreSection> = if (mod.signIn == signIn) sections else emptyList()
}

/**
 * 模组放在首页的分区
 *
 * 上次的内容和模组存在一起，打开应用先显示它，再换成新的。没有模组用到时什么也不读、不启动脚本
 */
class ModHome internal constructor(
    private val store: ModStore, private val installed: StateFlow<List<InstalledMod>>, private val now: () -> Long,
    private val ask: suspend (modId: String) -> JsonElement
) {
    private val answers = MutableStateFlow<Map<String, ModHomeContent>>(emptyMap())
    private val running = MutableStateFlow(0)
    private val reading = Mutex()
    private val fetched = HashMap<String, Fetched>()
    private val turns = HashMap<String, Mutex>()

    /** 键是模组编号。还没读过的模组不在里面，现在什么也不放的是空列表 */
    val sections: StateFlow<Map<String, ModHomeContent>> = answers.asStateFlow()

    /** 正在取几个模组的内容 */
    val loading: StateFlow<Int> = running.asStateFlow()

    /** 读出上次存下的内容，不启动脚本 */
    suspend fun open() = withContext(Dispatchers.IO) {
        reading.withLock {
            val unread = shown().filterNot { it.id in answers.value }.associate { it.id to stored(it) }
            // 读的时候可能已经取到新的了
            if (unread.isNotEmpty()) answers.update { unread + it }
        }
    }

    /** 取新的内容。没有 [force] 时，不久前刚取过、账号也没换的不再取。没取到的留着原来的 */
    suspend fun refresh(force: Boolean): Unit = coroutineScope {
        for (mod in shown()) {
            val visit = Fetched(mod.contentOwner, now())
            val known = lastOf(mod.id)
            if (!force && known?.covers(visit) == true) continue
            launch(Dispatchers.IO) {
                turnOf(visit.owner).withLock {
                    // 首页不止一处会来要。等着的时候另一处已经取到了，就用它的
                    val last = lastOf(mod.id)
                    if (last === known || last?.owner != visit.owner) fetch(mod, visit)
                }
            }
        }
    }

    private fun lastOf(modId: String): Fetched? = synchronized(fetched) { fetched[modId] }

    /** 换了账号以后不用等上一个账号的那一次取完 */
    private fun turnOf(owner: String): Mutex = synchronized(fetched) { turns.getOrPut(owner) { Mutex() } }

    private suspend fun fetch(mod: InstalledMod, visit: Fetched) {
        running.update { it + 1 }
        try {
            val answer = ask(mod.id)
            val sections = ModListings(mod).sections(answer)
            // 取的时候可能换了账号，新的那次另外在取。也可能已经卸载了，再写会把删掉的目录又建出来
            if (installed.value.none { it.id == mod.id && it.signIn == mod.signIn }) return
            synchronized(fetched) { fetched[mod.id] = visit }
            answers.update { it + (mod.id to ModHomeContent(mod.signIn, sections)) }
            store.writeObject(mod.id, ModFile.HomeSections, mapOf(ANSWER to answer, SIGN_IN to JsonPrimitive(mod.signIn)))
        } catch (error: IOException) {
            NPLogger.w(TAG, "home sections of ${mod.id} were not refreshed", error)
        } finally {
            running.update { it - 1 }
        }
    }

    /** 存着的可能是以前的版本留下的，认不出来就当作没有 */
    private fun stored(mod: InstalledMod): ModHomeContent = ModHomeContent(mod.signIn, try {
        store.readObject(mod.id, ModFile.HomeSections).takeIf { it.isFrom(mod) }?.get(ANSWER)?.let(ModListings(mod)::sections).orEmpty()
    } catch (error: IOException) {
        NPLogger.w(TAG, "stored home sections of ${mod.id} are unreadable", error)
        emptyList()
    })

    /** 以前存的没有写是谁的，也就不知道现在还能不能看，重新取一次就有了 */
    private fun JsonObject.isFrom(mod: InstalledMod): Boolean = get(SIGN_IN) == JsonPrimitive(mod.signIn)

    private fun shown(): List<InstalledMod> = installed.value.filter(::hasHome)

    /** 哪一版脚本、哪个账号、什么时候取的 */
    private class Fetched(val owner: String, val at: Long) {
        fun covers(visit: Fetched) = owner == visit.owner && visit.at - at in 0 until FRESH_MILLIS
    }

    companion object {
        private const val TAG = "ModHome"
        private const val ANSWER = "answer"
        private const val SIGN_IN = "signIn"
        private const val FRESH_MILLIS = 30 * 60 * 1000L

        /** 这个模组现在能不能往首页放东西 */
        fun hasHome(mod: InstalledMod): Boolean =
            mod.running && mod.isGranted(ModPermission.Source) && mod.contributions.source?.supports("home") == true
    }
}
