package moe.ouom.neriplayer.mod.pack

/** 编辑中的一个文件。内容不会变，改一次就换一个新的，大小和摘要因此各只算一次 */
class WorkingFile private constructor(private val written: String?, private val raw: ByteArray?) {
    constructor(text: String) : this(text, null)
    constructor(bytes: ByteArray) : this(null, bytes)

    val bytes: ByteArray get() = raw ?: checkNotNull(written).toByteArray()
    val text: String by lazy { written ?: checkNotNull(raw).toString(Charsets.UTF_8) }
    val size: Long by lazy { raw?.size?.toLong() ?: utf8Size(checkNotNull(written)) }
    val sha256: String by lazy { PackIndex.hex(bytes) }

    /** 打字时每个字都要比一次，尽量不转换 */
    fun isSame(other: WorkingFile?): Boolean = when {
        other == null -> false
        this === other -> true
        raw != null && other.raw != null -> raw.contentEquals(other.raw)
        else -> text == other.text
    }

    private companion object {
        const val ONE_BYTE = 0x80
        const val TWO_BYTES = 0x800

        /** 不为了知道大小就把几十万字编码一遍 */
        fun utf8Size(text: String): Long {
            var size = 0L
            for (char in text) size += when {
                char.code < ONE_BYTE -> 1
                // 代理对的两半合起来是四个字节
                char.code < TWO_BYTES || char.isSurrogate() -> 2
                else -> 3
            }
            return size
        }
    }
}

/** 和装着的那一份相比改了什么。单个脚本时 [isPackage] 为 false */
class WorkingChanges(val isPackage: Boolean, val files: Map<String, WorkingFile>, val removed: Set<String> = emptySet()) {
    val isEmpty: Boolean get() = files.isEmpty() && removed.isEmpty()
}

/**
 * 正在编辑的模组，全部文件都在内存里
 *
 * 和 [ModPackage] 不同，写到一半的内容不必合规：每敲一个字就换一份新的，只复制路径表，不核对也不编码。
 * 保存和导出时才用 [toPackage] 变成能安装的一份
 */
class WorkingCopy private constructor(override val isPackage: Boolean, private val files: Map<String, WorkingFile>) : ModCode {
    override val sizes: Map<String, Long> get() = files.mapValues { it.value.size }
    override val sha256: String get() = toPackage().sha256
    val paths: Set<String> get() = files.keys

    operator fun get(path: String): WorkingFile? = files[path]

    override fun read(path: String): ByteArray? = files[path]?.bytes

    override fun text(path: String): String? = files[path]?.text

    fun with(path: String, file: WorkingFile): WorkingCopy = WorkingCopy(isPackage, files + (path to file))

    fun with(path: String, text: String): WorkingCopy = with(path, WorkingFile(text))

    fun without(path: String): WorkingCopy = WorkingCopy(isPackage, files - path)

    fun moved(from: String, to: String): WorkingCopy = files[from]?.let { WorkingCopy(isPackage, files - from + (to to it)) } ?: this

    /** 变成包以后，入口就是一个模块了 */
    fun asPackage(): WorkingCopy = if (isPackage) this else WorkingCopy(true, files)

    fun with(changes: WorkingChanges): WorkingCopy = WorkingCopy(changes.isPackage, files - changes.removed + changes.files)

    /** [base] 为空时全部都算新的 */
    fun changesFrom(base: WorkingCopy?): WorkingChanges = WorkingChanges(
        isPackage, files.filter { (path, file) -> !file.isSame(base?.files?.get(path)) }, base?.files?.keys.orEmpty() - files.keys
    )

    fun isSame(other: WorkingCopy): Boolean = isPackage == other.isPackage && changesFrom(other).isEmpty

    /** 核对路径、数量和大小，不能安装时抛出 ManifestException。会编码全部文字，应在后台线程调用 */
    fun toPackage(): ModPackage = if (isPackage) ModPackage.of(files.mapValues { it.value.bytes }) else ModPackage.ofScript(script)

    companion object {
        fun of(code: ModCode) = WorkingCopy(code.isPackage, code.sizes.keys.associateWith { WorkingFile(checkNotNull(code.read(it))) })

        /** 从 [changes] 开始的一份，没有装着的那份时用 */
        fun of(changes: WorkingChanges) = WorkingCopy(changes.isPackage, changes.files)
    }
}
