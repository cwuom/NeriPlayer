package moe.ouom.neriplayer.ui.bigscreen.search

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class BigVoiceTest {
    private fun heard(vararg words: String) = Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(*words))

    @Test
    fun theBestMatchIsTaken() = assertEquals("night highway", spokenWords(Activity.RESULT_OK, heard("night highway", "nice highway")))

    @Test
    fun wordsOfACancelledOrFailedRecognitionAreIgnored() {
        assertNull(spokenWords(Activity.RESULT_CANCELED, heard("night highway")))
        assertNull(spokenWords(RecognizerIntent.RESULT_NO_MATCH, heard("night highway")))
    }

    @Test
    fun silenceIsNothing() {
        assertNull(spokenWords(Activity.RESULT_OK, heard(" ")))
        assertNull(spokenWords(Activity.RESULT_OK, heard()))
        assertNull(spokenWords(Activity.RESULT_OK, null))
    }
}
