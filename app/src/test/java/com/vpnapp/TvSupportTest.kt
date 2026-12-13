package com.vpnapp

import android.content.Intent
import android.content.res.Configuration
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import com.vpnapp.ui.tv.TvSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvSupportTest {

    @Test
    fun detectsTelevisionFromUiModeOrLeanbackFeature() {
        assertTrue(TvSupport.isTelevision(Configuration.UI_MODE_TYPE_TELEVISION, hasLeanbackFeature = false))
        assertTrue(TvSupport.isTelevision(Configuration.UI_MODE_TYPE_NORMAL, hasLeanbackFeature = true))
        assertTrue(TvSupport.isTelevision(Configuration.UI_MODE_TYPE_TELEVISION, hasLeanbackFeature = true))
        assertFalse(TvSupport.isTelevision(Configuration.UI_MODE_TYPE_NORMAL, hasLeanbackFeature = false))
        assertFalse(TvSupport.isTelevision(Configuration.UI_MODE_TYPE_UNDEFINED, hasLeanbackFeature = false))
    }

    @Test
    fun hidesQrScannerOnTelevisionEvenWhenExternalCameraFeatureIsReported() {
        assertTrue(TvSupport.supportsQrScanner(hasCameraFeature = true, isTelevision = false))
        assertFalse(TvSupport.supportsQrScanner(hasCameraFeature = false, isTelevision = false))
        assertFalse(TvSupport.supportsQrScanner(hasCameraFeature = true, isTelevision = true))
        assertFalse(TvSupport.supportsQrScanner(hasCameraFeature = false, isTelevision = true))
    }

    @Test
    fun splitTunnelQueriesBothStandardAndLeanbackLaunchers() {
        val categories = TvSupport.launcherCategories()
        assertEquals(
            listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER),
            categories
        )
    }

    @Test
    fun textFieldKeyNavigationEscapesUpDownAndSubmitsOnEnter() {
        assertEquals(
            TvSupport.TextFieldKeyAction.MOVE_DOWN,
            TvSupport.resolveTextFieldKeyAction(Key.DirectionDown, KeyEventType.KeyDown, hasSubmitHandler = true)
        )
        assertEquals(
            TvSupport.TextFieldKeyAction.CONSUME_ONLY,
            TvSupport.resolveTextFieldKeyAction(Key.DirectionDown, KeyEventType.KeyUp, hasSubmitHandler = true)
        )
        assertEquals(
            TvSupport.TextFieldKeyAction.MOVE_UP,
            TvSupport.resolveTextFieldKeyAction(Key.DirectionUp, KeyEventType.KeyDown, hasSubmitHandler = false)
        )
        assertEquals(
            TvSupport.TextFieldKeyAction.SUBMIT,
            TvSupport.resolveTextFieldKeyAction(Key.Enter, KeyEventType.KeyUp, hasSubmitHandler = true)
        )
        assertEquals(
            TvSupport.TextFieldKeyAction.MOVE_DOWN,
            TvSupport.resolveTextFieldKeyAction(Key.Enter, KeyEventType.KeyUp, hasSubmitHandler = false)
        )
        assertEquals(
            TvSupport.TextFieldKeyAction.CONSUME_ONLY,
            TvSupport.resolveTextFieldKeyAction(Key.DirectionCenter, KeyEventType.KeyDown, hasSubmitHandler = true)
        )
        assertEquals(
            TvSupport.TextFieldKeyAction.SHOW_KEYBOARD,
            TvSupport.resolveTextFieldKeyAction(Key.DirectionCenter, KeyEventType.KeyUp, hasSubmitHandler = true)
        )
    }
}
