package moe.ouom.neriplayer.core.player.karaoke.assets

import android.os.Build
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator

private const val GPU_ABI = "arm64-v8a"

/** 应用认可的 GPU 运行库；它通过手机自带的 OpenCL 驱动计算，不分芯片 */
internal object KaraokeGpuCatalog {
    const val RUNTIME_ID = "nvs-gpu-1"

    /**
     * 骁龙 8 Gen 1 到 8 Elite Gen 5，运行库只认得它们的 GPU（Adreno 730 到 840），能用上专用内核
     * 只在 SM8850 上核对过，而且比 NPU 费电，所以自动档不用 GPU，由用户自己选
     */
    private val chipsets = setOf("SM8450", "SM8475", "SM8550", "SM8650", "SM8750", "SM8850")

    private val runtime = KaraokeAcceleratorRuntime(
        accelerator = KaraokeAccelerator.GPU,
        id = RUNTIME_ID,
        variant = GPU_ABI,
        libraries = listOf(
            KaraokeRuntimeLibrary("libnvsgpu.so", "e2ea53df63b6548ea53f00582dd5e7ae48810114f7d149f5379b28858750c600")
        ),
        // 清单固定了校验值，加一项就要重发所有文件，所以这个包的地址由应用自带
        archive = KaraokeRemoteFile(
            "nvs-gpu-1-arm64-v8a.zip",
            1_761_855L,
            "d973dca7f5bd6aeaab019578d7db413a6b9f6f5adb5a3908aa1f78b917ccdfa3"
        )
    )

    /** 从 Android 12 起才能读到芯片型号，声明之后也才能访问厂商的 OpenCL 驱动 */
    fun runtimeFor(profile: KaraokeDeviceProfile, sdk: Int = Build.VERSION.SDK_INT): KaraokeAcceleratorRuntime? =
        runtime.takeIf { profile.chipset in chipsets && profile.abi == GPU_ABI && sdk >= Build.VERSION_CODES.S }
}
