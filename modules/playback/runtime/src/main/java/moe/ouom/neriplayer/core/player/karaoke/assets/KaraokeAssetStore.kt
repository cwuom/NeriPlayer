package moe.ouom.neriplayer.core.player.karaoke.assets

import android.os.Build
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

private const val MANIFEST_FILE = "manifest.json"
private const val PENDING_MANIFEST_FILE = "manifest.pending.json"
private const val IMPORT_PREFIX = "import-"
private const val PART_SUFFIX = ".part"
// 和 neri-vocal-sep/mtk/session.h 里的命名一致
private const val NETWORKS_PREFIX = "network-"
private const val COMPILED_SUFFIX = ".bin"
private const val REJECTED_SUFFIX = ".rejected"

/** 每开始编译一次，原生代码就往里写一个字节，成功后删掉 */
private const val TRYING_SUFFIX = ".trying"
private const val MAX_UNFINISHED_SETUPS = 2L

// 和 neri-vocal-sep/npu/self_check.h 里的命名一致
private const val CHECK_PREFIX = "checked-"

/** 没通过核对的记录，以及开了头还没有结果的记录 */
private val SETUP_RECORD_SUFFIXES = listOf(REJECTED_SUFFIX, TRYING_SUFFIX)
private const val RUNTIME_DIRECTORY = "runtime"

/** 刚启动就开始导入时，新副本的修改时间可能和启动时刻几乎一样，留出余量才不会误删 */
private const val LEFTOVER_IMPORT_AGE_MS = 60_000L
private const val MAX_LIBRARY_BYTES = 96L * 1024 * 1024
private const val COPY_BUFFER_BYTES = 1 shl 16

/** 卡拉 OK 和歌词对齐共用同一份 CPU 运行库，两边可能同时在装 */
private val RuntimeInstallLock = Any()

/** 这个文件夹里有没有编译好的网络；核对通过以后才会改成这个后缀 */
internal fun hasCompiledNetwork(directory: File): Boolean = directory.filesEndingWith(COMPILED_SUFFIX).isNotEmpty()

private fun File.filesEndingWith(suffix: String): List<File> = listFiles { file -> file.name.endsWith(suffix) }.orEmpty().toList()

/** 这台设备上还能选的构建，顺序不变；在这台设备上载入失败过的不再选 */
internal fun usableBuilds(parent: File, builds: List<KaraokeRuntimeBuild>): List<KaraokeRuntimeBuild> =
    builds.filterNot { failureMark(parent, it).exists() }

/**
 * 文件没问题却载入不了，说明这种构建不适合这台设备：在磁盘上记下来，重启后改用下一种
 *
 * 排在最后的没有别的可换，不记，下次启动照样再试
 */
internal fun abandonBuild(parent: File, build: KaraokeRuntimeBuild, builds: List<KaraokeRuntimeBuild>) {
    if (build === builds.last()) return
    synchronized(RuntimeInstallLock) {
        try {
            failureMark(parent, build).writeText("")
            File(parent, build.directoryName).deleteRecursively()
        } catch (error: IOException) {
            // 记不下来就留到下次启动再试一遍
            NPLogger.w("NERI-Karaoke", "cannot remember the failed runtime", error)
        }
    }
}

/** 记号带着校验值：以后发布了修好的构建，会重新试 */
private fun failureMark(parent: File, build: KaraokeRuntimeBuild): File =
    File(parent, "${build.directoryName}-${build.libraries.last().sha256.take(12)}.failed")

/**
 * 按顺序找第一种内容可信的构建
 *
 * 内容和内置哈希不同的目录永远载入不了，留着会挡住后面能用的构建，也会让安装检查以为已经装好，所以当场删掉
 */
internal fun firstTrustedBuild(parent: File, builds: List<KaraokeRuntimeBuild>): KaraokeRuntimeBuild? =
    synchronized(RuntimeInstallLock) {
        usableBuilds(parent, builds).firstOrNull { build ->
            val directory = File(parent, build.directoryName)
            val trusted = runtimeDirectoryIsTrusted(directory, build.libraries)
            if (!trusted && isChanged(directory, build.libraries)) directory.deleteRecursively()
            trusted
        }
    }

/** 确实有文件的内容不对；读不出来可能只是暂时的，不算 */
private fun isChanged(directory: File, libraries: List<KaraokeRuntimeLibrary>): Boolean = libraries.any { library ->
    val file = File(directory, library.fileName)
    try {
        file.isFile && sha256Of(file) != library.sha256
    } catch (_: IOException) {
        false
    }
}

