package moe.ouom.neriplayer.mod.source

import moe.ouom.neriplayer.mod.store.InstalledMod

/** 每个音源都能分别打开的同步，默认关着，由用户决定要不要告诉平台 */
enum class ModSync(val id: String, internal val method: String) {
    /** 收藏和取消收藏歌曲 */
    Likes("likes", "like"),

    /** 听过的歌 */
    Plays("plays", "played");

    /** 设置里要不要给出这个开关。登录过期时留着，重新登录以后接着用 */
    fun offeredBy(mod: InstalledMod): Boolean =
        mod.offers(method) && (mod.contributions.source?.login == null || mod.accountName != null)

    fun chosenIn(mod: InstalledMod): Boolean = id in mod.synced
}

/** 用户打开了，模组也做得了，账号还登录着 */
fun InstalledMod.syncs(sync: ModSync): Boolean = sync.chosenIn(this) && sync.offeredBy(this) && signedIn
