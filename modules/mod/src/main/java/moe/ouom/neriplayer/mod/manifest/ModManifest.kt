package moe.ouom.neriplayer.mod.manifest

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

@Serializable
enum class ModKind {
    @SerialName("neri")
    Neri,

    @SerialName("lx")
    Lx
}

@Serializable
data class ModManifest(
    val id: String,
    val kind: ModKind,
    val name: String,
    val version: String = "",
    val author: String = "",
    val description: String = "",
    val homepage: String = "",
    val updateUrl: String = "",
    val api: Int = 1,
    val permissions: List<String> = emptyList(),
    val networkHosts: List<String> = emptyList(),
    val settings: List<ModSetting> = emptyList(),
    /** 24×24 画布上的 SVG 路径，重叠的部分镂空；线条图标在前面写 `stroke=线宽`。空着时应用用名字的第一个字代替 */
    val icon: String = "",
    /** `#RRGGBB`，只取色相，深浅由应用按主题决定 */
    val color: String = ""
) {
    val requestedPermissions: Set<ModPermission>
        get() = permissions.mapNotNullTo(LinkedHashSet(), ModPermission::find)
}

@Serializable
enum class ModSettingType {
    @SerialName("switch")
    Switch,

    @SerialName("select")
    Select,

    @SerialName("slider")
    Slider,

    @SerialName("text")
    Text,

    /** 没有值，点了以后交给 `neri.settings.onClick` 登记的函数 */
    @SerialName("button")
    Button
}

@Serializable
data class ModSettingOption(val value: String, val title: String = value)

/** 模组声明的一个设置项，由应用用统一控件渲染，模组只能读到结果 */
@Serializable
data class ModSetting(
    val key: String,
    val type: ModSettingType,
    val title: String,
    val description: String = "",
    val default: JsonPrimitive? = null,
    val options: List<ModSettingOption> = emptyList(),
    val min: Double = 0.0,
    val max: Double = 1.0,
    val step: Double = 0.0
)
