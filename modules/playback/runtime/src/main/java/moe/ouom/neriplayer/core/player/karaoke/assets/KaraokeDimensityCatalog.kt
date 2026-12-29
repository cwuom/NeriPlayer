package moe.ouom.neriplayer.core.player.karaoke.assets

import android.os.Build
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator

private const val DIMENSITY_ABI = "arm64-v8a"

/**
 * 应用认可的天玑 NPU 运行库；它调用手机系统自带的 NPU 库，在手机上现场编译网络，不分芯片
 *
 * 第一次用时会拿 CPU 的结果核对一遍，对不上就不用
 */
internal object KaraokeDimensityCatalog {
    const val RUNTIME_ID = "nvs-mtk-1"

    /**
     * 天玑 9300、9400、9500；型号后面可能带字母，比如 9300+ 的 MT6989Z，所以只比较开头
     * 还没有在真机上核对过，所以自动档不用它，由用户自己选
     */
    private val chipsets = listOf("MT6989", "MT6991", "MT6993")

    private val runtime = KaraokeAcceleratorRuntime(
        accelerator = KaraokeAccelerator.NPU,
        id = RUNTIME_ID,
        variant = DIMENSITY_ABI,
        libraries = listOf(
            KaraokeRuntimeLibrary("libnvsnpu.so", "c15cfdea4b7d9d54de29b3989d2795364496b60eb87aa9cd969fe0e82c8cd030")
        ),
        archive = KaraokeRemoteFile(
            "nvs-mtk-1-arm64-v8a.zip",
            629_678L,
            "820941f6bd2137d5b582b6cc707f8dfc5a01c7135f6ea572263562ceec5fcee2"
        ),
        automatic = false,
        // 编译结果和权重差不多大；编译时权重要在内存里放两份，还要用 CPU 算一遍来核对
        setup = KaraokeAcceleratorSetup(storageBytes = 300L * 1024 * 1024, memoryMb = 900)
    )

    /** 从 Android 12 起才能读到芯片型号，声明之后也才能访问厂商的 NPU 库 */
    fun runtimeFor(profile: KaraokeDeviceProfile, sdk: Int = Build.VERSION.SDK_INT): KaraokeAcceleratorRuntime? =
        runtime.takeIf { chipsets.any(profile.chipset::startsWith) && profile.abi == DIMENSITY_ABI && sdk >= Build.VERSION_CODES.S }
}
