package moe.ouom.neriplayer.mod.manifest

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * 模组运行一次后声明的全部接入点，随模组一起存盘
 *
 * 应用启动时只读这份快照：背景、文字、菜单直接生效，音源直接出现在列表里，
 * 都不需要启动脚本引擎。真正要执行模组代码时才拉起隔离进程
 */
@Serializable
data class ModContributions(
    val events: List<String> = emptyList(),
    val hooks: List<String> = emptyList(),
    val source: ModSourceSpec? = null,
    val lxSources: Map<String, LxSourceSpec> = emptyMap(),
    val menu: List<ModMenuItem> = emptyList(),
    val tasks: List<ModTask> = emptyList(),
    val server: ModServerSpec? = null,
    val audio: List<ModSoundNode> = emptyList(),
    val live: ModLiveSpec? = null,
    val ui: ModUiContributions = ModUiContributions(),
    val gestures: List<ModGesture> = emptyList(),
    val pages: List<ModPageSpec> = emptyList(),
    val buttons: List<ModBarButton> = emptyList(),
    val tabs: List<ModPageTab> = emptyList(),
    val cards: List<ModCard> = emptyList(),
    val home: ModHomeSpec? = null
)

/** 模组自己的一个页面。内容要打开以后才由脚本给出 */
@Serializable
data class ModPageSpec(
    val id: String, val title: String, val icon: ModIcon? = null, val description: String = "",
    /** 两边留多宽，为空时和应用的列表一样 */
    val inset: Float? = null,
    /** 只给卡片、标签或别的页面用，不列在模组详情里。照样能打开 */
    val hidden: Boolean = false
)

/**
 * 要打开的页面和交给它的参数。[playlist]、[album] 和 [artist] 不为空时打开的是自己音源里的那一个，
 * [section] 是探索页或首页的一个分区完整的内容，只有应用自己会用
 */
@Serializable
data class ModPageTarget(
    val page: String = "",
    val params: JsonObject = JsonObject(emptyMap()),
    val playlist: JsonObject? = null,
    val album: JsonObject? = null,
    val artist: JsonObject? = null,
    val section: JsonObject? = null
) {
    /** 应用自己画的页面，不需要模组有这一页 */
    val isNative: Boolean get() = playlist != null || album != null || artist != null || section != null
}

/** 顶栏上的按钮。[page] 为空时由脚本处理点击；[badge] 是空文字时只显示一个小圆点 */
@Serializable
data class ModBarButton(
    val id: String,
    val place: String,
    val title: String,
    val icon: ModIcon? = null,
    val badge: String? = null,
    val page: ModPageTarget? = null
)

/** 直接显示一个页面的标签，[title] 省略时用页面的标题。[source] 时它代替应用给这个模组的音源画的那一页，不另外多出一个标签 */
@Serializable
data class ModPageTab(
    val id: String, val place: String, val page: ModPageTarget, val title: String? = null, val icon: ModIcon? = null, val source: Boolean = false
)

/** 放在应用自己的页面里的一块，内容是 [page] 那一页的前面几块。[title] 为空时不写标题 */
@Serializable
data class ModCard(val id: String, val place: String, val page: ModPageTarget, val title: String? = null)

/**
 * 模组想要的首页。[page] 不为空时整页换成它，否则只是按 [order] 排一排应用自己的那些部分，再藏起 [hidden] 里的
 *
 * 部分的标识是普通文字，应用自己的和音源模组加的写在一起，不认识的不管
 */
@Serializable
data class ModHomeSpec(val page: ModPageTarget? = null, val order: List<String> = emptyList(), val hidden: List<String> = emptyList())

/** 应用开着的时候每隔 [hours] 小时做一次的事 */
@Serializable
data class ModTask(val id: String, val hours: Float)

/**
 * 模组开放的端口，每个模组最多一个
 *
 * [lan] 是脚本希望同一网络里的设备也能连，要不要给由权限决定。[open] 表示不需要密钥。
 * [origins] 是允许跨域访问的网页，[routes] 只用来展示和试运行，例如 `GET /songs/:id`
 */
@Serializable
data class ModServerSpec(
    val port: Int,
    val lan: Boolean = false,
    val open: Boolean = false,
    val origins: List<String> = emptyList(),
    val routes: List<String> = emptyList()
)

/** 效果链里的一环。[values] 是脚本写了的参数，`mix` 和 `enabled` 也在里面，没写的用默认值 */
@Serializable
data class ModSoundNode(val id: String, val type: String, val values: Map<String, Float> = emptyMap())

