package moe.ouom.neriplayer.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaybackWidgetAppIconTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun clear() {
        context.getSharedPreferences("app_icon", Context.MODE_PRIVATE).edit().clear().commit()
        AppIconStore.resetForTesting()
    }

    @Test
    fun `cover placeholder follows the chosen preset`() {
        assertEquals(R.drawable.ic_neriplayer_round, placeholderResource())

        AppIconStore.selectPreset(context, AppIconPreset.WAVE)
        assertEquals(AppIconPreset.WAVE.launcherIconRes, placeholderResource())
    }

    @Test
    fun `cover placeholder and backdrop show the custom picture`() {
        val staged = AppIconStore.stageCustomImage(context) { file ->
            val green = createBitmap(96, 96).apply { eraseColor(Color.GREEN) }
            file.outputStream().use { green.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        AppIconStore.useStagedImage(context, staged)

        val view = appliedView()
        val drawn = createBitmap(view.drawable.intrinsicWidth, view.drawable.intrinsicHeight)
        view.drawable.setBounds(0, 0, drawn.width, drawn.height)
        view.drawable.draw(Canvas(drawn))
        assertEquals(Color.GREEN, drawn[drawn.width / 2, drawn.height / 2])
        assertEquals(Color.GREEN, playbackWidgetAppIconBackdrop(context)[256, 256])
    }

    private fun placeholderResource(): Int = shadowOf(appliedView().drawable).createdFromResId

    private fun appliedView(): ImageView {
        val views = RemoteViews(context.packageName, R.layout.widget_playback_4x1)
        views.setAppIconArtwork(context, R.id.widget_album_art)
        return views.apply(context, FrameLayout(context)).findViewById(R.id.widget_album_art)
    }
}
