package moe.ouom.neriplayer.kmp.mod

/** 模组这一侧出的问题，和安卓提示里的几种一一对应 */
enum class ModTroubleKind {
    /** [ModTrouble.detail] 是权限的编号 */
    MISSING_PERMISSION,
    STOPPED,
    TIMEOUT,
    /** 要用的平台没有登录，[ModTrouble.detail] 是平台的编号 */
    SIGNED_OUT,
    /** 登录刚换过新的，再试一次就好 */
    RENEWED,
    EXPIRED,
    /** 模组写给用户看的原因，照原文显示 */
    REASON,
    /** 歌曲所属的模组没有安装或被停用 */
    MISSING_MOD,
    /** 模组音源放不了这首 */
    UNPLAYABLE,
    INSECURE_ADDRESS,
    /** 登录表单里的服务器地址写错了 */
    BAD_SERVER,
    NO_HEADER, NO_NAME, BAD_ID, UNSUPPORTED_API, UNKNOWN_PERMISSION, BAD_HOST, BAD_SETTING, BAD_UPDATE_URL, TOO_LARGE,
    /** 由几个文件组成的包哪里不对 */
    BAD_ARCHIVE, PACKAGE_TOO_LARGE, NO_ENTRY, BAD_PATH, BAD_WORDS,
    OTHER
}

/** [detail] 可能来自脚本，只能当普通文字显示 */
data class ModTrouble(val kind: ModTroubleKind, val detail: String = "")
