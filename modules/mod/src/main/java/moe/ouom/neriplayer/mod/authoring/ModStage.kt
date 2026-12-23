package moe.ouom.neriplayer.mod.authoring

import java.io.IOException
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 一条界面文字，[name] 是写进 `neri.ui.text` 的名字 */
class AppText(val name: String, val text: String)

/**
 * 预览时的条件
 *
 * [seconds] 是动效跑了多久，[level] 和 [beat] 是当时的音量和节拍，[date] 的格式是 `yyyy-MM-dd`，用来看节日外观
 */
class StageLight(val dark: Boolean, val seconds: Float, val level: Float, val beat: Float, val date: String)

/** [jpeg] 是画好的图，[problems] 是没能画出来的部分 */
class StagePicture(val jpeg: ByteArray, val problems: List<String>)

/** 外观里画不出来的一处。着色器写错时带上它的源码，用来找到是脚本里的哪一行 */
class LookProblem(val message: String, val shader: String? = null)

/** 只有应用自己知道、自己画得出来的东西。没有界面的地方用 [None] */
interface ModStage {
    /** 编译每个着色器，核对图标和界面文字。只在保存以后做一次 */
    suspend fun problems(mod: InstalledMod): List<LookProblem>

    /** 在一张示意图上画出这个模组的外观，不会截取用户的屏幕 */
    suspend fun picture(mod: InstalledMod, light: StageLight): StagePicture

    /** 允许模组替换的界面文字，按现在的界面语言 */
    suspend fun texts(query: String): List<AppText>

    object None : ModStage {
        override suspend fun problems(mod: InstalledMod): List<LookProblem> = emptyList()
        override suspend fun picture(mod: InstalledMod, light: StageLight): StagePicture = throw IOException("there is no preview here")
        override suspend fun texts(query: String): List<AppText> = emptyList()
    }
}
