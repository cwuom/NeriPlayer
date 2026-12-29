package moe.ouom.neriplayer.baselineprofile

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NeriPlayerJourneyTest {
    @Test
    fun navigationMatchesTargetTranslationsRegardlessOfRunnerLanguage() {
        val explore = localizedLabel("nav_explore")
        listOf("Entdecken", "探索", "Explore").forEach { label ->
            assertTrue(label, explore.matcher(label).matches())
        }
        assertFalse(explore.matcher("Entdecken 2").matches())
        assertTrue(localizedLabel("nav_home").matcher("Start").matches())
        assertTrue(localizedLabel("nav_library").matcher("Mediathek").matches())
        assertTrue(localizedLabel("nav_settings").matcher("Einstellungen").matches())
    }

    @Test
    fun settingsAndBothFavoriteStatesMatchGermanResources() {
        assertTrue(localizedLabel("settings_page_now_playing").matcher("Aktuelle Wiedergabe").matches())
        assertTrue(localizedLabel("settings_page_home_start").matcher("Start und Mediathek").matches())
        assertTrue(localizedLabel("settings_page_accounts").matcher("Konten").matches())
        assertTrue(localizedLabel("settings_search_hint").matcher("Einstellungen suchen").matches())
        val favorite = localizedLabel("nowplaying_favorite", "nowplaying_favorited")
        assertTrue(favorite.matcher("Favorisieren").matches())
        assertTrue(favorite.matcher("Favorisiert").matches())
    }

    @Test
    fun trayAndPodcastPagesMatchGermanResources() {
        assertTrue(localizedLabel("selection_queue_next").matcher("Als Nächstes").matches())
        assertTrue(localizedLabel("podcast_tab").matcher("NetEase-Podcasts").matches())
        assertTrue(localizedLabel("podcast_discover").matcher("Entdecken").matches())
        assertTrue(localizedLabel("podcast_hot").matcher("Beliebte Podcasts").matches())
    }
}
