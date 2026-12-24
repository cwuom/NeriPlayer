package moe.ouom.neriplayer.mod.authoring.script

/** 代码里的一次调用，例如 `neri.hook('lyrics.load', …)`。[first] 是第一个参数里的文本 */
class ScriptCall internal constructor(val path: String, val offset: Int) {
    var first: String? = null
        internal set
}

/** [name] 出现在 [offset]：一个网址的主机、用到的权限，或者一个不存在的接口。[owner] 是它外面的函数 */
class ScriptMention internal constructor(val name: String, val offset: Int, val owner: String? = null)

/** 光标处正在写什么，决定补全给出哪些内容。[from] 是正在写的这个词的起点 */
sealed interface ScriptPlace {
    val from: Int

    /** 不需要补全的地方：普通注释、数字、不认识的文本 */
    data object Nowhere : ScriptPlace {
        override val from = 0
    }

    /** 清单注释里面 */
    class Header(override val from: Int) : ScriptPlace

    /** 引号里面，只能填 [options] 中的一个。[list] 是词表的名字 */
    class Quoted(override val from: Int, val options: List<ApiEntry>, val list: String?) : ScriptPlace

    /** 点的后面。[owner] 是前面的名字，[shape] 是它的写法 */
    class Member(override val from: Int, val owner: String, val shape: String?) : ScriptPlace

    /** 对象里的一项。[pattern] 表示这是在拆参数，只写名字 */
    class Key(override val from: Int, val shape: String, val used: Set<String>, val pattern: Boolean) : ScriptPlace

    /** 一个值或者一句新的代码 */
    class Word(override val from: Int, val options: List<ApiEntry>) : ScriptPlace
}

/** 通读一遍代码得到的全部信息 */
class ScriptReading internal constructor(
    val tokens: ScriptTokens,
    val calls: List<ScriptCall>,
    /** 代码里写着的网址，只取到主机 */
    val hosts: List<ScriptMention>,
    /** 用到的接口各自需要的权限 */
    val needs: List<ScriptMention>,
    val unknown: List<ScriptMention>,
    /** 出现过的名字和次数，补全自己写的变量和函数时使用 */
    val names: Map<String, Int>,
    /** 点后面出现过的名字，以及它们前面写的是什么 */
    val properties: Map<String, Set<String>>,
    val place: ScriptPlace,
    /** 清单注释结束的位置，没有清单时为 0 */
    val headerEnd: Int,
    /** 清单里声明的设置项 */
    val settingKeys: List<String>
)
