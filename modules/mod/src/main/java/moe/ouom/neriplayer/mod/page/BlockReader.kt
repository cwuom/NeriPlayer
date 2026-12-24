package moe.ouom.neriplayer.mod.page

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.pack.PackedPictures
import moe.ouom.neriplayer.mod.page.BlockFields.Companion.LONG_CHARS
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 把脚本交来的内容块读成应用能画的样子
 *
 * 内容来自隔离进程，类型和长度都不可信：写错的按没写处理，太长的截短，不认识的块跳过，
 * 这样用了新内容块的模组在旧版应用里也还能看。[note] 告诉写模组的人少了什么
 */
internal class BlockReader(
    private val mod: InstalledMod,
    private val songs: suspend (List<JsonElement>) -> List<SongItem>,
    private val note: (String) -> Unit,
    private val glyph: (String) -> ModIcon? = { null },
    taken: Set<String> = emptySet()
) {
    /** 一页里的编号不分在哪一层，[taken] 是这次不换的那些内容已经用掉的 */
    private var keys = KeyRing(taken, first = 0)
    private var depth = 0
    private var nested = 0

    suspend fun blocks(values: List<JsonElement>): List<ModBlock> {
        if (values.size > MAX_BLOCKS) note("only the first $MAX_BLOCKS blocks of ${values.size} are shown")
        keys = KeyRing()
        nested = 0
        return values.take(MAX_BLOCKS).mapNotNull { block(it as? JsonObject ?: return@mapNotNull null, "") }
    }

    private suspend fun block(value: JsonObject, inside: String): ModBlock? {
        val type = (value["type"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(MAX_KEY_CHARS)
        val kind = KINDS[type]
        if (kind == null) {
            note("there is no block type '$type' in this version, it was skipped")
            return null
        }
        return kind.create(this, keys.take(idOf(value), inside + type), BlockFields(value))
    }

    /**
     * 装在 [holder] 里面的内容块。可以只写文字，也可以在数组里写 `条件 && 内容块`，和页面最外层一样
     *
     * 没写编号的从 [holder] 数起，别处多了或者少了什么，里面的还是原来那一个
     */
    suspend fun inside(holder: String, value: JsonElement): List<ModBlock> {
        if (depth >= MAX_DEPTH) {
            note("blocks can be nested up to $MAX_DEPTH levels, the rest is left out")
            return emptyList()
        }
        depth++
        try {
            return flat(value).mapNotNull { child ->
                if (++nested > MAX_NESTED) null.also { note("a page holds up to $MAX_NESTED nested blocks") } else block(child, "$holder/")
            }
        } finally {
            depth--
        }
    }

    private fun flat(value: JsonElement): List<JsonObject> = when (value) {
        is JsonArray -> value.flatMap(::flat)
        is JsonObject -> listOf(value)
        is JsonPrimitive -> if (value.isString && value.content.isNotEmpty()) listOf(JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to value))) else emptyList()
    }

    /** 只改几项，没提到的保持原样 */
    suspend fun change(block: ModBlock, change: JsonObject): ModBlock =
        KINDS[block.type]?.change(this, block, BlockFields(change)) ?: block

    /** 接在后面的一页 */
    suspend fun append(block: ModPagedBlock, items: JsonElement, paging: ModPaging?): ModBlock = when (block) {
        is ListBlock -> block.copy(items = block.items + rows(BlockFields.objects(items), KeyRing(block.items.map(PageRow::key))), paging = paging)
        is SongsBlock -> block.copy(items = block.items + songs(BlockFields.objects(items)), paging = paging)
        is CoversBlock ->
            block.copy(items = block.items + covers(block.type, BlockFields.objects(items), KeyRing(block.items.map(PageCover::key))), paging = paging)
    }

    suspend fun songItems(fields: BlockFields, old: List<SongItem>): List<SongItem> {
        val values = fields.list("items") ?: return old
        val found = songs(values)
        if (found.size < values.size) note("${values.size - found.size} songs were not recognized. A song needs id and title, and source unless it is your own")
        return found
    }

    fun rows(values: List<JsonObject>, keys: KeyRing = KeyRing()): List<PageRow> = values.map { value ->
        val fields = BlockFields(value)
        PageRow(
            key = keys.take(idOf(value), "row"),
            title = fields.text("title", ""),
            detail = fields.text("detail", ""),
            icon = icon(fields, null),
            cover = picture(fields["coverUrl"]),
            value = fields.text("value", ""),
            danger = fields.flag("danger", false),
            enabled = fields.flag("enabled", true, empty = true),
            action = action(fields, null),
            menu = buttons(fields, emptyList(), MAX_MENU, "menu"),
            buttons = buttons(fields, emptyList(), MAX_ROW_BUTTONS, "buttons"),
            swipe = swipe(fields["swipe"])
        )
    }

    /** 直接写一个按钮时是往左滑露出来的那一边 */
    private fun swipe(value: JsonElement?): PageSwipe? {
        val fields = BlockFields(value as? JsonObject ?: return null)
        val sides = PageSwipe(oneButton(fields, null, "start"), oneButton(fields, null, "end"))
        if (sides.start != null || sides.end != null) return sides
        return button(fields, ModPageButton()).takeIf { it.action != null }?.let { PageSwipe(end = it) }
    }

    fun covers(type: String, values: List<JsonObject>, keys: KeyRing = KeyRing()): List<PageCover> = values.map { value ->
        val fields = BlockFields(value)
        val playlist = type == PLAYLISTS
        PageCover(
            key = keys.take(idOf(value), "cover"),
            title = fields.text("title", ""),
            detail = fields.text("detail", if (playlist) fields.text("description", "") else ""),
            count = fields.count("songCount"),
            cover = picture(fields["coverUrl"]),
            icon = icon(fields, null),
            action = action(fields, if (playlist) ModPageAction(open = ModPageTarget(playlist = playlistOf(value))) else null),
            badge = fields.text("badge", "", MAX_BADGE_CHARS),
            overlay = oneButton(fields, null, "overlay")
        )
    }

    /** 只带上打开歌单需要的几项，免得把脚本附带的一大段内容记进页面地址 */
    private fun playlistOf(value: JsonObject) = JsonObject(value.filterKeys(PLAYLIST_FIELDS::contains))
    private fun albumOf(value: JsonObject) = JsonObject(value.filterKeys(ALBUM_FIELDS::contains))
    private fun artistOf(value: JsonObject) = JsonObject(value.filterKeys(ARTIST_FIELDS::contains))

    fun options(fields: BlockFields, old: List<ModPageOption>): List<ModPageOption> {
        val items = fields.items("options") ?: return old
        return items.take(MAX_OPTIONS).mapNotNull { option ->
            val value = option.primitive("value", null) ?: option.primitive("title", null) ?: return@mapNotNull null
            ModPageOption(value, option.text("title", value.content), icon(option, null))
        }.distinctBy(ModPageOption::value)
    }

    fun buttons(fields: BlockFields, old: List<ModPageButton>, limit: Int = MAX_BUTTONS, name: String = "items"): List<ModPageButton> =
        fields.items(name)?.take(limit)?.map { button(it, ModPageButton()) } ?: old

    /** 应用自带图标的名字也认，名单在指南里。画不出来的在界面上空着 */
    fun icon(fields: BlockFields, old: ModIcon?): ModIcon? {
        val icon = fields.icon("icon", old) ?: return null
        val name = icon.layers.singleOrNull()?.path?.takeIf(ICON_NAME::matches) ?: return icon
        return glyph(name) ?: null.also { note("there is no icon called $name, the names are in the guide") }
    }

    fun button(fields: BlockFields, old: ModPageButton): ModPageButton = ModPageButton(
        title = fields.text("title", old.title),
        icon = icon(fields, old.icon),
        style = fields.choice("style", old.style, PageButtonStyle.entries),
        enabled = fields.flag("enabled", old.enabled, empty = true),
        action = action(fields, old.action)
    )

    /** 标题右边、提示下面这类只放得下一个的按钮 */
    fun oneButton(fields: BlockFields, old: ModPageButton?, name: String = "button"): ModPageButton? =
        fields.read(name, old, null) { value -> (value as? JsonObject)?.let { button(BlockFields(it), ModPageButton()) } }

    /** 长按只有脚本处理得了 */
    fun longAction(fields: BlockFields, old: ModPageAction?): ModPageAction? = fields.handler("onLongClick", old?.run)?.let(::ModPageAction)

    fun action(fields: BlockFields, old: ModPageAction?): ModPageAction? {
        val run = fields.handler("onClick", old?.run)
        val open = fields.read("open", old?.open, null, ::target)
        return if (run == null && open == null) null else ModPageAction(run, open)
    }

    private fun target(value: JsonElement): ModPageTarget? {
        if (value is JsonNull) return null
        if (value is JsonPrimitive) return ModPageTarget(value.content)
        val target = targetOf(value) ?: return null.also { note("open needs a page id, { page, params }, { playlist }, { album } or { artist }") }
        return target.copy(playlist = target.playlist?.let(::playlistOf), album = target.album?.let(::albumOf), artist = target.artist?.let(::artistOf))
    }

    fun picture(value: JsonElement?): String? {
        val url = (value as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty) ?: return null
        val allowed = PackedPictures.addressOf(mod, url) ?: ModSongs.usableCover(mod, JsonObject(mapOf("coverUrl" to value)))
        if (allowed == null) note("a picture was left out. Its host has to be listed in @permission network, or its path in the package has to be right: ${url.take(MAX_URL_CHARS)}")
        return allowed
    }

    fun warn(message: String) = note(message)

    /** 认不出来的颜色当作没写 */
    fun color(value: JsonElement?): PageColor? {
        val text = (value as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty) ?: return null
        return PageColor.parse(text) ?: null.also { note("unknown color ${text.take(MAX_KEY_CHARS)}. Use a theme name such as primary, primary/0.4 or #RRGGBB") }
    }

    fun paging(fields: BlockFields, old: ModPaging?): ModPaging? =
        fields.read("more", old, null) { value -> BlockFields.handlerOf(value)?.let { ModPaging(it) } }

    private fun idOf(value: JsonObject): String? = (value["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() && it.length <= MAX_KEY_CHARS }

    /** 一页里的编号不能重复，重复的和没写的按出现的顺序补一个。接着往下排时从 [first] 数起 */
    class KeyRing(used: Collection<String> = emptyList(), private val first: Int = used.size) {
        private val used = used.toHashSet()
        private val next = HashMap<String, Int>()

        /** 没写编号的按种类各数各的，前面多出或者少了别的内容时，后面的还是原来那一个 */
        fun take(id: String?, prefix: String): String {
            if (id != null && used.add(id)) return id
            while (true) {
                val number = next[prefix] ?: first
                next[prefix] = number + 1
                "$prefix#$number".let { if (used.add(it)) return it }
            }
        }
    }

    companion object {
        const val PLAYLISTS = "playlists"
        const val MAX_BLOCKS = 200
        private const val MAX_DEPTH = 8
        private const val MAX_NESTED = 1_000
        private const val MAX_MENU = 12
        private const val MAX_ROW_BUTTONS = 3
        private const val MAX_BADGE_CHARS = 24
        private const val MAX_OPTIONS = 200
        private const val MAX_BUTTONS = 12
        private const val MAX_KEY_CHARS = 100
        private const val MAX_URL_CHARS = 200
        private const val MAX_PARAMS_CHARS = 8_000
        /** 路径的第一个指令后面一定是数字，连着两个字母的就是名字 */
        private val ICON_NAME = Regex("[A-Za-z]{2}[A-Za-z0-9]*")
        private val PLAYLIST_FIELDS = setOf("id", "title", "description", "coverUrl", "songCount", "editable")
        private val ALBUM_FIELDS = setOf("id", "title", "artist", "coverUrl", "songCount", "date")
        private val ARTIST_FIELDS = setOf("id", "name", "coverUrl", "detail")

        /** 页面和参数，或者自己音源里的一个歌单、专辑或歌手。参数会写进页面的地址，所以不能太长 */
        fun targetOf(value: JsonElement): ModPageTarget? {
            val fields = value as? JsonObject ?: return null
            val page = (fields["page"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val params = fields["params"] as? JsonObject ?: JsonObject(emptyMap())
            val target = ModPageTarget(
                page, params, fields["playlist"] as? JsonObject, fields["album"] as? JsonObject, fields["artist"] as? JsonObject
            )
            return target.takeIf { (it.isNative || page.isNotEmpty()) && params.toString().length <= MAX_PARAMS_CHARS }
        }

        private val KINDS: Map<String, BlockKind<*>> = blockKinds()
    }
}

/** 一种内容块：没写任何内容时的样子，和怎么把写了的填进去 */
internal class BlockKind<T : ModBlock>(private val blank: (String) -> T, private val fill: suspend BlockReader.(T, BlockFields) -> T) {
    suspend fun create(reader: BlockReader, key: String, fields: BlockFields): T = reader.fill(blank(key), fields)

    @Suppress("UNCHECKED_CAST")
    suspend fun change(reader: BlockReader, block: ModBlock, fields: BlockFields): T = reader.fill(block as T, fields)
}

private fun blockKinds(): Map<String, BlockKind<*>> = contentKinds() + listKinds() + controlKinds() + layoutKinds()

private fun contentKinds() = mapOf(
    "heading" to BlockKind({ HeadingBlock(it) }) { old, new ->
        old.copy(
            text = new.text("text", old.text), detail = new.text("detail", old.detail), button = oneButton(new, old.button),
            sticky = new.flag("sticky", old.sticky), action = action(new, old.action)
        )
    },
    "text" to BlockKind({ TextBlock(it) }) { old, new -> textBlock(old, new) },
    "note" to BlockKind({ NoteBlock(it) }) { old, new ->
        old.copy(
            title = new.text("title", old.title), text = new.text("text", old.text, LONG_CHARS),
            tone = new.choice("tone", old.tone, PageTone.entries), button = oneButton(new, old.button)
        )
    },
    "image" to BlockKind({ ImageBlock(it) }) { old, new ->
        old.copy(
            url = if (new.has("url")) picture(new["url"]) else old.url, ratio = new.number("ratio", old.ratio, DEFAULT_RATIO).coerceIn(MIN_RATIO, MAX_RATIO),
            caption = new.text("caption", old.caption), action = action(new, old.action), box = style(new, old.box)
        )
    },
    "progress" to BlockKind({ ProgressBlock(it) }) { old, new ->
        old.copy(title = new.text("title", old.title), detail = new.text("detail", old.detail), value = new.portion("value", old.value))
    },
    "divider" to BlockKind({ DividerBlock(it) }) { old, _ -> old },
    "space" to BlockKind({ SpaceBlock(it) }) { old, new -> old.copy(size = new.number("size", old.size).coerceIn(0f, MAX_SPACE)) },
    "empty" to BlockKind({ EmptyBlock(it) }) { old, new ->
        old.copy(
            title = new.text("title", old.title), detail = new.text("detail", old.detail, LONG_CHARS),
            icon = icon(new, old.icon), button = oneButton(new, old.button)
        )
    }
)

private fun listKinds() = mapOf(
    "list" to BlockKind({ ListBlock(it) }) { old, new ->
        old.copy(items = new.list("items")?.let { rows(it) } ?: old.items, paging = paging(new, old.paging))
    },
    "songs" to BlockKind({ SongsBlock(it) }) { old, new ->
        old.copy(
            items = songItems(new, old.items), numbered = new.flag("numbered", old.numbered, empty = true),
            action = action(new, old.action), paging = paging(new, old.paging), rows = rowCount(new, old.rows, 0),
            paged = new.flag("paged", old.paged)
        )
    },
    "covers" to coverKind("covers"),
    BlockReader.PLAYLISTS to coverKind(BlockReader.PLAYLISTS),
    "stats" to BlockKind({ StatsBlock(it) }) { old, new ->
        old.copy(items = new.items("items")?.take(MAX_STATS)?.map { PageStat(it.text("title", ""), it.text("value", ""), it.text("detail", ""), icon(it, null)) } ?: old.items)
    },
    "bars" to BlockKind({ BarsBlock(it) }) { old, new ->
        old.copy(
            items = new.items("items")?.take(MAX_BARS)?.map { PageBar(it.text("title", ""), it.number("value", 0f).coerceAtLeast(0f), it.text("label", "")) } ?: old.items,
            max = new.number("max", old.max)
        )
    }
)

private fun coverKind(type: String) = BlockKind({ CoversBlock(it, type) }) { old, new ->
    old.copy(
        items = new.list("items")?.let { covers(type, it) } ?: old.items, grid = new.flag("grid", old.grid),
        shape = new.choice("shape", old.shape, PageCoverShape.entries), paging = paging(new, old.paging), rows = rowCount(new, old.rows, 1)
    )
}

private fun rowCount(fields: BlockFields, old: Int, least: Int): Int =
    fields.number("rows", old.toFloat(), least.toFloat()).toInt().coerceIn(least, MAX_SHELF_ROWS)

private fun controlKinds() = mapOf(
    "button" to BlockKind({ ButtonsBlock(it, "button") }) { old, new ->
        old.copy(items = listOf(button(new, old.items.firstOrNull() ?: ModPageButton())))
    },
    "buttons" to BlockKind({ ButtonsBlock(it, "buttons") }) { old, new -> old.copy(items = buttons(new, old.items)) },
    "tabs" to BlockKind({ TabsBlock(it) }) { old, new ->
        old.copy(
            options = options(new, old.options), value = new.primitive("value", old.value), onChange = new.handler("onChange", old.onChange),
            sticky = new.flag("sticky", old.sticky)
        )
    },
    "input" to inputKind("input", PageInputKind.Text),
    "search" to inputKind("search", PageInputKind.Search),
    "switch" to BlockKind({ SwitchBlock(it) }) { old, new ->
        old.copy(
            title = new.text("title", old.title), detail = new.text("detail", old.detail), icon = icon(new, old.icon),
            value = new.switched("value", old.value), enabled = new.flag("enabled", old.enabled, empty = true), onChange = new.handler("onChange", old.onChange)
        )
    },
    "select" to BlockKind({ SelectBlock(it) }) { old, new ->
        old.copy(
            title = new.text("title", old.title), detail = new.text("detail", old.detail), icon = icon(new, old.icon),
            options = options(new, old.options), value = new.primitive("value", old.value),
            enabled = new.flag("enabled", old.enabled, empty = true), onChange = new.handler("onChange", old.onChange)
        )
    },
    "slider" to BlockKind({ SliderBlock(it) }) { old, new ->
        old.copy(
            title = new.text("title", old.title), detail = new.text("detail", old.detail), value = new.position("value", old.value),
            min = new.number("min", old.min), max = new.number("max", old.max, empty = 1f), step = new.number("step", old.step).coerceAtLeast(0f),
            unit = new.text("unit", old.unit, MAX_UNIT_CHARS), enabled = new.flag("enabled", old.enabled, empty = true),
            onChange = new.handler("onChange", old.onChange)
        ).ordered()
    }
)

private fun inputKind(type: String, kind: PageInputKind) = BlockKind({ InputBlock(it, type, kind) }) { old, new ->
    old.copy(
        kind = new.choice("kind", old.kind, listOf(kind) + PageInputKind.entries), title = new.text("title", old.title),
        value = new.words("value", old.value), placeholder = new.text("placeholder", old.placeholder),
        onChange = new.handler("onChange", old.onChange), onSubmit = new.handler("onSubmit", old.onSubmit)
    )
}

/** 上下限写反或者写成一样时，滑块画不出来 */
private fun SliderBlock.ordered(): SliderBlock {
    val top = if (max > min) max else min + 1f
    return copy(max = top, value = value?.coerceIn(min, top))
}

private const val DEFAULT_RATIO = 16f / 9f
private const val MIN_RATIO = 0.2f
private const val MAX_RATIO = 5f
private const val MAX_SPACE = 200f
private const val MAX_SHELF_ROWS = 5
private const val MAX_STATS = 60
private const val MAX_BARS = 200
private const val MAX_UNIT_CHARS = 16
