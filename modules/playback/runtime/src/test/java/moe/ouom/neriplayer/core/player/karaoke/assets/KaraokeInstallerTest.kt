package moe.ouom.neriplayer.core.player.karaoke.assets

import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator.GPU
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator.NPU
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class KaraokeInstallerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val files = HashMap<String, ByteArray>()
    private val ranges = ArrayList<String?>()
    private var stallHalfway = false
    private val weights = ByteArray(700_000) { (it * 31).toByte() }
    private val npuRuntime = checkNotNull(KaraokeNpuCatalog.runtime("v81"))
    private val gpuZip = zipOf(GPU_LIBRARY)

    /** 内容由测试给出，可以真的装好；地址不在清单里，和应用内置的那个一样 */
    private val gpuRuntime = KaraokeAcceleratorRuntime(
        accelerator = GPU,
        id = KaraokeGpuCatalog.RUNTIME_ID,
        variant = ABI,
        libraries = listOf(KaraokeRuntimeLibrary(GPU_LIBRARY, sha256(GPU_LIBRARY.toByteArray()))),
        archive = KaraokeRemoteFile("gpu.zip", gpuZip.size.toLong(), sha256(gpuZip))
    )
    private lateinit var root: File
    private lateinit var store: KaraokeAssetStore

    @Before
    fun setUp() {
        root = folder.newFolder("karaoke")
        store = KaraokeAssetStore(root, KaraokeRuntimeCatalog("Features: fp asimd atomics"))
        files["m.pte"] = weights
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = serve(request)
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun `a missing release is reported as not published`() {
        val error = assertThrows(KaraokeInstallException::class.java) { runBlocking { installer().refreshManifest() } }

        assertEquals(KaraokeInstallFailure.NOT_PUBLISHED, error.failure)
    }

    @Test
    fun `the fetched manifest is kept for offline use`() {
        files[KARAOKE_MANIFEST_NAME] = manifestJson().toByteArray()

        val fetched = runBlocking { installer().refreshManifest() }

        assertEquals(fetched, installer().cachedManifest())
    }

    @Test
    fun `model weights are downloaded and verified`() = runBlocking {
        val downloader = KaraokeDownloader(OkHttpClient())
        val remote = remoteModel()
        val part = store.partFile(remote)
        val progress = ArrayList<Long>()

        downloader.download(url("m.pte"), remote, part, progress::add)

        assertArrayEquals(weights, part.readBytes())
        assertEquals(weights.size.toLong(), progress.last())
        assertEquals(progress.sorted(), progress)
    }

    @Test
    fun `an interrupted download continues where it stopped`() = runBlocking {
        val remote = remoteModel()
        val part = store.partFile(remote)
        part.parentFile?.mkdirs()
        part.writeBytes(weights.copyOf(300_000))

        KaraokeDownloader(OkHttpClient()).download(url("m.pte"), remote, part) {}

        assertEquals(listOf<String?>("bytes=300000-"), ranges)
        assertArrayEquals(weights, part.readBytes())
    }

    @Test
    fun `tampered weights are rejected and removed`() {
        files["m.pte"] = weights.copyOf().also { it[5] = (it[5] + 1).toByte() }
        val remote = remoteModel()
        val part = store.partFile(remote)

        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking { KaraokeDownloader(OkHttpClient()).download(url("m.pte"), remote, part) {} }
        }

        assertEquals(KaraokeInstallFailure.CORRUPTED, error.failure)
        assertFalse(part.exists())
    }

    @Test
    fun `cancelling keeps the partial file for the next attempt`() = runBlocking {
        val remote = remoteModel()
        val part = store.partFile(remote)
        val started = CountDownLatch(1)
        val job = CoroutineScope(Dispatchers.IO).launch {
            KaraokeDownloader(OkHttpClient()).download(url("m.pte"), remote, part) {
                if (it in 1 until remote.sizeBytes) {
                    started.countDown()
                    Thread.sleep(50)
                }
            }
        }
        assertTrue(started.await(10, TimeUnit.SECONDS))

        job.cancelAndJoin()

        assertTrue(part.length() > 0L)
        KaraokeDownloader(OkHttpClient()).download(url("m.pte"), remote, part) {}
        assertArrayEquals(weights, part.readBytes())
    }

    @Test
    fun `cancelling stops at once when the connection has stalled`() = runBlocking {
        stallHalfway = true
        val remote = remoteModel()
        val part = store.partFile(remote)
        val started = CountDownLatch(1)
        val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
        val job = CoroutineScope(Dispatchers.IO).launch {
            KaraokeDownloader(client).download(url("m.pte"), remote, part) { if (it > 0L) started.countDown() }
        }
        assertTrue(started.await(10, TimeUnit.SECONDS))

        job.cancel()
        val stopped = withTimeoutOrNull(10_000) { job.join() }

        client.dispatcher.cancelAll()
        assertNotNull("the download kept waiting for the network", stopped)
    }

    @Test
    fun `a runtime whose libraries do not match the built in hashes is never installed`() {
        files["rt.zip"] = zipOf("libexecutorch.so", "libfbjni.so", "libc++_shared.so")
        files[KARAOKE_MANIFEST_NAME] = manifestJson().toByteArray()
        val stages = ArrayList<KaraokeDownloadStage>()

        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking {
                val manifest = installer().refreshManifest()
                installer().install(manifest, manifest.models.single()) { stage, _, _ -> stages += stage }
            }
        }

        assertEquals(KaraokeInstallFailure.CORRUPTED, error.failure)
        assertEquals(setOf(KaraokeDownloadStage.RUNTIME), stages.toSet())
        assertFalse(store.runtimeDirectory(ABI).exists())
        assertFalse(store.isRuntimeInstalled(ABI))
    }

    @Test
    fun `a manually chosen manifest and model are matched by hash regardless of order or name`() = runBlocking {
        val summary = installer().importFiles(
            listOf(KaraokeImportSource { weights.inputStream() }, KaraokeImportSource { manifestJson().byteInputStream() })
        )

        assertTrue(summary.manifest)
        assertEquals(1, summary.models)
        val manifest = checkNotNull(installer().cachedManifest())
        assertTrue(store.isInstalled(manifest.models.single().file))
        assertEquals(files.getValue("rt.zip.size").size.toLong(), installer().pendingBytes(manifest, manifest.models.single()))
        assertTrue(File(root, "downloads").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `a zip with file names in a legacy Chinese encoding is read instead of crashing the import`() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes, charset("GBK")).use { zip ->
            zip.putNextEntry(ZipEntry("模型说明.txt"))
            zip.closeEntry()
        }

        val failure = runCatching {
            runBlocking { installer().importFiles(listOf(KaraokeImportSource { bytes.toByteArray().inputStream() })) }
        }.exceptionOrNull()

        assertTrue("$failure", failure == null || failure is KaraokeInstallException)
    }

    @Test
    fun `refreshing to a replacement that is not downloaded yet keeps the installed model`() = runBlocking {
        installer().importFiles(
            listOf(KaraokeImportSource { manifestJson().byteInputStream() }, KaraokeImportSource { weights.inputStream() })
        )
        files[KARAOKE_MANIFEST_NAME] = manifestJson().replace(hash(weights), "cd".repeat(32)).toByteArray()

        installer().refreshManifest()

        val stored = checkNotNull(installer().cachedManifest())
        assertEquals(listOf(false, true), stored.models.map { store.isInstalled(it.file) })
        assertArrayEquals(weights, store.modelFile(stored.models.last().file).readBytes())
    }

    @Test
    fun `upgrading an arm64 device without LSE keeps the model and fetches only the compatible runtime`() {
        runBlocking {
            installer().importFiles(
                listOf(KaraokeImportSource { manifestJson().byteInputStream() }, KaraokeImportSource { weights.inputStream() })
            )
        }
        val manifest = checkNotNull(installer().cachedManifest())
        val model = manifest.models.single()
        val oldRuntime = store.runtimeDirectory(ABI).apply { mkdirs() }
        checkNotNull(store.catalog.librariesFor(ABI)).forEach { File(oldRuntime, it.fileName).writeText("old") }
        assertTrue(installer().isInstalled(model))

        store = KaraokeAssetStore(root, KaraokeRuntimeCatalog("Features: fp asimd"))
        val compatible = KaraokeRuntimeCatalog.baselineArchive
        assertFalse(installer().isInstalled(model))
        assertEquals(compatible.sizeBytes, installer().pendingBytes(manifest, model))
        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking { installer().install(manifest, model) { _, _, _ -> } }
        }

        assertEquals(KaraokeInstallFailure.NOT_PUBLISHED, error.failure)
        assertEquals("/release/${compatible.name}", server.takeRequest().url.encodedPath)
        assertEquals(1, server.requestCount)
        assertArrayEquals(weights, store.modelFile(model.file).readBytes())
        assertFalse(store.isRuntimeInstalled(ABI))
    }

    @Test
    fun `an accelerated runtime comes along with the next model download`() {
        store = KaraokeAssetStore(root, TwoBuildRuntime.catalog)
        val (manifest, model) = twoBuildRelease()
        val oldRuntime = checkNotNull(store.runtimeDirectory(ABI).parentFile).let { parent ->
            TwoBuildRuntime.place(parent, ABI, "plain")
            File(parent, ABI)
        }
        val accelerated = TwoBuildRuntime.fastArchive
        assertEquals(accelerated.sizeBytes + weights.size, installer().pendingBytes(manifest, model))
        // 加速包拿不到时，原来的运行库还能用，模型照样装上
        runBlocking { installer().install(manifest, model) { _, _, _ -> } }
        assertEquals("/release/${accelerated.name}", server.takeRequest().url.encodedPath)
        assertEquals("/release/m.pte", server.takeRequest().url.encodedPath)
        assertEquals(2, server.requestCount)

        // 模型已经在手机上时，不催着换运行库
        assertTrue(installer().isInstalled(model))
        assertEquals(0L, installer().pendingBytes(manifest, model))
        assertEquals(oldRuntime, checkNotNull(installer().specOf(model)).runtimeDirectory)
    }

    @Test
    fun `a damaged accelerated package is replaced by the standard one`() = runBlocking {
        store = KaraokeAssetStore(root, TwoBuildRuntime.catalog)
        val (manifest, model) = twoBuildRelease()
        files["fast.zip"] = ByteArray(TwoBuildRuntime.fastZip.size)

        installer().install(manifest, model) { _, _, _ -> }

        assertTrue(installer().isInstalled(model))
        assertFalse(store.isBestRuntimeInstalled(ABI))
        assertEquals("plain", File(store.runtimeDirectory(ABI), "libexecutorch.so").readText())
        assertEquals(emptyList<File>(), File(root, "downloads").listFiles().orEmpty().toList())

        // 发布页恢复之后，装新模型时会再换成加速的那种
        files["fast.zip"] = TwoBuildRuntime.fastZip
        store.deleteModel(model.file)
        installer().install(manifest, model) { _, _, _ -> }
        assertTrue(store.isBestRuntimeInstalled(ABI))
    }

    @Test
    fun `an installed but damaged standard runtime is replaced when the accelerated one cannot be fetched`() = runBlocking {
        store = KaraokeAssetStore(root, TwoBuildRuntime.catalog)
        val (manifest, model) = twoBuildRelease()
        TwoBuildRuntime.place(checkNotNull(store.runtimeDirectory(ABI).parentFile), ABI, "damaged")

        installer().install(manifest, model) { _, _, _ -> }

        assertEquals(listOf("fast.zip", "plain.zip", "m.pte"), List(server.requestCount) { server.takeRequest().url.pathSegments.last() })
        assertEquals("plain", File(store.runtimeDirectory(ABI), "libexecutorch.so").readText())
    }

    @Test
    fun `after a failed load only the standard runtime is downloaded`() = runBlocking {
        store = KaraokeAssetStore(root, TwoBuildRuntime.catalog)
        val (manifest, model) = twoBuildRelease()
        files["fast.zip"] = TwoBuildRuntime.fastZip
        installer().install(manifest, model) { _, _, _ -> }
        val builds = TwoBuildRuntime.catalog.buildsFor(ABI)
        abandonBuild(checkNotNull(store.runtimeDirectory(ABI).parentFile), builds.first(), builds)

        assertFalse(installer().isInstalled(model))
        assertEquals(TwoBuildRuntime.plainArchive.sizeBytes, installer().pendingBytes(manifest, model))
        installer().install(manifest, model) { _, _, _ -> }

        assertEquals(listOf("fast.zip", "m.pte", "plain.zip"), List(server.requestCount) { server.takeRequest().url.pathSegments.last() })
        assertTrue(installer().isInstalled(model))
        assertEquals("plain", File(store.runtimeDirectory(ABI), "libexecutorch.so").readText())
    }

    @Test
    fun `without any package that can be fetched the model is not downloaded either`() {
        store = KaraokeAssetStore(root, TwoBuildRuntime.catalog)
        val (manifest, model) = twoBuildRelease()
        files -= "plain.zip"

        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking { installer().install(manifest, model) { _, _, _ -> } }
        }

        assertEquals(KaraokeInstallFailure.NOT_PUBLISHED, error.failure)
        assertEquals(listOf("fast.zip", "plain.zip"), List(server.requestCount) { server.takeRequest().url.pathSegments.last() })
    }

    @Test
    fun `a full disk is reported at once instead of trying another package`() {
        val tried = ArrayList<String>()
        store = KaraokeAssetStore(root, TwoBuildRuntime.catalog)

        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking {
                store.installFirstRuntime(ABI, TwoBuildRuntime.packages) {
                    tried += it.name
                    throw KaraokeInstallException(KaraokeInstallFailure.STORAGE)
                }
            }
        }

        assertEquals(KaraokeInstallFailure.STORAGE, error.failure)
        assertEquals(listOf("fast.zip"), tried)
    }

    /** 加速包不在发布页上，标准包和模型都在 */
    private fun twoBuildRelease(): Pair<KaraokeManifest, KaraokeManifestModel> {
        files["plain.zip"] = TwoBuildRuntime.plainZip
        val published = parseKaraokeManifest(manifestJson(), KaraokeRuntimeCatalog.RUNTIME_ID) as KaraokeManifestResult.Usable
        val manifest = published.manifest.copy(runtimePackages = TwoBuildRuntime.packages)
        return manifest to manifest.models.single()
    }

    @Test
    fun `a partly downloaded file counts only for what is missing`() {
        files[KARAOKE_MANIFEST_NAME] = manifestJson().toByteArray()
        val manifest = runBlocking { installer().refreshManifest() }
        val model = manifest.models.single()
        val runtimeBytes = files.getValue("rt.zip").size.toLong()
        val part = store.partFile(model.file).apply { parentFile?.mkdirs() }

        part.writeBytes(weights.copyOf(300_000))
        assertEquals(runtimeBytes + weights.size - 300_000, installer().pendingBytes(manifest, model))

        // 比预期还长的半截文件会从头下载
        part.writeBytes(ByteArray(weights.size + 1))
        assertEquals(runtimeBytes + weights.size, installer().pendingBytes(manifest, model))
    }

    @Test
    fun `a new manifest removes downloads nobody can finish and runtimes of other versions`() = runBlocking {
        store = KaraokeAssetStore(root, KaraokeRuntimeCatalog("Features: fp asimd"))
        files[KARAOKE_MANIFEST_NAME] = manifestJson().toByteArray()
        val published = installer().refreshManifest()
        // 兼容包的地址写在应用里，清单没有提到它，但没下载完时还要续传
        val wanted = listOf(published.models.single().file, KaraokeRuntimeCatalog.baselineArchive)
        val replaced = KaraokeRemoteFile("m.pte", 700_000L, "ef".repeat(32))
        val importing = store.newImportFile(0).apply { writeText("copy") }
        (wanted + replaced).forEach { store.partFile(it).writeText("partial") }
        val loaded = listOf(store.runtimeDirectory(ABI), store.acceleratorDirectory(npuRuntime))
        val outdated = File(root, "runtime/nvs-npu-2/v81")
        (loaded + outdated).forEach { it.mkdirs() }

        installer().refreshManifest()

        assertTrue(wanted.all { store.partFile(it).isFile })
        assertFalse(store.partFile(replaced).exists())
        assertTrue(importing.isFile)
        assertTrue(loaded.all { it.isDirectory })
        assertFalse(checkNotNull(outdated.parentFile).exists())
    }

    @Test
    fun `an installed model does not keep the half finished download it no longer needs`() = runBlocking {
        val part = store.partFile(remoteModel()).apply { parentFile?.mkdirs() }
        part.writeBytes(weights.copyOf(300_000))

        installer().importFiles(
            listOf(KaraokeImportSource { manifestJson().byteInputStream() }, KaraokeImportSource { weights.inputStream() })
        )

        assertTrue(store.isInstalled(remoteModel()))
        assertFalse(part.exists())
    }

    @Test
    fun `an import that cannot store the model leaves the previous manifest in place`() {
        val model = (parseKaraokeManifest(manifestJson(), KaraokeRuntimeCatalog.RUNTIME_ID) as KaraokeManifestResult.Usable)
            .manifest.models.single()
        // 目标位置被一个非空目录占住，模型放不进去
        File(store.modelFile(model.file), "occupied").mkdirs()

        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking {
                installer().importFiles(
                    listOf(KaraokeImportSource { manifestJson().byteInputStream() }, KaraokeImportSource { weights.inputStream() })
                )
            }
        }

        assertEquals(KaraokeInstallFailure.STORAGE, error.failure)
        assertNull(installer().cachedManifest())
    }

    @Test
    fun `unrelated files are refused`() {
        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking { installer().importFiles(listOf(KaraokeImportSource { "hello".byteInputStream() })) }
        }

        assertEquals(KaraokeInstallFailure.UNRECOGNIZED_FILE, error.failure)
    }

    @Test
    fun `npu files with the wrong contents are not installed and the cpu version stays`() = runBlocking {
        importNpuWeights()
        val manifest = checkNotNull(installer().cachedManifest())
        val model = manifest.models.single()

        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking { installer().installFor(NPU, manifest, model) { _, _, _ -> } }
        }

        assertEquals(KaraokeInstallFailure.CORRUPTED, error.failure)
        assertTrue(installer().offers(NPU, model))
        assertFalse(installer().isInstalled(NPU, model))
        // 权重已经导入，只差运行库
        assertEquals(files.getValue("npu.zip").size.toLong(), installer().pendingBytes(NPU, manifest, model))
        assertNull(installer().specOf(model)?.accelerated)
        installer().delete(manifest, model)
        assertFalse(store.isInstalled(checkNotNull(model.npu).file))
    }

    @Test
    fun `imported npu weights stay known while the npu runtime is still missing`() = runBlocking {
        importNpuWeights()
        files[KARAOKE_MANIFEST_NAME] = manifestJson().toByteArray()

        installer().refreshManifest()

        assertNotNull(checkNotNull(installer().cachedManifest()).models.single().npu)
    }

    @Test
    fun `npu weights shared by two tiers work in both and go only when neither has a version of its own`() = runBlocking {
        val gguf = ByteArray(9_000) { (it * 7).toByte() }
        val heavy = ByteArray(800) { (it * 3).toByte() }
        val npu = """"npu":{${fileEntry("npu.gguf", gguf)},"memoryMb":470}"""
        val json = manifestJson().replace("\"}]}", "\",$npu},{\"id\":\"p\",\"tier\":\"ultra\",${fileEntry("p.pte", heavy)},$npu}]}")
        stubNpuRuntime()
        installer().importFiles(listOf(json.toByteArray(), weights, heavy, gguf).map { KaraokeImportSource { it.inputStream() } })
        val manifest = checkNotNull(installer().cachedManifest())
        val (light, ultra) = manifest.models
        val shared = checkNotNull(light.npu).file
        assertTrue(installer().isInstalled(NPU, light))
        assertTrue(installer().isInstalled(NPU, ultra))

        // 另一个档位装了自己的 CPU 版，它的 NPU 版也要照样能用
        installer().delete(manifest, light)
        assertFalse(store.isInstalled(light.file))
        assertTrue(store.isInstalled(ultra.file))
        assertTrue(installer().isInstalled(NPU, ultra))

        installer().delete(manifest, ultra)
        assertFalse(store.isInstalled(ultra.file))
        assertFalse(store.isInstalled(shared))

        // 两个档位都只靠这一份时，删哪个都能删掉
        installer().importFiles(listOf(KaraokeImportSource { gguf.inputStream() }))
        assertTrue(store.isInstalled(shared))
        installer().delete(manifest, ultra)
        assertFalse(store.isInstalled(shared))
    }

    @Test
    fun `a replacement with only its npu files keeps the old cpu version as a fallback`() = runBlocking {
        importNpuWeights()
        installer().importFiles(listOf(KaraokeImportSource { weights.inputStream() }))
        stubNpuRuntime()
        store.catalog.librariesFor(ABI).orEmpty().forEach {
            File(store.runtimeDirectory(ABI), it.fileName).apply { parentFile?.mkdirs() }.writeText("stub")
        }
        val newerCpu = ByteArray(600) { (it * 11).toByte() }
        val newerNpu = ByteArray(9_500) { (it * 5).toByte() }
        files["m2.pte"] = newerCpu
        files["npu2.gguf"] = newerNpu
        files[KARAOKE_MANIFEST_NAME] = npuManifest("npu2.gguf", newerNpu).replace("\"id\":\"m\"", "\"id\":\"m2\"")
            .replace(fileEntry("m.pte", weights), fileEntry("m2.pte", newerCpu)).toByteArray()
        val manifest = installer().refreshManifest()
        val (latest, old) = manifest.models

        installer().installFor(NPU, manifest, latest) { _, _, _ -> }
        assertTrue(installer().isInstalled(NPU, latest))
        assertTrue(installer().isInstalled(old))
        assertFalse(installer().isInstalled(NPU, old))
        assertEquals(weights.size + 9_500L, installer().installedFiles(manifest, latest).tierBytes[latest.tier])

        installer().install(manifest, latest) { _, _, _ -> }
        assertFalse(installer().isInstalled(old))
        assertEquals(600L + 9_500L, installer().installedFiles(manifest, latest).tierBytes[latest.tier])
    }

    @Test
    fun `old npu weights keep running until the ones a release replaces them with are installed`() = runBlocking {
        importNpuWeights()
        stubNpuRuntime()
        val old = checkNotNull(checkNotNull(installer().cachedManifest()).models.single().npu).file
        val newer = ByteArray(9_500) { (it * 5).toByte() }
        files["npu2.gguf"] = newer
        files[KARAOKE_MANIFEST_NAME] = npuManifest("npu2.gguf", newer).toByteArray()

        val manifest = installer().refreshManifest()
        val model = manifest.models.single()
        assertTrue(installer().isInstalled(NPU, model))
        assertEquals(store.modelFile(old), installer().specOf(model, NPU)?.accelerated?.file)
        assertEquals(newer.size.toLong(), installer().pendingBytes(NPU, manifest, model))
        assertEquals(old.sizeBytes, installer().installedFiles(manifest, model).tierBytes[model.tier])

        installer().installFor(NPU, manifest, model) { _, _, _ -> }

        assertEquals(store.modelFile(checkNotNull(model.npu).file), installer().specOf(model, NPU)?.accelerated?.file)
        assertFalse(store.isInstalled(old))
        assertEquals(0L, installer().pendingBytes(NPU, manifest, model))
    }

    @Test
    fun `an old model with only its npu files stays until the one that replaces it is installed`() = runBlocking {
        importNpuWeights()
        stubNpuRuntime()
        val old = checkNotNull(checkNotNull(installer().cachedManifest()).models.single().npu).file
        val newer = ByteArray(9_500) { (it * 5).toByte() }
        files["npu2.gguf"] = newer
        files[KARAOKE_MANIFEST_NAME] = npuManifest("npu2.gguf", newer)
            .replace("\"id\":\"m\"", "\"id\":\"m2\"").replace(hash(weights), "cd".repeat(32)).toByteArray()

        val manifest = installer().refreshManifest()
        val (latest, kept) = manifest.models
        assertEquals("m2", latest.id)
        assertFalse(installer().isInstalled(NPU, latest))
        assertTrue(installer().isInstalled(NPU, kept))

        installer().installFor(NPU, manifest, latest) { _, _, _ -> }

        assertTrue(installer().isInstalled(NPU, latest))
        assertFalse(store.isInstalled(old))
        assertFalse(store.isInstalled(latest.file))
    }

    @Test
    fun `npu weights a new version still uses are not deleted with the old one`() = runBlocking {
        importNpuWeights()
        stubNpuRuntime()
        val shared = checkNotNull(checkNotNull(installer().cachedManifest()).models.single().npu).file
        files["m2.pte"] = ByteArray(600) { (it * 11).toByte() }
        val entry = fileEntry("m2.pte", files.getValue("m2.pte"))
        files[KARAOKE_MANIFEST_NAME] = npuManifest("npu.gguf", files.getValue("npu.gguf"))
            .replace("\"id\":\"m\"", "\"id\":\"m2\"").replace(fileEntry("m.pte", weights), entry).toByteArray()

        // 新版沿用同一份 NPU 权重，旧的那条不用留
        val manifest = installer().refreshManifest()
        assertEquals(listOf("m2"), manifest.models.map { it.id })
        installer().installFor(NPU, manifest, manifest.models.single()) { _, _, _ -> }

        assertTrue(store.isInstalled(shared))
    }

    @Test
    fun `the npu version can only be installed when the release has a runtime for the chip`() = runBlocking {
        importNpuWeights()
        val manifest = checkNotNull(installer().cachedManifest())
        val model = manifest.models.single()

        assertTrue(installer().canInstall(NPU, manifest, model))
        assertFalse(installer().canInstall(NPU, manifest.copy(npuPackages = emptyMap()), model))
        assertFalse(installer().canInstall(NPU, manifest, model.copy(npu = null)))
        stubNpuRuntime()
        assertTrue(installer().canInstall(NPU, manifest.copy(npuPackages = emptyMap()), model))
    }

    @Test
    fun `the gpu runs the weights of the npu version and only adds its own runtime`() = runBlocking {
        importNpuWeights()
        files["gpu.zip"] = gpuZip
        val manifest = checkNotNull(installer().cachedManifest())
        val model = manifest.models.single()
        // 清单没有提到 GPU 的运行库，应用自己知道地址
        assertTrue(installer().canInstall(GPU, manifest, model))
        assertFalse(installer().canInstall(GPU, manifest, model.copy(npu = null)))
        assertEquals(gpuZip.size.toLong(), installer().pendingBytes(GPU, manifest, model))

        installer().installFor(GPU, manifest, model) { _, _, _ -> }

        assertTrue(installer().isInstalled(GPU, model))
        assertFalse(installer().isInstalled(NPU, model))
        val installed = installer().installedFiles(manifest, model).accelerators
        assertEquals(setOf(model.id), installed[GPU]?.installedIds)
        assertEquals(0L, installed[GPU]?.pendingBytes)
        assertEquals(emptySet<String>(), installed[NPU]?.installedIds)
        val spec = checkNotNull(installer().specOf(model, GPU)?.accelerated)
        assertEquals(GPU, spec.runtime.accelerator)
        assertEquals(store.modelFile(checkNotNull(model.npu).file), spec.file)
        assertEquals("gpu", File(spec.directory, GPU_LIBRARY).readText().substring(6, 9))
    }

    @Test
    fun `a runtime from before the standard model could use it keeps running the ultra model until the new one is installed`() = runBlocking {
        importNpuWeights()
        files["gpu.zip"] = gpuZip
        val old = KaraokeAcceleratorRuntime(GPU, "gpu-old", ABI, listOf(KaraokeRuntimeLibrary("old.so", "ab".repeat(32))), firstGeneration = true)
        val current = KaraokeAcceleratorRuntime(GPU, KaraokeGpuCatalog.RUNTIME_ID, ABI, gpuRuntime.libraries, gpuRuntime.archive, previous = old)
        val installer = installer(listOf(current))
        val oldLibrary = File(store.acceleratorDirectory(old), "old.so").apply { parentFile?.mkdirs() }
        oldLibrary.writeText("old")
        files[KARAOKE_MANIFEST_NAME] = npuManifest("npu.gguf", files.getValue("npu.gguf")).toByteArray()
        val manifest = installer.refreshManifest()
        val standard = manifest.models.single()
        val ultra = standard.copy(id = "u", tier = KaraokeModelTier.ULTRA)

        // 换上新清单后旧的还在，极致档照常用，也不催着下载
        assertTrue(oldLibrary.isFile)
        assertTrue(installer.isInstalled(GPU, ultra))
        assertEquals(0L, installer.pendingBytes(GPU, manifest, ultra))
        assertEquals("gpu-old", installer.specOf(ultra, GPU)?.accelerated?.runtime?.id)
        // 标准档要新的
        assertFalse(installer.isInstalled(GPU, standard))
        assertEquals(gpuZip.size.toLong(), installer.pendingBytes(GPU, manifest, standard))

        installer.installFor(GPU, manifest, standard) { _, _, _ -> }

        for (model in listOf(standard, ultra)) assertEquals(current, installer.specOf(model, GPU)?.accelerated?.runtime)
        assertFalse(oldLibrary.exists())
    }

    @Test
    fun `new weights bring the new runtime along even where the old one still works`() = runBlocking {
        importNpuWeights()
        val old = KaraokeAcceleratorRuntime(GPU, "gpu-old", ABI, listOf(KaraokeRuntimeLibrary("old.so", "ab".repeat(32))), firstGeneration = true)
        val current = KaraokeAcceleratorRuntime(GPU, KaraokeGpuCatalog.RUNTIME_ID, ABI, gpuRuntime.libraries, gpuRuntime.archive, previous = old)
        File(store.acceleratorDirectory(old), "old.so").apply { parentFile?.mkdirs() }.writeText("old")
        val manifest = checkNotNull(installer().cachedManifest())
        val newer = KaraokeNpuWeights(KaraokeRemoteFile("newer.gguf", 5_000L, "cd".repeat(32)))
        val ultra = manifest.models.single().copy(tier = KaraokeModelTier.ULTRA, npu = newer)

        assertEquals(gpuZip.size + 5_000L, installer(listOf(current)).pendingBytes(GPU, manifest, ultra))
    }

    @Test
    fun `deleted weights can be downloaded again for an older runtime while the release page lists no new one`() = runBlocking {
        importNpuWeights()
        val old = KaraokeAcceleratorRuntime(NPU, "npu-old", "v81", listOf(KaraokeRuntimeLibrary("old.so", "ab".repeat(32))), firstGeneration = true)
        val installer = installer(listOf(KaraokeAcceleratorRuntime(NPU, KaraokeNpuCatalog.RUNTIME_ID, "v81", npuRuntime.libraries, previous = old)))
        File(store.acceleratorDirectory(old), "old.so").apply { parentFile?.mkdirs() }.writeText("old")
        // 刷新失败时用的是上一版应用存下的清单，里面的 NPU 运行库不是现在要的，读出来是空的
        val manifest = checkNotNull(installer.cachedManifest()).copy(npuPackages = emptyMap())
        val standard = manifest.models.single()
        val ultra = standard.copy(id = "u", tier = KaraokeModelTier.ULTRA)
        val weights = checkNotNull(ultra.npu).file
        store.deleteModel(weights)

        assertFalse(installer.canInstall(NPU, manifest, standard))
        assertTrue(installer.canInstall(NPU, manifest, ultra))
        assertEquals(weights.sizeBytes, installer.pendingBytes(NPU, manifest, ultra))

        installer.installFor(NPU, manifest, ultra) { _, _, _ -> }

        assertEquals("npu-old", installer.specOf(ultra, NPU)?.accelerated?.runtime?.id)
        assertTrue(installer.isInstalled(NPU, ultra))
    }

    @Test
    fun `a gpu runtime imported by hand replaces its half finished download`() = runBlocking {
        importNpuWeights()
        files[KARAOKE_MANIFEST_NAME] = npuManifest("npu.gguf", files.getValue("npu.gguf")).toByteArray()
        val part = store.partFile(checkNotNull(gpuRuntime.archive)).apply { parentFile?.mkdirs() }
        part.writeBytes(gpuZip.copyOf(20))

        val manifest = installer().refreshManifest()
        assertEquals(gpuZip.size - 20L, installer().pendingBytes(GPU, manifest, manifest.models.single()))

        assertTrue(installer().importFiles(listOf(KaraokeImportSource { gpuZip.inputStream() })).runtime)
        assertTrue(installer().isInstalled(GPU, manifest.models.single()))
        installer().refreshManifest()
        assertTrue(store.isAcceleratorInstalled(gpuRuntime))
        assertFalse(part.exists())
    }

    @Test
    fun `networks compiled on the phone count as part of the model and go with its weights`() = runBlocking {
        importNpuWeights()
        files["gpu.zip"] = gpuZip
        val runtime = KaraokeAcceleratorRuntime(
            NPU, KaraokeDimensityCatalog.RUNTIME_ID, ABI, gpuRuntime.libraries, gpuRuntime.archive,
            automatic = false, setup = KaraokeAcceleratorSetup(storageRatio = 1f, memoryRatio = 1f, baseMemoryMb = 900)
        )
        val installer = installer(listOf(runtime))
        val manifest = checkNotNull(installer.cachedManifest())
        val model = manifest.models.single()
        installer.installFor(NPU, manifest, model) { _, _, _ -> }
        val before = installer.installedFiles(manifest, model).tierBytes.getValue(model.tier)
        val spec = checkNotNull(installer.specOf(model, NPU)?.accelerated)
        assertEquals(900, spec.setupMemoryMb)

        val compiled = File(checkNotNull(spec.networks).apply { mkdirs() }, "a.bin").apply { writeBytes(ByteArray(300)) }
        assertEquals(0, spec.setupMemoryMb)
        assertFalse(spec.needsSetup)
        assertEquals(before + 300, installer.installedFiles(manifest, model).tierBytes.getValue(model.tier))
        // 换清单时不能把它当成旧版本清掉
        store.deleteUnreferenced(emptyList(), listOf(runtime))
        assertTrue(compiled.exists())

        // 系统更新以后要重新编译，旧的不再占地方
        val weights = checkNotNull(model.npu).file
        val updated = KaraokeAssetStore(root, store.catalog, systemBuild = "newer")
        assertTrue(store.isCompiled(runtime, weights))
        assertFalse(updated.isCompiled(runtime, weights))
        val outdated = File(checkNotNull(updated.networksDirectory(runtime, weights)).apply { mkdirs() }, "a.bin").apply { writeText("network") }
        installer.deleteUnusedNetworks(manifest)
        assertTrue(compiled.exists())
        assertFalse(outdated.exists())

        val attempts = File(compiled.parentFile, "a.trying").apply { writeText("x") }
        assertFalse(installer.isRejected(NPU))
        attempts.writeText("xx")
        assertTrue(installer.isRejected(NPU))
        // 不用编译的运行库把“算不对”记在自己的目录里，重试时也要忘掉
        val check = File(store.acceleratorDirectory(runtime), "checked-1-abc").apply { writeText("x") }
        installer.forgetRejection(NPU)
        assertFalse(installer.isRejected(NPU))
        assertFalse(check.exists())

        installer.delete(manifest, model)
        assertFalse(compiled.exists())
        assertTrue(store.isAcceleratorInstalled(runtime))
    }

    @Test
    fun `room for the network compiled on the phone is asked for before the download`() {
        val runtime = KaraokeAcceleratorRuntime(
            NPU, KaraokeDimensityCatalog.RUNTIME_ID, ABI, gpuRuntime.libraries, gpuRuntime.archive,
            automatic = false, setup = KaraokeAcceleratorSetup(storageRatio = 1e14f, memoryRatio = 1f, baseMemoryMb = 900)
        )
        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking {
                importNpuWeights()
                val manifest = checkNotNull(installer(listOf(runtime)).cachedManifest())
                installer(listOf(runtime)).installFor(NPU, manifest, manifest.models.single()) { _, _, _ -> }
            }
        }
        assertEquals(KaraokeInstallFailure.STORAGE, error.failure)
        assertFalse(store.isAcceleratorInstalled(runtime))
    }

    private fun stubNpuRuntime() = npuRuntime.libraries.forEach {
        File(store.acceleratorDirectory(npuRuntime), it.fileName).apply { parentFile?.mkdirs() }.writeText("stub")
    }

    /** 导入带 NPU 版的清单和 NPU 权重，运行库的校验值和应用内置的对不上，装不上 */
    private suspend fun importNpuWeights() {
        val gguf = ByteArray(9_000) { (it * 7).toByte() }
        files["npu.zip"] = zipOf("libnvsnpu.so", "libggml-htp-v81.so")
        files["npu.gguf"] = gguf
        val json = npuManifest("npu.gguf", gguf)
        installer().importFiles(listOf(KaraokeImportSource { json.byteInputStream() }, KaraokeImportSource { gguf.inputStream() }))
    }

    private fun npuManifest(name: String, gguf: ByteArray): String {
        val weightsEntry = fileEntry(name, gguf) + ""","memoryMb":470}"""
        return manifestJson().dropLast(3) + ""","npu":{$weightsEntry}],"npuRuntime":{"id":"${KaraokeNpuCatalog.RUNTIME_ID}",""" +
            """"packages":{"v81":{${fileEntry("npu.zip", files.getValue("npu.zip"))}}}}}"""
    }

    private fun fileEntry(name: String, bytes: ByteArray) = """"file":"$name","size":${bytes.size},"sha256":"${hash(bytes)}""""

    private fun installer(runtimes: List<KaraokeAcceleratorRuntime> = listOf(npuRuntime, gpuRuntime)) =
        KaraokeInstaller(store, KaraokeDownloader(OkHttpClient()), ABI, runtimes, url(""))

    private fun url(name: String) = server.url("/release/$name").toString()

    private fun remoteModel() = KaraokeRemoteFile("m.pte", weights.size.toLong(), hash(weights))

    private fun hash(bytes: ByteArray): String =
        sha256Of(folder.newFile().apply { writeBytes(bytes) })

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun manifestJson(): String {
        val runtime = files["rt.zip"] ?: ByteArray(1_234).also { files["rt.zip"] = it }
        files["rt.zip.size"] = runtime
        return """{"schema":1,"runtime":{"id":"${KaraokeRuntimeCatalog.RUNTIME_ID}","packages":{"$ABI":""" +
            """{"file":"rt.zip","size":${runtime.size},"sha256":"${hash(runtime)}"}}},"models":[{"id":"m","tier":"standard",""" +
            """"file":"m.pte","size":${weights.size},"sha256":"${hash(weights)}"}]}"""
    }

    private fun zipOf(vararg names: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            names.forEach {
                zip.putNextEntry(ZipEntry(it))
                zip.write(it.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun serve(request: RecordedRequest): MockResponse {
        val body = files[request.url.pathSegments.last()] ?: return MockResponse(code = 404)
        val range = request.headers["Range"]
        ranges += range
        val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        return MockResponse.Builder()
            .code(if (range == null) 200 else 206)
            .body(Buffer().write(body, from, body.size - from))
            .apply { if (stallHalfway) onResponseBody(SocketEffect.Stall) }
            .build()
    }

    private companion object {
        const val ABI = "arm64-v8a"
        const val GPU_LIBRARY = "libnvsgpu.so"
    }
}
