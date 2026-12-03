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
    val requiredEmbeddedPropertyKeys: Set<String>
)
