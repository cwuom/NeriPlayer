package moe.ouom.neriplayer.data.local.media.tags

import com.kyant.taglib.Picture

internal sealed class EditableCoverWritePlan {
    data object Unchanged : EditableCoverWritePlan()
    data object Unreadable : EditableCoverWritePlan()
    data class Update(
        val pictures: Array<Picture>,
        val originalPictures: Array<Picture>
    ) : EditableCoverWritePlan() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Update

            if (!pictures.contentEquals(other.pictures)) return false
            if (!originalPictures.contentEquals(other.originalPictures)) return false

            return true
        }

        override fun hashCode(): Int {
            var result = pictures.contentHashCode()
            result = 31 * result + originalPictures.contentHashCode()
            return result
        }
    }
}
