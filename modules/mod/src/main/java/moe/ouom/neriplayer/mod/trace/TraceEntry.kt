package moe.ouom.neriplayer.mod.trace

import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.mod.manifest.ModPermission

/** 谁对谁做的 */
enum class TraceKind {
    /** 应用叫它做一件事并等它回答：钩子、菜单、按钮、音源和定时任务 */
    Call,

    /** 应用通知它一声，不等回答 */
    Event,

    /** 它让应用做一件事 */
    Request,

    /** 应用按它给的地址去取歌曲文件或封面 */
    Media,

    /** 第一次连接某个网站 */
    Host,

    /** 用户或应用对它做的，例如允许了一项权限 */
    App
}

enum class TraceResult { Done, Refused, Failed, Cancelled }

/** 界面上用来筛选的几类 */
enum class TraceGroup { Network, Data, Change, Screen, Called, App }

/**
 * 模组做过的一件事
 *
 * 只写下做了什么、对着什么做的和结果，不写内容。[name] 是 `library.add`、`menu.标识`、`playback.resolve` 这样的技术名称，
 * [subject] 是网站、歌名或歌单名，[place] 是平台，[items] 是几首歌，[on] 分得出收藏和取消收藏。
 * 接连发生的同一件事合并成一条，[count] 是次数，[micros] 是总用时，[since] 到 [until] 是头尾两次的时刻
 */
@Serializable
data class TraceEntry(
    val kind: TraceKind,
    val name: String,
    val id: Long = 0L,
    val permission: String? = null,
    val subject: String? = null,
    /** [subject] 是用户本地歌单的名字，看得到它的人要有读歌单的权限 */
    val local: Boolean = false,
    val place: String? = null,
    val items: Int = 0,
    val on: Boolean? = null,
    val result: TraceResult = TraceResult.Done,
    /** 没做成的原因，[TraceProblem] 里的代号或一句短话 */
    val problem: String? = null,
    /** 做这件事时，它正在处理应用的哪一次调用 */
    val cause: String? = null,
    /** 是连进来的 AI 工具在试运行 */
    val trial: Boolean = false,
    val since: Long = 0L,
    val until: Long = since,
    val count: Int = 1,
    val micros: Long = 0L
) {
    val group: TraceGroup get() = when (kind) {
        TraceKind.Call, TraceKind.Event -> TraceGroup.Called
        TraceKind.Media, TraceKind.Host -> TraceGroup.Network
        TraceKind.App -> TraceGroup.App
        TraceKind.Request -> requested()
    }

    /** 按权限的名字分，以后新增的权限不用改这里 */
    private fun requested(): TraceGroup = when {
        permission == null -> TraceGroup.Data
        permission.startsWith(ModPermission.Network.id) -> TraceGroup.Network
        permission.startsWith("ui.") -> TraceGroup.Screen
        permission.endsWith(".read") || permission in PRIVATE -> TraceGroup.Data
        else -> TraceGroup.Change
    }

    /** 用户以后可能要查的：改过什么、被拒绝过什么、连过哪些网站、权限的变化。只有这些会写进磁盘 */
    internal val lasting: Boolean
        get() = result == TraceResult.Refused || kind == TraceKind.Host || kind == TraceKind.App || permission?.endsWith(".write") == true

    /** 真的连到了 [subject] 这个网站 */
    internal val reached: Boolean
        get() = group == TraceGroup.Network && kind != TraceKind.Host && result != TraceResult.Refused &&
            problem != TraceProblem.HOST && problem != TraceProblem.CONNECT

    internal fun sameAs(other: TraceEntry): Boolean =
        name == other.name && kind == other.kind && result == other.result && on == other.on && trial == other.trial &&
            subject == other.subject && place == other.place && cause == other.cause && problem == other.problem &&
            permission == other.permission

    internal operator fun plus(next: TraceEntry): TraceEntry = copy(
        until = maxOf(until, next.until), count = count + next.count, micros = micros + next.micros, items = items + next.items
    )

    private companion object {
        val PRIVATE = setOf(ModPermission.Storage.id, ModPermission.Account.id)
    }
}
