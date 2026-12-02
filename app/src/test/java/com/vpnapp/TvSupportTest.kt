package com.vpnapp

import android.content.Intent
import android.content.res.Configuration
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
    fun splitTunnelQueriesBothStandardAndLeanbackLaunchers() {
        val categories = TvSupport.launcherCategories()
        assertEquals(
            listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER),
            categories
        )
    }
}
