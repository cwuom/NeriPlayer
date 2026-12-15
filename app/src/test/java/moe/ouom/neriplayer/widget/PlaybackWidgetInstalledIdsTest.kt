package moe.ouom.neriplayer.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalMatchers.aryEq
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@RunWith(AndroidJUnit4::class)
class PlaybackWidgetInstalledIdsTest {
    private val installed = mutableMapOf<Class<*>, IntArray>()
    private val queries = mutableListOf<String>()
    private val appWidgetManager = mock(AppWidgetManager::class.java).also { manager ->
        `when`(manager.getAppWidgetIds(any(ComponentName::class.java))).thenAnswer { call ->
            val provider = call.getArgument<ComponentName>(0).className
            queries += provider
            installed.entries.firstOrNull { it.key.name == provider }?.value ?: IntArray(0)
        }
        `when`(manager.getAppWidgetOptions(anyInt())).thenReturn(Bundle())
    }
    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
        override fun getSystemService(name: String): Any? =
            if (name == APPWIDGET_SERVICE) appWidgetManager else super.getSystemService(name)
    }
    private val idle get() = PlaybackWidgetState.idle(context)
    private val playing get() = idle.copy(hasSong = true, isPlaying = true)

    @Before
    fun startWithoutCachedIds() = forgetCachedIds()

    @After
    fun dropCachedIds() = forgetCachedIds()

    @Test
    fun `playback publishes without installed widgets query each provider only once`() {
        repeat(3) {
            assertFalse(PlaybackWidgetUpdater.hasInstalledWidgets(context))
            PlaybackWidgetUpdater.updateFromPlaybackService(context, playing, null)
            PlaybackWidgetUpdater.updatePlaybackProgressFromPlaybackService(context, playing)
        }

        assertEquals(PROVIDERS.map { it.name }, queries)
        verify(appWidgetManager, never()).updateAppWidget(any(IntArray::class.java), any(RemoteViews::class.java))
    }

    @Test
    fun `installed widgets keep receiving publishes from the cached ids`() {
        installed[NeriPlayerPlaybackWidgetProvider::class.java] = intArrayOf(7)

        repeat(2) {
            assertTrue(PlaybackWidgetUpdater.hasInstalledWidgets(context))
            PlaybackWidgetUpdater.updateFromPlaybackService(context, playing, null)
        }

        assertEquals(PROVIDERS.map { it.name }, queries)
        verify(appWidgetManager, times(2)).updateAppWidget(aryEq(intArrayOf(7)), any(RemoteViews::class.java))
    }

    @Test
    fun `widget lifecycle broadcasts make only their own provider query again`() {
        val provider = NeriPlayerCompactWidgetProvider::class.java
        val actions = listOf(
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            AppWidgetManager.ACTION_APPWIDGET_DELETED,
            AppWidgetManager.ACTION_APPWIDGET_ENABLED,
            AppWidgetManager.ACTION_APPWIDGET_DISABLED,
            AppWidgetManager.ACTION_APPWIDGET_RESTORED,
            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED,
        )
        PlaybackWidgetUpdater.hasInstalledWidgets(context)

        actions.forEach { action ->
            queries.clear()
            NeriPlayerCompactWidgetProvider().onReceive(context, Intent(action))
            PlaybackWidgetUpdater.hasInstalledWidgets(context)
            assertEquals(action, listOf(provider.name), queries)
        }

        queries.clear()
        installed[provider] = intArrayOf(42)
        assertFalse(PlaybackWidgetUpdater.hasInstalledWidgets(context))
        NeriPlayerCompactWidgetProvider().onReceive(context, Intent(AppWidgetManager.ACTION_APPWIDGET_ENABLED))
        assertTrue(PlaybackWidgetUpdater.hasInstalledWidgets(context))
        assertEquals(listOf(provider.name), queries)
    }

    @Test
    fun `playback control broadcasts keep the cached ids`() {
        PlaybackWidgetUpdater.hasInstalledWidgets(context)
        queries.clear()

        NeriPlayerCompactWidgetProvider().onReceive(context, Intent(ACTION_PLAYBACK_WIDGET_CONTROL))
        PlaybackWidgetUpdater.hasInstalledWidgets(context)

        assertTrue(queries.isEmpty())
    }

    private fun forgetCachedIds() = PROVIDERS.forEach(PlaybackWidgetUpdater::invalidateInstalledWidgetIds)

    private companion object {
        val PROVIDERS = listOf(
            NeriPlayerPlaybackWidgetProvider::class.java,
            NeriPlayerCompactWidgetProvider::class.java,
            NeriPlayerStripWidgetProvider::class.java,
            NeriPlayerTransparentPlaybackWidgetProvider::class.java,
            NeriPlayerTransparentCompactWidgetProvider::class.java,
            NeriPlayerTransparentStripWidgetProvider::class.java,
        )
    }
}
