package moe.ouom.neriplayer.core.player.karaoke.assets

import android.os.Build
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator

private const val NPU_ABI = "arm64-v8a"

/** 应用认可的 NPU 运行库；它要按 NPU 架构编译，只列出在真机上核对过结果的芯片 */
internal object KaraokeNpuCatalog {
    const val RUNTIME_ID = "nvs-npu-3"

    /**
     * 芯片对应的 NPU 代数，每一代下载自己的那个包
     * 骁龙 8 Gen 3 和 8 Elite Gen 5 在真机上跑过；8 Gen 2 和 8 Elite 还没有，出错时会改用处理器
     */
    private val architectures = mapOf("SM8550" to "v73", "SM8650" to "v75", "SM8750" to "v79", "SM8850" to "v81")
    private const val RUNTIME_2 = "db60f1d167a8ad8c7d58e0f86be760acaf2f6268728b46a05515322354c0f714"
    private const val RUNTIME_3 = "362f7b76d94877469c32165bd13e15b0fd628495ee3562ffb0ed246847e72fac"

    // 提速后的第 3 版只在 v81 的真机上核对过，其余几代的包里仍是第 2 版的文件
    private val runtimes = listOf(
        htp("v73", RUNTIME_2, "ef6caef37064a0dad205d349cadb4859fc62ed6596f497ba24e71d171c0d951b"),
        htp("v75", RUNTIME_2, "2f60b68cf9c8e9ebae3a04085752e460a79b2ca4c242ff99dca9cf14a7c59af9"),
        htp("v79", RUNTIME_2, "795a9d1f9fe77735faa9d408c60fc134d4f86822916e89a29b46fe59bff65194"),
        htp("v81", RUNTIME_3, "1260b680f1c2c38507ab59da5e22fc9058e531e4a8a63bdb231aefba1a23276c")
    ).associateBy { it.variant }

    /** 从 Android 12 起，应用声明之后才能访问厂商的 NPU 接口，更早的系统不支持 */
    fun runtimeFor(profile: KaraokeDeviceProfile, sdk: Int = Build.VERSION.SDK_INT): KaraokeAcceleratorRuntime? =
        architectures[profile.chipset]?.let(::runtime).takeIf { profile.abi == NPU_ABI && sdk >= Build.VERSION_CODES.S }

    fun runtime(architecture: String): KaraokeAcceleratorRuntime? = runtimes[architecture]

    private fun htp(architecture: String, runtimeSha256: String, htpSha256: String) = KaraokeAcceleratorRuntime(
        accelerator = KaraokeAccelerator.NPU,
        id = RUNTIME_ID,
        variant = architecture,
        libraries = listOf(
            KaraokeRuntimeLibrary("libnvsnpu.so", runtimeSha256),
            KaraokeRuntimeLibrary("libggml-htp-$architecture.so", htpSha256)
        )
    )
}
