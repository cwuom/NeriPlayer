package moe.ouom.neriplayer.ui.screen.server

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowseKey
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryChange
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicBrowseCache
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicLibraryEditor
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.ui.navigation.miniplayer.LocalMiniPlayerScrollReveal
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.server.MusicServerViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Answers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

/** 音乐服务器页面换分类或服务器时既不换导航条目，也不换媒体库的标签 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = PlaylistHostTestApplication::class, qualifiers = "zh-w390dp-h800dp-mdpi")
class MusicServerMiniPlayerRevealTest {
    @get:Rule
    val compose = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private var originalProcessName: String? = null
    private val servers = listOf("Home", "Office").map { SubsonicProfile(it, "$it server", "https://$it.test/", "user") }

    @Before
    fun prepareHost() {
        originalProcessName = application.applicationInfo.processName
        application.applicationInfo.processName = Application.getProcessName()
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
    }

    @After
    fun restoreProcessName() {
        application.applicationInfo.processName = originalProcessName
    }

    @Test
    fun `switching the category or the server brings the stowed mini player back`() {
        val vm = MusicServerViewModel(repository())
        var reveals = 0
        try {
            compose.setContent {
                NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "0061A4", uiStyle = UiStyle.Material) {
                    CompositionLocalProvider(LocalMiniPlayerScrollReveal provides { reveals++ }) {
                        MusicServerScreen(onAlbumClick = {}, vm = vm)
                    }
                }
            }
            compose.waitForIdle()

            fun revealsAfterTapping(label: String): Int {
                val before = compose.runOnIdle { reveals }
                compose.onNodeWithText(label).performScrollTo().performClick()
                return compose.runOnIdle { reveals - before }
            }
            assertEquals("换分类", 1, revealsAfterTapping("歌手"))
            assertEquals("重选当前分类", 0, revealsAfterTapping("歌手"))
            assertEquals("换服务器", 1, revealsAfterTapping("Office server"))
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    private fun repository(): SubsonicRepository {
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(servers))
        servers.forEach { `when`(accounts.profile(it.id)).thenReturn(it) }
        val cache = mock(SubsonicBrowseCache::class.java)
        `when`(cache.updates).thenReturn(MutableStateFlow(0L))
        val editor = mock(SubsonicLibraryEditor::class.java)
        `when`(editor.changes).thenReturn(MutableSharedFlow<ServerLibraryChange>())
        val repository = mock(SubsonicRepository::class.java) { invocation ->
            when (invocation.method.name) {
                "cachedArtist" -> invocation.getArgument<ServerArtist>(0)
                "cachedArtists" -> invocation.getArgument<List<ServerArtist>>(1)
                else -> Answers.RETURNS_DEFAULTS.answer(invocation)
            }
        }
        `when`(repository.accounts).thenReturn(accounts)
        `when`(repository.browseCache).thenReturn(cache)
        `when`(repository.editor).thenReturn(editor)
        val page = ServerBrowsePage(savedAtMs = System.currentTimeMillis())
        for (server in servers) for (category in ServerLibraryCategory.entries) {
            val key = ServerBrowseKey(server.id, server.revision, "catalog-${category.name.lowercase()}", size = 500)
            `when`(repository.catalogKey(server.id, category)).thenReturn(key)
            runBlocking { `when`(repository.catalog(server.id, category, false)).thenReturn(page) }
        }
        return repository
    }
}
