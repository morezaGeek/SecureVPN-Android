package com.vpnapp.ui.tv

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vpnapp.ui.theme.CurrentAccent
import com.vpnapp.ui.theme.isAppInDarkTheme

object TvSupport {
    /**
     * Pure predicate so TV detection logic can be unit-tested without an Android runtime.
     */
    fun isTelevision(uiModeType: Int, hasLeanbackFeature: Boolean): Boolean =
        uiModeType == Configuration.UI_MODE_TYPE_TELEVISION || hasLeanbackFeature

    /**
     * QR scanning is never practical on television devices, even when a TV box advertises
     * external/USB camera capability.
     */
    fun supportsQrScanner(hasCameraFeature: Boolean, isTelevision: Boolean): Boolean =
        hasCameraFeature && !isTelevision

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

    fun canScanQr(context: Context): Boolean =
        supportsQrScanner(hasCameraFeature(context), isTelevisionDevice(context))

    /**
     * Launcher categories inspected by Split Tunneling so both mobile and Google TV apps appear.
     */
    fun launcherCategories(): List<String> = listOf(
        Intent.CATEGORY_LAUNCHER,
        Intent.CATEGORY_LEANBACK_LAUNCHER
    )

    enum class TextFieldKeyAction {
        NONE,
        MOVE_DOWN,
        MOVE_UP,
        SUBMIT,
        SHOW_KEYBOARD,
        CONSUME_ONLY
    }

    /**
     * Pure key-routing decision for single-line Compose TextFields on Android TV so D-pad Up/Down
     * always escape the field instead of getting trapped inside it.
     */
    fun resolveTextFieldKeyAction(
        key: Key,
        type: KeyEventType,
        hasSubmitHandler: Boolean
    ): TextFieldKeyAction = when (key) {
        Key.DirectionDown -> if (type == KeyEventType.KeyDown) TextFieldKeyAction.MOVE_DOWN else TextFieldKeyAction.CONSUME_ONLY
        Key.DirectionUp -> if (type == KeyEventType.KeyDown) TextFieldKeyAction.MOVE_UP else TextFieldKeyAction.CONSUME_ONLY
        Key.Enter, Key.NumPadEnter -> when (type) {
            KeyEventType.KeyDown -> TextFieldKeyAction.CONSUME_ONLY
            KeyEventType.KeyUp -> if (hasSubmitHandler) TextFieldKeyAction.SUBMIT else TextFieldKeyAction.MOVE_DOWN
            else -> TextFieldKeyAction.NONE
        }
        Key.DirectionCenter -> if (type == KeyEventType.KeyUp) TextFieldKeyAction.SHOW_KEYBOARD else TextFieldKeyAction.NONE
        else -> TextFieldKeyAction.NONE
    }
}

@Composable
fun rememberIsTv(): Boolean {
    val context = LocalContext.current
    return remember(context) { TvSupport.isTelevisionDevice(context) }
}

@Composable
fun rememberHasCamera(): Boolean {
    val context = LocalContext.current
    return remember(context) { TvSupport.canScanQr(context) }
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

/**
 * Adds an unmistakable high-contrast focus ring and gentle scale when a Material 3 control
 * receives D-pad/keyboard focus. Uses onFocusChanged (not focusable) so it observes the
 * control's own focus target without creating duplicate D-pad stops.
 */
fun Modifier.tvFocusHighlight(
    shape: Shape = RoundedCornerShape(20.dp),
    focusedScale: Float = 1.04f,
    borderWidth: Dp = 3.dp
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val dark = isAppInDarkTheme()
    val scale by animateFloatAsState(
        targetValue = if (focused) focusedScale else 1f,
        animationSpec = tween(100),
        label = "tvFocusScale"
    )
    val ringColor = if (dark) Color(0xFFFFFFFF) else Color(0xFF0D47A1)
    val tintColor = if (dark) CurrentAccent.copy(alpha = 0.20f) else Color(0xFF1565C0).copy(alpha = 0.14f)
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .onFocusChanged { focused = it.isFocused }
        .then(
            if (focused) {
                Modifier
                    .background(tintColor, shape)
                    .border(borderWidth, ringColor, shape)
            } else {
                Modifier
            }
        )
}

/**
 * Prevents Android TV D-pad focus traps inside Compose TextFields:
 * - D-pad Up / Down immediately moves focus out of the text field to adjacent fields/buttons.
 * - Enter submits (or advances focus down if no submit handler is supplied) instead of inserting newlines.
 * - Remote OK (DirectionCenter) re-opens the soft keyboard if it was dismissed with Back.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.tvTextFieldNavigation(
    focusManager: FocusManager? = null,
    onMoveDown: (() -> Unit)? = null,
    onMoveUp: (() -> Unit)? = null,
    onSubmit: (() -> Unit)? = null
): Modifier = composed {
    val resolvedFocusManager = focusManager ?: LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    this.onPreviewKeyEvent { event ->
        when (TvSupport.resolveTextFieldKeyAction(event.key, event.type, onSubmit != null)) {
            TvSupport.TextFieldKeyAction.MOVE_DOWN -> {
                keyboardController?.hide()
                if (onMoveDown != null) onMoveDown()
                else resolvedFocusManager.moveFocus(FocusDirection.Down)
                true
            }
            TvSupport.TextFieldKeyAction.MOVE_UP -> {
                keyboardController?.hide()
                if (onMoveUp != null) onMoveUp()
                else resolvedFocusManager.moveFocus(FocusDirection.Up)
                true
            }
            TvSupport.TextFieldKeyAction.SUBMIT -> {
                keyboardController?.hide()
                onSubmit?.invoke()
                true
            }
            TvSupport.TextFieldKeyAction.SHOW_KEYBOARD -> {
                keyboardController?.show()
                false
            }
            TvSupport.TextFieldKeyAction.CONSUME_ONLY -> true
            TvSupport.TextFieldKeyAction.NONE -> false
        }
    }
}
