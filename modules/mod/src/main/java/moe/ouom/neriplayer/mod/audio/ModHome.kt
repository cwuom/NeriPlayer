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
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModFile
import moe.ouom.neriplayer.mod.store.ModStore

/**
 * 模组放在首页的分区
 *
 * 上次的内容和模组存在一起，打开应用先显示它，再换成新的。没有模组用到时什么也不读、不启动脚本
 */
class ModHome internal constructor(
    private val store: ModStore, private val installed: StateFlow<List<InstalledMod>>, private val now: () -> Long,
    private val ask: suspend (modId: String) -> JsonElement
) {
    private val answers = MutableStateFlow<Map<String, List<ModExploreSection>>>(emptyMap())
    private val running = MutableStateFlow(0)
    private val reading = Mutex()
    private val fetched = HashMap<String, Fetched>()

    /** 键是模组编号。还没读过的模组不在里面，现在什么也不放的是空列表 */
    val sections: StateFlow<Map<String, List<ModExploreSection>>> = answers.asStateFlow()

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
            val visit = Fetched(mod.sha256, mod.accountAt, now())
            if (synchronized(fetched) { !force && fetched[mod.id]?.covers(visit) == true }) continue
            launch(Dispatchers.IO) { fetch(mod, visit) }
        }
    }

    private suspend fun fetch(mod: InstalledMod, visit: Fetched) {
        running.update { it + 1 }
        try {
            val answer = ask(mod.id)
            val sections = ModListings(mod).sections(answer)
            synchronized(fetched) { fetched[mod.id] = visit }
            answers.update { it + (mod.id to sections) }
            // 取的时候可能已经卸载了，再写会把删掉的目录又建出来
            if (installed.value.any { it.id == mod.id }) store.writeObject(mod.id, ModFile.HomeSections, mapOf(ANSWER to answer))
        } catch (error: IOException) {
            NPLogger.w(TAG, "home sections of ${mod.id} were not refreshed", error)
        } finally {
            running.update { it - 1 }
        }
    }

    /** 存着的可能是以前的版本留下的，认不出来就当作没有 */
    private fun stored(mod: InstalledMod): List<ModExploreSection> = try {
        store.readObject(mod.id, ModFile.HomeSections)[ANSWER]?.let(ModListings(mod)::sections).orEmpty()
    } catch (error: IOException) {
        NPLogger.w(TAG, "stored home sections of ${mod.id} are unreadable", error)
        emptyList()
    }

    private fun shown(): List<InstalledMod> = installed.value.filter(::hasHome)

    /** 哪一版脚本、哪个账号、什么时候取的 */
    private data class Fetched(val sha256: String, val account: Long, val at: Long) {
        fun covers(visit: Fetched) = sha256 == visit.sha256 && account == visit.account && visit.at - at in 0 until FRESH_MILLIS
    }

    companion object {
        private const val TAG = "ModHome"
        private const val ANSWER = "answer"
        private const val FRESH_MILLIS = 30 * 60 * 1000L

        /** 这个模组现在能不能往首页放东西 */
        fun hasHome(mod: InstalledMod): Boolean =
            mod.running && mod.isGranted(ModPermission.Source) && mod.contributions.source?.supports("home") == true
    }
}
