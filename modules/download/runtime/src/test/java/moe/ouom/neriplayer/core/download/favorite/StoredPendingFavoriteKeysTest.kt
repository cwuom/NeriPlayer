package moe.ouom.neriplayer.core.download.favorite

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class StoredPendingFavoriteKeysTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `keys survive a new instance until they are cleared`() {
        assertEquals(emptySet<String>(), StoredPendingFavoriteKeys(context).read())

        StoredPendingFavoriteKeys(context).update { it + "1|netease|" }
        StoredPendingFavoriteKeys(context).update { it + "2|netease|" }
        assertEquals(setOf("1|netease|", "2|netease|"), StoredPendingFavoriteKeys(context).read())

        StoredPendingFavoriteKeys(context).update { emptySet() }
        assertEquals(emptySet<String>(), StoredPendingFavoriteKeys(context).read())
    }
}
