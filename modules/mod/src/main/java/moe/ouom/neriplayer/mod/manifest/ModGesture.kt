package moe.ouom.neriplayer.mod.manifest

import kotlinx.serialization.Serializable

/** 能用手势的几块地方。`Player` 是播放页上封面、歌词和按钮以外的地方 */
enum class GestureArea(val id: String) { Cover("cover"), Lyrics("lyrics"), Player("player") }

enum class GestureKind(val id: String) {
    Tap("tap"),
    DoubleTap("doubleTap"),
    LongPress("longPress"),
    SwipeLeft("swipeLeft"),
    SwipeRight("swipeRight"),
    TwoFingerTap("twoFingerTap"),
    TwoFingerSwipeLeft("twoFingerSwipeLeft"),
    TwoFingerSwipeRight("twoFingerSwipeRight"),
    TwoFingerSwipeUp("twoFingerSwipeUp"),
    TwoFingerSwipeDown("twoFingerSwipeDown"),

    /** 封面跟着手指走，松手时才告诉模组往哪边。动画由应用自己画，模组收不到中间的位置 */
    Drag("drag")
}

/**
 * 模组事先声明要用的一个手势
 *
 * 手指落下时应用就知道该不该由自己处理，不用等脚本回答。[replace] 为真时，应用自己在这里的同一个手势不再生效
 */
@Serializable
data class ModGesture(val area: String, val kind: String, val replace: Boolean = false)

/** 某一处的一个手势 */
data class GestureSpot(val area: GestureArea, val kind: GestureKind) {
    /** 脚本里处理它的那个函数的名字 */
    val handler: String get() = "gesture.${area.id}.${kind.id}"

    companion object {
        /** 模组写了这个版本不认识的地方或手势时是 null */
        fun of(gesture: ModGesture): GestureSpot? {
            val area = GestureArea.entries.firstOrNull { it.id == gesture.area } ?: return null
            val kind = GestureKind.entries.firstOrNull { it.id == gesture.kind } ?: return null
            return GestureSpot(area, kind)
        }
    }
}
