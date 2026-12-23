package moe.ouom.neriplayer.ui.viewmodel.mod

/** 记着已经取到的内容属于谁，见 [moe.ouom.neriplayer.mod.store.InstalledMod.contentOwner]。跟着 ViewModel 走，页面拆掉重搭也还记得 */
internal class ModContentOwner {
    private var current: String? = null

    /** 换了时返回 true。[next] 为空表示现在还不知道，不算换 */
    fun moveTo(next: String?): Boolean {
        val before = current
        current = next ?: before
        return next != null && before != null && next != before
    }
}
