package moe.ouom.neriplayer.core.player.service.car

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.player.service.car.library.CarMediaIds
import moe.ouom.neriplayer.data.model.SongItem
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class CarMediaLibraryLocaleTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val savedLanguage = LanguageManager.getCurrentLanguage(context)
    private val savedLocale = Locale.getDefault()

    @After
    fun restoreLanguage() {
        LanguageManager.setLanguage(context, savedLanguage)
        Locale.setDefault(savedLocale)
    }

    @Test
    fun `a queue publication shares the locale and keeps the selected lyric and artwork`() {
        val countingContext = object : ContextWrapper(context) {
            var reads = 0
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                reads++
                return super.getSharedPreferences(name, mode)
            }
        }
        val songs = List(8) { index ->
            SongItem(
                id = index.toLong(), name = "Song $index", artist = "Artist", album = "Album $index",
                albumId = 1L, durationMs = 1_000L, coverUrl = null, mediaUri = "https://example.test/$index.mp3"
            )
        }
        carMediaSessionQueue(countingContext, songs.take(1), 0)
        val singleItemReads = countingContext.reads
        countingContext.reads = 0
        val queue = carMediaSessionQueue(countingContext, songs, 3, "Line", "Translation")
        assertEquals(singleItemReads, countingContext.reads)
        assertEquals(songs.size, queue.size)
        queue.forEachIndexed { index, item ->
            assertEquals(if (index == 3) "Line" else "Song $index", item.description.title)
            assertEquals(if (index == 3) "Translation" else "Artist", item.description.subtitle)
            assertEquals("Album $index", item.description.description)
            assertEquals("${context.packageName}.car-artwork", item.description.iconUri?.authority)
            assertEquals(carQueueItemId(songs, index), item.queueId)
        }
    }

    @Test
    fun `car browse labels follow current language before player repositories are ready`() {
        for ((language, labels) in listOf(
            LanguageManager.Language.ENGLISH to listOf("Playlists", "Recent", "Local Files", "Play queue"),
            LanguageManager.Language.CHINESE to listOf("歌单", "最近播放", "本地文件", "播放列表"),
            LanguageManager.Language.ENGLISH to listOf("Playlists", "Recent", "Local Files", "Play queue")
        )) {
            LanguageManager.setLanguage(context, language)
            assertEquals(labels, androidCarMediaLibrary(context).children(CarMediaIds.ROOT).map { it.title })
        }
    }
}
