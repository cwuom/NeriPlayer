package moe.ouom.neriplayer.data.local.media.tags

import com.kyant.taglib.PropertyMap

internal data class EditableMetadataSnapshot(
    val existingProperties: PropertyMap,
    val updatedProperties: PropertyMap,
    val picturePlan: EditableCoverWritePlan,
    val expectedStandardLyrics: String?,
    val sourceStableKey: String,
    val writesLyrics: Boolean,
    val clearsMissingLyrics: Boolean,
    val requiredEmbeddedPropertyKeys: Set<String>,
    /** false 时 TITLE、ARTIST 沿用文件原值，读回也不按应用内显示名校验 */
    val writesSongInfo: Boolean = true
)
