package moe.ouom.neriplayer.mod.ui

import moe.ouom.neriplayer.mod.manifest.ModCoverPose

/** 自带的几种过渡，和模组自己写的走同一条路。大多只写右边，左边是镜像 */
internal enum class CoverStyle(val id: String, val poses: List<ModCoverPose>, val top: CoverTop = CoverTop.Near) {
    /** 并排平移，走远了淡出 */
    Slide("slide", listOf(ModCoverPose(0.7f, x = 0.84f, scale = 0.95f, alpha = 0.92f), ModCoverPose(1f, x = 1.2f, scale = 0.92f, alpha = 0f))),

    /** 像把一张卡片拨出去，带一点弧线和旋转 */
    Cards(
        "cards",
        listOf(
            ModCoverPose(0.65f, x = 0.8f, y = 0.035f, scale = 0.97f, rotate = 5f, alpha = 0.95f),
            ModCoverPose(1f, x = 1.24f, y = 0.09f, scale = 0.94f, rotate = 9f, alpha = 0f)
        )
    ),

    /** 后一首压在下面，上面那张拿开以后浮上来 */
    Stack(
        "stack",
        listOf(
            ModCoverPose(-1f, x = -1.3f, rotate = -11f, alpha = 0f), ModCoverPose(-0.75f, x = -0.98f, rotate = -8f),
            ModCoverPose(0.9f, scale = 0.86f), ModCoverPose(1f, scale = 0.84f, alpha = 0f)
        ),
        CoverTop.Previous
    ),

    /** 立方体的两个面 */
    Cube(
        "cube",
        listOf(
            ModCoverPose(0.96f, x = 0.96f, rotateY = 86.4f, pivotX = 0f), ModCoverPose(1f, x = 1f, rotateY = 90f, alpha = 0f, pivotX = 0f)
        )
    ),

    /** 翻到背面，背面是另一首 */
    Flip(
        "flip",
        listOf(
            ModCoverPose(0.5f, scale = 0.9f, rotateY = 90f), ModCoverPose(0.502f, scale = 0.9f, rotateY = 90.36f, alpha = 0f),
            ModCoverPose(1f, rotateY = 180f, alpha = 0f)
        )
    ),

    /** 前后两首侧着立在旁边，停下来也看得见 */
    Flow(
        "flow",
        listOf(
            ModCoverPose(1f, x = 0.74f, scale = 0.8f, rotateY = -46f, alpha = 0.72f),
            ModCoverPose(2f, x = 1.24f, scale = 0.7f, rotateY = -52f, alpha = 0f)
        )
    ),

    /** 前一首放大着散开，后一首从里面长出来 */
    Zoom(
        "zoom",
        listOf(ModCoverPose(-1f, scale = 1.28f, alpha = 0f), ModCoverPose(0.9f, scale = 0.75f, alpha = 0.3f), ModCoverPose(1f, scale = 0.72f, alpha = 0f)),
        CoverTop.Previous
    ),

    /** 原地淡出。下面那张是实的，中途不会透出背景 */
    Fade("fade", listOf(ModCoverPose(-1f, alpha = 0f), ModCoverPose(0.97f), ModCoverPose(1f, alpha = 0f)), CoverTop.Previous)
}
