package moe.ouom.neriplayer.ui.viewmodel.mod

/** 记着已经取到的内容属于谁，见 [moe.ouom.neriplayer.mod.store.InstalledMod.contentOwner]。跟着 ViewModel 走，页面拆掉重搭也还记得 */
internal class ModContentOwner {
    private var current: String? = null

    /** 已经取到的不是 [next] 的。[next] 为空表示现在还不知道，不算 */
    fun differsFrom(next: String?): Boolean = next != null && current != null && next != current

    /** 换了时返回 true */
    fun moveTo(next: String?): Boolean = differsFrom(next).also { current = next ?: current }
}