/**
 * 想怎么听正在播放的声音。[waveform] 是波形要几个点，0 表示不要；[background] 为真时退到后台也听；
 * [listener] 是脚本这次运行里第几次开始听，停了又用同样的选项听也是新的一次
 */
@Serializable
data class ModLiveSpec(
    val bands: Int = 32, val fps: Int = 20, val waveform: Int = 0, val background: Boolean = false, val listener: Int = 0
) {
    fun checked() = copy(bands = bands.coerceIn(1, 128), fps = fps.coerceIn(1, 30), waveform = waveform.coerceIn(0, 256))
}

@Serializable
data class ModSourceSpec(
    val name: String,
    val qualities: List<String> = emptyList(),
    val methods: List<String> = emptyList(),
    val login: ModLoginSpec? = null,
    val icon: ModIcon? = null,
    /** [qualities] 里由模组自己命名的那些，四个通用的档位不在里面 */
    val levels: List<ModQualityLevel> = emptyList(),
    /** 能搜哪几类，空的就是只能搜歌 */
    val kinds: List<ModListKind> = emptyList(),
    /** 探索页的分类 */
    val tags: List<ModSourceTag> = emptyList(),
    /** 哪些网站的链接归这个模组认 */
    val linkHosts: List<String> = emptyList()
) {
    fun supports(method: String): Boolean = method in methods
}

/** 模组自己的音质档位，排在前面的低。[like] 是四个通用档位里最接近的一个 */
@Serializable
data class ModQualityLevel(val id: String, val title: String, val detail: String? = null, val like: String? = null)

/** 一类内容。[type] 是 songs、albums、artists 或 playlists，[title] 为空时用应用自己的叫法 */
@Serializable
data class ModListKind(val id: String, val title: String? = null, val type: String = id)

@Serializable
data class ModSourceTag(val id: String, val title: String)

/** 填表、扫码和网页三种登录方式可以只提供一种，也可以都有，由用户挑 */
@Serializable
data class ModLoginSpec(
    val hint: String = "",
    val fields: List<ModLoginField> = emptyList(),
    val form: Boolean = true,
    val qr: Boolean = false,
    val web: ModWebLogin? = null
)

/** 在网页上登录。出现 [done] 里的全部 Cookie 就算登录好了，没写时由用户自己点完成 */
@Serializable
data class ModWebLogin(val url: String, val done: List<String> = emptyList())

@Serializable
data class ModLoginField(
    val key: String,
    val title: String,
    val type: String = TYPE_TEXT,
    val placeholder: String = ""
) {
    companion object {
        const val TYPE_TEXT = "text"
        const val TYPE_PASSWORD = "password"

        /** 自建服务器地址，用户填写后该主机才会加入这个模组的联网白名单 */
        const val TYPE_SERVER = "server"
    }
}

@Serializable
data class LxSourceSpec(val name: String = "", val qualities: List<String> = emptyList())

/** [sources] 为空时每首歌的菜单里都有，否则只出现在来自这些平台或模组的歌上。[targets] 是在哪几种东西的菜单里 */
@Serializable
data class ModMenuItem(
    val id: String, val title: String, val icon: ModIcon? = null, val sources: List<String> = emptyList(),
    val targets: List<String> = listOf(ModSubject.SONG)
) {
    fun appliesTo(source: String): Boolean = sources.isEmpty() || source in sources

    /** 一次选了很多首时来源可能不止一个，只要有一首对得上就算 */
    fun appliesTo(subject: ModSubject): Boolean =
        subject.kind in targets && (sources.isEmpty() || subject.sources.any(sources::contains))
}

@Serializable
data class ModUiContributions(
    val background: ModBackground? = null,
    val effects: Map<String, ModEffect> = emptyMap(),
    val texts: Map<String, Map<String, String>> = emptyMap(),
    val icons: Map<String, ModIcon> = emptyMap(),
    val theme: ModTheme? = null,
    val coverMotion: ModCoverMotion? = null,
    val schedule: List<ModScheduledLayer> = emptyList()
)

/**
 * 只在指定日期生效的外观，盖在同一个模组平时的外观上面
 *
 * 由应用按当天日期挑选，到了节日不需要启动模组
 */
@Serializable
data class ModScheduledLayer(
    val dates: List<ModDateRange>,
    val background: ModBackground? = null,
    val effects: Map<String, ModEffect> = emptyMap(),
    val texts: Map<String, Map<String, String>> = emptyMap(),
    val icons: Map<String, ModIcon> = emptyMap(),
    val theme: ModTheme? = null,
    val coverMotion: ModCoverMotion? = null
) {
    /** [today] 的格式是 `yyyy-MM-dd` */
    fun isActive(today: String): Boolean = dates.any { today in it }
}