/**
 * 卡拉 OK 文件在应用私有目录里的布局，歌词对齐的模型在另一个根目录下用同样的布局
 *
 *     manifest.json                 最近一次取得的发布清单
 *     models/<校验值>-<文件名>      已校验的模型
 *     runtime/<运行库版本>/<ABI>/   已校验的运行库，加速处理器的按芯片分目录；.failed 是载入失败过的构建
 *     downloads/                    未完成的下载，可以续传
 */
internal class KaraokeAssetStore(
    private val root: File,
    val catalog: KaraokeRuntimeCatalog = KaraokeRuntimeCatalog.device,
    /** 系统更新后，在手机上编译好的网络要重新编译 */
    private val systemBuild: String = Build.FINGERPRINT.orEmpty()
) {
    private val modelsDirectory = File(root, "models")
    private val downloadsDirectory = File(root, "downloads")
    private val cpuRuntimes = File(root, "$RUNTIME_DIRECTORY/${KaraokeRuntimeCatalog.RUNTIME_ID}")
    private val openedAtMs = System.currentTimeMillis()

    val usableBytes: Long get() = (root.takeIf(File::exists) ?: root.parentFile ?: root).usableSpace

    /** 已经装好的那种构建；都没装时是最合适的那种该放的位置 */
    fun runtimeDirectory(abi: String): File {
        val builds = buildsFor(abi)
        return directoryOf(builds.firstOrNull(::isBuildInstalled) ?: builds.first())
    }

    /** 应该下载的运行库，最合适的排在最前 */
    fun runtimeArchives(abi: String, packages: Map<String, KaraokeRemoteFile>): List<KaraokeRemoteFile> =
        catalog.archivesFor(abi, packages, buildsFor(abi))

    private fun buildsFor(abi: String): List<KaraokeRuntimeBuild> = usableBuilds(cpuRuntimes, catalog.buildsFor(abi))

    private fun directoryOf(build: KaraokeRuntimeBuild): File = File(cpuRuntimes, build.directoryName)

    private fun isBuildInstalled(build: KaraokeRuntimeBuild): Boolean = build.libraries.allIn(directoryOf(build))

    fun acceleratorDirectory(runtime: KaraokeAcceleratorRuntime): File =
        File(root, "$RUNTIME_DIRECTORY/${runtime.id}/${runtime.variant}")

    fun modelFile(file: KaraokeRemoteFile): File = File(modelsDirectory, localName(file))

    fun partFile(file: KaraokeRemoteFile): File = File(downloadsDirectory, "${localName(file)}$PART_SUFFIX")

    /** 这个文件还差多少字节没下载；比预期还长的半截文件会被丢弃重来 */
    fun missingBytes(file: KaraokeRemoteFile): Long {
        val partial = partFile(file).length()
        return if (partial > file.sizeBytes) file.sizeBytes else file.sizeBytes - partial
    }

    /** 文件名里带上校验值的前几位：发布页上同名文件换了内容时，旧文件不会被当成新文件使用或续传 */
    private fun localName(file: KaraokeRemoteFile): String = "${file.sha256.take(12)}-${file.name}"

    fun newImportFile(index: Int): File {
        downloadsDirectory.mkdirs()
        // 名字带上这次启动的时间，和启动时正在清理的旧副本不会是同一个文件
        return File(downloadsDirectory, "$IMPORT_PREFIX$openedAtMs-$index.tmp")
    }

    fun readManifest(): String? = readText(MANIFEST_FILE)

    /** 换上新的清单，等着补齐的那份随之作废 */
    fun writeManifest(text: String) {
        writeText(MANIFEST_FILE, text)
        clearPendingManifest()
    }

    /** 导入了一部分的新版本；旧的还能用时先不换，等其余文件补齐 */
    fun readPendingManifest(): String? = readText(PENDING_MANIFEST_FILE)

    fun writePendingManifest(text: String) = writeText(PENDING_MANIFEST_FILE, text)

    fun clearPendingManifest() {
        File(root, PENDING_MANIFEST_FILE).delete()
    }

    private fun readText(name: String): String? = try {
        File(root, name).takeIf(File::isFile)?.readText()
    } catch (_: IOException) {
        null
    }

    private fun writeText(name: String, text: String) {
        root.mkdirs()
        val temporary = File(root, "$name.tmp")
        temporary.writeText(text)
        if (!temporary.renameTo(File(root, name))) throw IOException("cannot store manifest")
    }

    /** 安装时已经校验过内容，这里只看文件是否完整存在 */
    fun isInstalled(file: KaraokeRemoteFile): Boolean {
        val local = modelFile(file)
        return local.isFile && local.length() == file.sizeBytes
    }

    fun isRuntimeInstalled(abi: String): Boolean = buildsFor(abi).any(::isBuildInstalled)

    /** 装好的就是最适合这台设备的那种构建 */
    fun isBestRuntimeInstalled(abi: String): Boolean = buildsFor(abi).firstOrNull()?.let(::isBuildInstalled) == true

    fun isAcceleratorInstalled(runtime: KaraokeAcceleratorRuntime): Boolean =
        runtime.libraries.allIn(acceleratorDirectory(runtime))

    /** [weights] 在这个系统版本上编译好的网络放在哪里；不用在手机上编译的运行库为 null */
    fun networksDirectory(runtime: KaraokeAcceleratorRuntime, weights: KaraokeRemoteFile): File? =
        runtime.setup?.let { File(acceleratorDirectory(runtime), NETWORKS_PREFIX + sha256Of("$systemBuild ${weights.sha256}".toByteArray()).take(16)) }

    fun isCompiled(runtime: KaraokeAcceleratorRuntime, weights: KaraokeRemoteFile): Boolean =
        networksDirectory(runtime, weights)?.let(::hasCompiledNetwork) == true

    /** 编译好的网络占多少空间，包括正在写的 */
    fun networkBytes(runtime: KaraokeAcceleratorRuntime, weights: KaraokeRemoteFile): Long =
        networksDirectory(runtime, weights)?.listFiles().orEmpty().sumOf(File::length)

    /** 删掉编译好的网络，只留下用 [weights] 编译的；离开权重或者系统更新以后它没有用 */
    fun deleteNetworksExcept(runtime: KaraokeAcceleratorRuntime, weights: List<KaraokeRemoteFile>) {
        val current = weights.map { networksDirectory(runtime, it) }
        (networksOf(runtime) - current.toSet()).forEach { it?.deleteRecursively() }
    }

    /** 编译或核对到一半时应用被关掉，会留下预先占好空间的文件；正在编译时不能调用 */
    fun deleteUnfinishedNetworks(runtime: KaraokeAcceleratorRuntime) =
        networksOf(runtime).flatMap { it.filesEndingWith(PART_SUFFIX) }.forEach(File::delete)

    /** 有没有“这台手机算不对”的记录；开了两次头都没有做完的，原生代码也不会再试 */
    fun isRejected(runtime: KaraokeAcceleratorRuntime): Boolean = networksOf(runtime).any { directory ->
        directory.filesEndingWith(REJECTED_SUFFIX).isNotEmpty() || directory.filesEndingWith(TRYING_SUFFIX).any { it.length() >= MAX_UNFINISHED_SETUPS }
    }

    /** 忘掉这个记录，下次重新编译再核对一遍；不用编译的把核对结果记在运行库的目录里 */
    fun forgetRejection(runtime: KaraokeAcceleratorRuntime) {
        networksOf(runtime).forEach { directory -> SETUP_RECORD_SUFFIXES.flatMap(directory::filesEndingWith).forEach(File::delete) }
        acceleratorDirectory(runtime).listFiles { file -> file.name.startsWith(CHECK_PREFIX) }?.forEach(File::delete)
    }

    private fun networksOf(runtime: KaraokeAcceleratorRuntime): List<File> =
        acceleratorDirectory(runtime).listFiles { file -> file.name.startsWith(NETWORKS_PREFIX) }.orEmpty().toList()

    private fun List<KaraokeRuntimeLibrary>.allIn(directory: File): Boolean = all { File(directory, it.fileName).isFile }

    /** 把校验通过的下载文件放到模型目录 */
    fun installModel(verified: File, file: KaraokeRemoteFile) {
        modelsDirectory.mkdirs()
        if (!verified.renameTo(modelFile(file))) throw IOException("cannot move model into place")
    }

    fun installRuntime(archive: File, abi: String): Boolean =
        buildsFor(abi).any { installLibraries(archive, it.libraries, directoryOf(it)) }

    /**
     * 从最合适的构建开始装，拿不到或者内容不对就换下一种
     *
     * 更合适的构建只是更快，不能因为它装不上就什么都用不了；已经有能用的构建时，装不上就接着用原来的
     * @throws KaraokeInstallException 一种都装不上，手机上也没有能用的
     */
    suspend fun installFirstRuntime(
        abi: String,
        packages: Map<String, KaraokeRemoteFile>,
        install: suspend (KaraokeRemoteFile) -> Unit
    ) {
        var failure = KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        for (archive in runtimeArchives(abi, packages)) {
            try {
                return install(archive)
            } catch (error: KaraokeInstallException) {
                // 空间不够时换一个包也装不下
                if (error.failure == KaraokeInstallFailure.STORAGE) throw error
                // 文件在不等于能用，内容坏了的要继续装下一种
                if (firstTrustedBuild(cpuRuntimes, catalog.buildsFor(abi)) != null) return
                failure = error
            }
        }
        throw failure
    }

    /** 装好以后不再需要以前的那一版，连同用它编译的网络一起删掉 */
    fun installAccelerator(archive: File, runtime: KaraokeAcceleratorRuntime): Boolean =
        installLibraries(archive, runtime.libraries, acceleratorDirectory(runtime)).also { installed ->
            if (installed) runtime.previous?.let { File(root, "$RUNTIME_DIRECTORY/${it.id}").deleteRecursively() }
        }

    /**
     * 解开运行库压缩包并校验。只取应用认识的那几个文件，其余内容一概忽略；
     * 任何一个文件与内置哈希不符都不会安装
     */
    private fun installLibraries(archive: File, libraries: List<KaraokeRuntimeLibrary>, target: File): Boolean =
        synchronized(RuntimeInstallLock) { unpackLibraries(archive, libraries, target) }

    private fun unpackLibraries(archive: File, libraries: List<KaraokeRuntimeLibrary>, target: File): Boolean {
        val staging = File(target.parentFile, "${target.name}.tmp")
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("cannot create runtime directory")
        try {
            archive.inputStream().use { extractLibraries(it, libraries, staging) }
            if (!runtimeDirectoryIsTrusted(staging, libraries)) return false
            // 同一版本的运行库内容完全一样，已经装好的就不必替换，更不能先删掉它
            if (runtimeDirectoryIsTrusted(target, libraries)) return true
            // 面向 Android 17 的应用只能载入只读的原生库；只读也能防止安装后被意外改写
            libraries.forEach { File(staging, it.fileName).setReadOnly() }
            target.deleteRecursively()
            if (!staging.renameTo(target)) throw IOException("cannot move runtime into place")
            return true
        } finally {
            staging.deleteRecursively()
        }
    }

    fun deleteModel(file: KaraokeRemoteFile) {
        modelFile(file).delete()
        partFile(file).delete()
    }

    /** 删掉 [files] 以外的模型文件和没下载完的文件 */
    fun keepOnly(files: List<KaraokeRemoteFile>) {
        val kept = files.map(::localName).toSet()
        modelsDirectory.listFiles { file -> file.name !in kept }?.forEach(File::delete)
        downloadsDirectory.listFiles { file -> file.name.removeSuffix(PART_SUFFIX) !in kept }?.forEach(File::delete)
    }

    /**
     * 换上新清单后，删掉 [downloads] 以外没下载完的文件，以及 [accelerators] 以外旧版应用留下的运行库
     *
     * 这个进程只会载入当前这几个版本目录里的库，它们和模型、正在导入的副本都不动
     */
    fun deleteUnreferenced(downloads: List<KaraokeRemoteFile>, accelerators: List<KaraokeAcceleratorRuntime>) {
        val kept = downloads.map { partFile(it).name }.toSet()
        downloadsDirectory.listFiles { file -> file.name.endsWith(PART_SUFFIX) && file.name !in kept }?.forEach(File::delete)
        val current = accelerators.map { it.id }.toSet() + KaraokeRuntimeCatalog.RUNTIME_ID
        File(root, RUNTIME_DIRECTORY).listFiles { file -> file.isDirectory && file.name !in current }
            ?.forEach { it.deleteRecursively() }
    }

    /** 只清理导入时的临时副本，没下载完的文件留着续传 */
    fun clearImports() {
        downloadsDirectory.listFiles { file -> file.name.startsWith(IMPORT_PREFIX) }?.forEach(File::delete)
    }

    /** 上次导入途中应用被结束时留下的副本；启动以后才写的可能正在导入，不碰 */
    fun clearLeftoverImports() {
        val before = openedAtMs - LEFTOVER_IMPORT_AGE_MS
        downloadsDirectory.listFiles { file -> file.name.startsWith(IMPORT_PREFIX) && file.lastModified() < before }
            ?.forEach(File::delete)
    }

    private fun extractLibraries(input: InputStream, libraries: List<KaraokeRuntimeLibrary>, staging: File) {
        val wanted = libraries.map { it.fileName }.toSet()
        // 要找的文件名都是 ASCII；按单字节解码，压缩包里夹着 GBK 文件名时不会抛异常
        ZipInputStream(input.buffered(), Charsets.ISO_8859_1).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.substringAfterLast('/')
                if (entry.isDirectory || name !in wanted) continue
                copyLimited(zip, File(staging, name))
            }
        }
    }

    private fun copyLimited(input: InputStream, target: File) {
        target.outputStream().use { output ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_LIBRARY_BYTES) throw IOException("runtime library too large")
                output.write(buffer, 0, read)
            }
        }
    }
}
