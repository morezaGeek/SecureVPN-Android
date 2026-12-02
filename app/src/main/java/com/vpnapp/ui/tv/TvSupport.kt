package com.vpnapp.ui.tv

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object TvSupport {
    /**
     * Pure predicate so TV detection logic can be unit-tested without an Android runtime.
     */
    fun isTelevision(uiModeType: Int, hasLeanbackFeature: Boolean): Boolean =
        uiModeType == Configuration.UI_MODE_TYPE_TELEVISION || hasLeanbackFeature

    fun isTelevisionDevice(context: Context): Boolean {
        val uiModeType = context.getSystemService(UiModeManager::class.java)?.currentModeType
            ?: (context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK)
        val hasLeanback = runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        }.getOrDefault(false)
        return isTelevision(uiModeType, hasLeanback)
    }

    fun hasCameraFeature(context: Context): Boolean = runCatching {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }.getOrDefault(false)

    /**
     * Launcher categories inspected by Split Tunneling so both mobile and Google TV apps appear.
     */
    fun launcherCategories(): List<String> = listOf(
        Intent.CATEGORY_LAUNCHER,
        Intent.CATEGORY_LEANBACK_LAUNCHER
    )
}

@Composable
fun rememberIsTv(): Boolean {
    val context = LocalContext.current
    return remember(context) { TvSupport.isTelevisionDevice(context) }
}

@Composable
fun rememberHasCamera(): Boolean {
    val context = LocalContext.current
    return remember(context) { TvSupport.hasCameraFeature(context) }
}

fun Modifier.tvOverscanPadding(
    isTv: Boolean,
    horizontal: Dp = 28.dp,
    vertical: Dp = 16.dp
): Modifier = if (isTv) padding(horizontal = horizontal, vertical = vertical) else this

fun Modifier.dpadFocusBorder(
    focused: Boolean,
    color: Color,
    shape: Shape = RoundedCornerShape(12.dp),
    width: Dp = 2.dp
): Modifier = if (focused) border(width = width, color = color, shape = shape) else this
