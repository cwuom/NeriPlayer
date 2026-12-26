package moe.ouom.neriplayer.ui.bigscreen.shell

import androidx.compose.runtime.mutableStateOf
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BigNavigatorTest {
    private val navigator = BigNavigator(mutableStateOf(BigSection.Home))
    private val album = BigPage.Songs(BigCollection.Songs("album", "Slow Orbit", emptyList()))

    @Test
    fun `going back restores the card the page was opened from`() {
        val home = navigator.memoryOf(navigator.page)
        home.onFocused("library/slow-orbit")
        navigator.open(album)

        assertEquals(album, navigator.page)
        assertTrue(navigator.canGoBack)
        assertTrue(home.restores("library/slow-orbit"))
        assertFalse(home.restores("library/other"))

        assertTrue(navigator.back())
        assertEquals(BigPage.Root(BigSection.Home), navigator.page)
        assertTrue(navigator.memoryOf(navigator.page).hasTarget)
        home.onFocused("library/slow-orbit")
        assertFalse(home.hasTarget)
        assertFalse(navigator.back())
    }

    @Test
    fun `opening the page that is already shown does nothing`() {
        navigator.open(album)
        navigator.open(album)

        assertEquals(1, navigator.depth)
        assertEquals(listOf("root:Home", album.key), navigator.pageKeys)
    }

    @Test
    fun `a left detail page forgets where the focus was`() {
        navigator.open(album)
        val first = navigator.memoryOf(album).apply { onFocused("play_all") }
        navigator.back()
        navigator.open(album)

        assertNotSame(first, navigator.memoryOf(album))
    }

    @Test
    fun `choosing a section closes its detail pages`() {
        navigator.open(album)
        navigator.select(BigSection.Home)
        assertEquals(BigPage.Root(BigSection.Home), navigator.page)

        navigator.open(album)
        navigator.select(BigSection.Library)
        assertEquals(BigPage.Root(BigSection.Library), navigator.page)
        assertFalse(navigator.canGoBack)
    }

    @Test
    fun `phone routes from shortcuts open the matching section`() {
        assertEquals(BigSection.Search, bigSectionOf(Destinations.Explore.route))
        assertEquals(BigSection.Library, bigSectionOf(Destinations.Library.route))
        assertEquals(BigSection.Settings, bigSectionOf(Destinations.Settings.route))
        assertEquals(BigSection.Home, bigSectionOf(Destinations.Home.route))
    }
}
