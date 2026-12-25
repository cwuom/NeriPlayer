package moe.ouom.neriplayer.util.platform

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceFormTest {
    private val phone = DeviceTraits(
        uiMode = Configuration.UI_MODE_TYPE_NORMAL,
        touchscreen = Configuration.TOUCHSCREEN_FINGER,
        touchscreenFeature = true,
        televisionFeature = false,
        automotiveFeature = false,
        computerFeature = false
    )
    private val box = phone.copy(touchscreen = Configuration.TOUCHSCREEN_NOTOUCH, touchscreenFeature = false)

    @Test
    fun `android tv is recognised by its ui mode or its feature`() {
        assertTrue(isTelevision(phone.copy(uiMode = Configuration.UI_MODE_TYPE_TELEVISION)))
        assertTrue(isTelevision(phone.copy(televisionFeature = true)))
        assertTrue(isTelevision(phone.copy(uiMode = Configuration.UI_MODE_TYPE_TELEVISION or Configuration.UI_MODE_NIGHT_YES)))
    }

    @Test
    fun `a box running plain android is recognised by its missing touch screen`() {
        assertTrue(isTelevision(box))
        // 有的盒子一边说有触摸屏一边报告没有，插着鼠标的平板也可能这样，不能只凭一项判断
        assertFalse(isTelevision(box.copy(touchscreenFeature = true)))
        assertFalse(isTelevision(box.copy(touchscreen = Configuration.TOUCHSCREEN_FINGER)))
    }

    @Test
    fun `phones cars and computers keep the regular interface`() {
        assertFalse(isTelevision(phone))
        assertFalse(isTelevision(box.copy(automotiveFeature = true)))
        assertFalse(isTelevision(box.copy(uiMode = Configuration.UI_MODE_TYPE_CAR)))
        assertFalse(isTelevision(box.copy(computerFeature = true)))
    }

    @Test
    fun `cars get the car interface`() {
        assertEquals(AppInterface.Car, defaultInterface(phone.copy(automotiveFeature = true)))
        // 有的车没有触摸屏，只有旋钮
        assertEquals(AppInterface.Car, defaultInterface(box.copy(automotiveFeature = true)))
        assertEquals(AppInterface.Car, defaultInterface(phone.copy(uiMode = Configuration.UI_MODE_TYPE_CAR, landscape = true)))
    }

    @Test
    fun `an aftermarket head unit is a landscape touch screen without a battery`() {
        val unit = phone.copy(landscape = true, battery = false)
        assertEquals(AppInterface.Car, defaultInterface(unit))
        assertEquals(AppInterface.Touch, defaultInterface(unit.copy(battery = true)))
        assertEquals(AppInterface.Touch, defaultInterface(unit.copy(landscape = false)))
        assertEquals(AppInterface.Touch, defaultInterface(unit.copy(computerFeature = true)))
    }

    @Test
    fun `a phone connected to android auto stays a phone`() {
        assertEquals(AppInterface.Touch, defaultInterface(phone.copy(uiMode = Configuration.UI_MODE_TYPE_CAR)))
    }

    @Test
    fun `televisions get the tv interface`() {
        assertEquals(AppInterface.Tv, defaultInterface(box.copy(landscape = true, battery = false)))
        assertEquals(AppInterface.Tv, defaultInterface(phone.copy(uiMode = Configuration.UI_MODE_TYPE_TELEVISION, landscape = true, battery = false)))
    }

    @Test
    fun `only televisions are always dark`() {
        for (shown in AppInterface.entries) {
            val television = shown == AppInterface.Tv
            assertEquals(!television, shown.followsSystemDark(true))
            assertFalse(shown.followsSystemDark(false))
            assertTrue(shown.forcesDark(true))
            assertEquals(television, shown.forcesDark(false))
        }
    }

    @Test
    fun `each interface knows which one it is`() {
        assertEquals(listOf(AppInterface.Touch), AppInterface.entries.filter { it.isTouch })
        assertEquals(listOf(AppInterface.Car), AppInterface.entries.filter { it.isCar })
    }

    @Test
    fun `the choice overrides the detection and unknown values fall back to it`() {
        for (detected in AppInterface.entries) {
            assertEquals(detected, InterfaceChoice.Auto.resolve(detected))
            assertEquals(AppInterface.Touch, InterfaceChoice.Touch.resolve(detected))
            assertEquals(AppInterface.Tv, InterfaceChoice.Tv.resolve(detected))
            assertEquals(AppInterface.Car, InterfaceChoice.Car.resolve(detected))
        }
        InterfaceChoice.entries.forEach { assertEquals(it, InterfaceChoice.fromStorage(it.storageKey)) }
        assertEquals(InterfaceChoice.Auto, InterfaceChoice.fromStorage(null))
        assertEquals(InterfaceChoice.Auto, InterfaceChoice.fromStorage("later"))
    }

    @Test
    fun `a small landscape device is laid out like a car and keeps the night flag`() {
        val night = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        val shown = layoutUiMode(night, smallestScreenWidthDp = 480, landscapeDevice = true)

        assertTrue(isCarUiMode(shown))
        assertEquals(Configuration.UI_MODE_NIGHT_YES, shown and Configuration.UI_MODE_NIGHT_MASK)
        assertEquals(night, layoutUiMode(night, smallestScreenWidthDp = 480, landscapeDevice = false))
        assertEquals(night, layoutUiMode(night, smallestScreenWidthDp = 800, landscapeDevice = true))
    }

    @Test
    fun `only real phones are locked to portrait`() {
        assertTrue(usesPhonePortraitLock(411, Configuration.UI_MODE_TYPE_NORMAL))
        assertFalse(usesPhonePortraitLock(411, Configuration.UI_MODE_TYPE_NORMAL, landscapeDevice = true))
        assertFalse(usesPhonePortraitLock(540, Configuration.UI_MODE_TYPE_TELEVISION))
        assertFalse(usesPhonePortraitLock(411, Configuration.UI_MODE_TYPE_CAR))
        assertFalse(usesPhonePortraitLock(600, Configuration.UI_MODE_TYPE_NORMAL))
    }
}
