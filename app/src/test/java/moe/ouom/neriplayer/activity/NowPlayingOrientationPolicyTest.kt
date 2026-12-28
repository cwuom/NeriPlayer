package moe.ouom.neriplayer.activity

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import moe.ouom.neriplayer.util.platform.InterfaceChoice
import org.junit.Assert.assertEquals
import org.junit.Test

class NowPlayingOrientationPolicyTest {
    @Test
    fun splitScreenBackClosesThePlayerAndFullScreenRestoresRotation() {
        val actions = mutableListOf<String>()
        val navigateUp: () -> Unit = { actions += "close" }
        fun back(multiWindow: Boolean, phone: Boolean = true) {
            val portrait = phoneLandscapeBack(phone, multiWindow) { actions += "portrait" }
            (portrait ?: navigateUp)()
        }

        back(multiWindow = false)
        back(multiWindow = true)
        back(multiWindow = false)
        back(multiWindow = false, phone = false)
        assertEquals(listOf("portrait", "close", "portrait", "close"), actions)
    }

    @Test
    fun phoneOutsidePlayerRemainsPortrait() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            NowPlayingOrientationState().requestedOrientation(360))
    }

    @Test
    fun openingPlayerAllowsPhoneRotationAndClosingRestoresPortrait() {
        val open = NowPlayingOrientationState().onPlayerOpenChanged(true)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, open.requestedOrientation(360))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            open.onPlayerOpenChanged(false).requestedOrientation(360))
    }

    @Test
    fun returningToPortraitStaysLockedForThisOpening() {
        val portrait = NowPlayingOrientationState().onPlayerOpenChanged(true).returnToPortrait()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, portrait.requestedOrientation(360))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            portrait.onPlayerOpenChanged(true).requestedOrientation(360))
    }

    @Test
    fun reopeningPlayerAllowsRotationAgain() {
        val reopened = NowPlayingOrientationState().onPlayerOpenChanged(true).returnToPortrait()
            .onPlayerOpenChanged(false).onPlayerOpenChanged(true)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, reopened.requestedOrientation(360))
    }

    @Test
    fun restoredPortraitRequestDoesNotRestartRotation() {
        val restored = NowPlayingOrientationState(playerOpen = true, portraitRequested = true)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            restored.onPlayerOpenChanged(true).requestedOrientation(360))
    }

    @Test
    fun tabletsKeepSystemOrientationInEveryPlayerState() {
        for (state in listOf(NowPlayingOrientationState(), NowPlayingOrientationState(playerOpen = true),
            NowPlayingOrientationState(playerOpen = true, portraitRequested = true))) {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, state.requestedOrientation(600))
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, state.requestedOrientation(800))
        }
    }

    @Test
    fun shortCarDisplaysFollowTheSystemEvenAfterAPhonePortraitRequest() {
        val carMode = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_YES
        val open = NowPlayingOrientationState().onPlayerOpenChanged(true)
        for (state in listOf(NowPlayingOrientationState(), open, open.returnToPortrait())) {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, state.requestedOrientation(320, carMode))
        }
        val normalMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, open.returnToPortrait().requestedOrientation(320, normalMode))
    }

    @Test
    fun aPhoneTurnsWithTheChosenInterfaceAndGoesBackToPortrait() {
        val open = NowPlayingOrientationState().onPlayerOpenChanged(true)
        val expected = mapOf(
            InterfaceChoice.Tv to ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            InterfaceChoice.Car to ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        )
        for ((choice, orientation) in expected) {
            for (state in listOf(NowPlayingOrientationState(), open, open.returnToPortrait())) {
                assertEquals(orientation, state.requestedOrientation(360, choice = choice))
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, state.requestedOrientation(600, choice = choice))
            }
        }
        for (choice in listOf(InterfaceChoice.Auto, InterfaceChoice.Touch)) {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, NowPlayingOrientationState().requestedOrientation(360, choice = choice))
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, open.requestedOrientation(360, choice = choice))
        }
    }

    @Test
    fun temporaryOrientationWinsOverThePhonePortraitLockUntilCleared() {
        val phonePolicy = NowPlayingOrientationState().requestedOrientation(360)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, phonePolicy)
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
            resolveActivityOrientation(phonePolicy, ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE)
        )
        assertEquals(phonePolicy, resolveActivityOrientation(phonePolicy, null))
    }
}
