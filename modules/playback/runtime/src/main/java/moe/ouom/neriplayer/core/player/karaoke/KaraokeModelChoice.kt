package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifestModel
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeFallback

/** 决定实际用哪个模型时要考虑的情况 */
internal data class KaraokeModelConditions(
    /** 只有自动档会因为省电、发热或跟不上而换模型，其余档位照用户选的执行 */
    val adaptive: Boolean = true,
    val powerSave: Boolean = false,
    val coolingDown: Boolean = false,
    /** 实测跟不上播放的模型 */
    val tooSlowIds: Set<String> = emptySet(),
    /** 载入时内存不够的模型 */
    val shortOfMemoryIds: Set<String> = emptySet()
)

internal data class KaraokeModelChoice(val model: KaraokeManifestModel?, val fallback: KaraokeFallback? = null)

/**
 * 从已安装的模型里挑出现在要用的那个
 *
 * 选中的模型还没装好时，先用已经装好的；需要减轻负担时换成更轻的模型，没有更轻的就保持不变
 * 更轻的模型也都跟不上时用最轻的那个，换回更重的只会更慢
 */
internal fun chooseKaraokeModel(
    selected: KaraokeManifestModel?,
    installed: List<KaraokeManifestModel>,
    conditions: KaraokeModelConditions
): KaraokeModelChoice {
    val preferred = installed.firstOrNull { it.id == selected?.id }
        ?: installed.firstOrNull { it.tier == selected?.tier }
        ?: installed.firstOrNull()
        ?: return KaraokeModelChoice(null)
    val reason = conditions.fallbackFor(preferred) ?: return KaraokeModelChoice(preferred)
    val lighter = installed.filter {
        it.gigaMacsPerSecond > 0f && it.gigaMacsPerSecond < preferred.gigaMacsPerSecond && it.id !in conditions.shortOfMemoryIds
    }
    val capable = lighter.filter { conditions.keepsUp(it) }
    val replacement = when (reason) {
        // 目的是少发热、少耗电，直接换最轻的
        KaraokeFallback.BATTERY_SAVER, KaraokeFallback.WARM -> capable.minByOrNull { it.gigaMacsPerSecond }
        // 只是这个模型跑不动，退到能跑的里面效果最好的
        KaraokeFallback.TOO_SLOW, KaraokeFallback.LOW_MEMORY -> capable.maxByOrNull { it.gigaMacsPerSecond }
    } ?: lighter.minByOrNull { it.gigaMacsPerSecond }
    return if (replacement == null) KaraokeModelChoice(preferred) else KaraokeModelChoice(replacement, reason)
}

private fun KaraokeModelConditions.fallbackFor(model: KaraokeManifestModel): KaraokeFallback? = when {
    model.id in shortOfMemoryIds -> KaraokeFallback.LOW_MEMORY
    !adaptive -> null
    model.id in tooSlowIds -> KaraokeFallback.TOO_SLOW
    coolingDown -> KaraokeFallback.WARM
    powerSave -> KaraokeFallback.BATTERY_SAVER
    else -> null
}

private fun KaraokeModelConditions.keepsUp(model: KaraokeManifestModel): Boolean =
    !adaptive || model.id !in tooSlowIds