/** 起止两天都包含在内。`MM-dd` 每年重复，可以跨年；`yyyy-MM-dd` 只算那一年，农历节日用这种 */
@Serializable
data class ModDateRange(val from: String, val to: String = from) {
    operator fun contains(today: String): Boolean {
        val day = today.takeLast(from.length)
        // 补零的日期按文字比较就是按先后比较
        return if (from <= to) day in from..to else day >= from || day <= to
    }
}

/** 主题色，写成 `#RRGGBB`。[followCover] 为真时，正在播放的封面取得到颜色就用封面的 */
@Serializable
data class ModTheme(val color: String, val followCover: Boolean = false) {
    /** 不带井号的六位色值，写错了就是 null */
    val seedHex: String? get() = color.removePrefix("#").uppercase().takeIf(HEX_COLOR::matches)
}

private val HEX_COLOR = Regex("[0-9A-F]{6}")

/**
 * 换歌时播放页的封面怎样过渡
 *
 * [poses] 有内容时按它画，否则用 [style] 说的那一套。[always] 为假时只管手指拖动，为真时按按钮和自动切歌也这样过渡
 */
@Serializable
data class ModCoverMotion(
    val style: String? = null,
    val always: Boolean = false,
    val stiffness: Float? = null,
    val damping: Float? = null,
    val top: String? = null,
    val poses: List<ModCoverPose> = emptyList()
)

/** 封面离中间 [at] 张远时的样子，1 是后一首，-1 是前一首。[x]、[y] 以封面的边长为单位 */
@Serializable
data class ModCoverPose(
    val at: Float,
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 1f,
    val rotate: Float = 0f,
    val rotateX: Float = 0f,
    val rotateY: Float = 0f,
    val alpha: Float = 1f,
    val pivotX: Float = 0.5f,
    val pivotY: Float = 0.5f
)

/** 省略的字段保持应用默认值。[shader] 为空时只调整内置背景的参数 */
@Serializable
data class ModBackground(
    val shader: String? = null,
    val uniforms: JsonObject? = null,
    val speed: Float? = null,
    val reactivity: Float? = null,
    val saturation: Float? = null,
    val brightness: Float? = null,
    val colors: List<String>? = null
)

@Serializable
data class ModEffect(
    val shader: String,
    val slot: String = SLOT_OVERLAY,
    val uniforms: JsonObject? = null,
    val alpha: Float = 1f
) {
    companion object {
        /** 铺在播放页最上层，不接收触摸 */
        const val SLOT_OVERLAY = "player.overlay"

        /** 画在播放页的背景之上、封面和按钮之下 */
        const val SLOT_BACKDROP = "player.backdrop"

        /** 作用在封面图上，着色器用 `image` 取封面像素 */
        const val SLOT_COVER = "player.cover"

        /** `neri.ui.background` 自带着色器时使用，模组不能在 effect 里直接写这个位置 */
        const val SLOT_BACKGROUND = "player.background"
    }
}

/** 24×24 画布上的矢量图标。[selected] 是选中时换用的图层，省略时两种状态一样 */
@Serializable
data class ModIcon(val layers: List<ModIconLayer>, val selected: List<ModIconLayer>? = null) {
    companion object {
        const val VIEWPORT = 24f
        const val MAX_LAYERS = 64

        /** 清单里 `@icon` 的内容：一条填充的路径，或者 `stroke=2` 加一条只描边的路径 */
        fun ofManifest(text: String): ModIcon {
            val (width, path) = outlined.matchEntire(text)?.destructured ?: return ModIcon(listOf(ModIconLayer(text, evenOdd = true)))
            return ModIcon(listOf(ModIconLayer(path, stroke = width.toFloat())))
        }

        private val outlined = Regex("stroke=(\\d+(?:\\.\\d+)?) (.+)")

        const val STROKE = "stroke="

        /** 首页标题旁边的小装饰，其余位置是 `nav.` 加导航项 */
        const val HOME_TITLE = "home.title"
    }
}

/** 先缩放、旋转，再移到 [x]、[y]。[color] 省略时跟随所在位置的主题色；[stroke] 是线宽，省略时填充 */
@Serializable
data class ModIconLayer(
    val path: String,
    val color: String? = null,
    val stroke: Float? = null,
    val alpha: Float = 1f,
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 1f,
    val rotate: Float = 0f,
    val evenOdd: Boolean = false
)
