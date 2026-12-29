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
     * 还没有在真机上核对过，所以自动档不用 GPU，由用户自己选
     */
    private val chipsets = setOf("SM8450", "SM8475", "SM8550", "SM8650", "SM8750", "SM8850")

    private val runtime = KaraokeAcceleratorRuntime(
        accelerator = KaraokeAccelerator.GPU,
        id = RUNTIME_ID,
        variant = GPU_ABI,
        libraries = listOf(
            KaraokeRuntimeLibrary("libnvsgpu.so", "ec30925a6972c334c932969bd63ff0cbff879aa4a7191b557d77520af7b12d8e")
        ),
        // 清单固定了校验值，加一项就要重发所有文件，所以这个包的地址由应用自带
        archive = KaraokeRemoteFile(
            "nvs-gpu-1-arm64-v8a.zip",
            1_701_220L,
            "63c08d04a5144f58f7aaeb5972163f8842082385c3458e79ad6d92b72be814be"
        )
    )

    /** 从 Android 12 起才能读到芯片型号，声明之后也才能访问厂商的 OpenCL 驱动 */
    fun runtimeFor(profile: KaraokeDeviceProfile, sdk: Int = Build.VERSION.SDK_INT): KaraokeAcceleratorRuntime? =
        runtime.takeIf { profile.chipset in chipsets && profile.abi == GPU_ABI && sdk >= Build.VERSION_CODES.S }
}
