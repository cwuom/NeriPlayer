package moe.ouom.neriplayer.mod

/**
 * 随应用附带的模组
 *
 * 它们和用户安装的模组用同一套接口、同样受权限限制，只是来源可信，所以默认给齐权限。
 * 除了洛雪音源和节日，默认都是关着的，不占任何资源
 */
class BundledMods(
    /** 安装包的标记，变了说明应用更新过，需要重新读一遍 */
    val stamp: String,
    val ids: List<String> = IDS,
    val read: (id: String) -> String
) {
    companion object {
        /** 导入的洛雪脚本都归它管。它自己不执行任何东西，所以默认打开 */
        const val LX_HOST = "neri.lx"

        /** 平时没有任何变化，只在节日当天换图标，所以默认打开 */
        const val FESTIVAL = "neri.festival"

        /** 只有自带模组能用这个开头，别人冒充不了 */
        const val RESERVED_PREFIX = "neri."

        /** 决定在列表里的顺序，每一项对应 `assets/mod/bundled/<标识>.js` */
        val IDS = listOf(
            LX_HOST, FESTIVAL, "neri.snow", "neri.sakura", "neri.rain", "neri.fireflies", "neri.fireworks",
            "neri.sky-lanterns", "neri.aurora", "neri.starfield", "neri.cover-ripple"
        )
    }
}
