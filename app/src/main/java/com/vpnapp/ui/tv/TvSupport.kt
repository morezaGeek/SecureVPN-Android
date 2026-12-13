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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlinx.coroutines.delay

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
        Key.DirectionCenter -> when (type) {
            KeyEventType.KeyDown -> TextFieldKeyAction.CONSUME_ONLY
            KeyEventType.KeyUp -> TextFieldKeyAction.SHOW_KEYBOARD
            else -> TextFieldKeyAction.NONE
        }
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
 * receives D-pad/keyboard focus. Draws the outline AFTER content via drawWithContent so
 * opaque filled Buttons never cover the focus border, and uses onFocusChanged (not focusable)
 * so it observes the control's own focus target without creating duplicate D-pad stops.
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
    val outerGlow = if (dark) CurrentAccent.copy(alpha = 0.16f) else Color(0xFF1565C0).copy(alpha = 0.14f)
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .onFocusChanged { focused = it.isFocused }
        .drawWithContent {
            drawContent()
            if (focused) {
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline = outline, color = outerGlow)
                drawOutline(
                    outline = outline,
                    color = ringColor,
                    style = Stroke(width = borderWidth.toPx())
                )
            }
        }
}

/**
 * On Android TV, Compose 1.5 TextFields automatically open Gboard TV the instant D-pad focus lands
 * on them, hijacking D-pad Up/Down while scrolling past text inputs (e.g. Tunnel DNS, Tunnel MTU,
 * Split Tunnel search, or URL/Name fields). Keeping `readOnly = true` on TV until the user presses
 * OK (DirectionCenter) or clicks the field keeps D-pad navigation smooth and trap-free while
 * opening the soft keyboard immediately on demand.
 */
@Stable
class TvTextFieldEditState internal constructor(
    val isTv: Boolean,
    val focusRequester: FocusRequester,
    val interactionSource: MutableInteractionSource,
    private val isEditingState: MutableState<Boolean>,
    private val pendingEditFocusState: MutableState<Boolean>
) {
    val isEditing: Boolean get() = !isTv || isEditingState.value
    val readOnly: Boolean get() = isTv && !isEditingState.value

    fun beginEdit() {
        if (!isTv || isEditingState.value) return
        pendingEditFocusState.value = true
        isEditingState.value = true
    }

    fun endEdit() {
        if (!isTv) return
        pendingEditFocusState.value = false
        isEditingState.value = false
    }

    internal fun onFocusChanged(focused: Boolean) {
        if (!focused && !pendingEditFocusState.value) {
            isEditingState.value = false
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun rememberTvTextFieldEditState(
    focusRequester: FocusRequester = remember { FocusRequester() }
): TvTextFieldEditState {
    val isTv = rememberIsTv()
    val interactionSource = remember { MutableInteractionSource() }
    val isEditingState = remember(isTv) { mutableStateOf(!isTv) }
    val pendingEditFocusState = remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val state = remember(isTv, focusRequester, interactionSource) {
        TvTextFieldEditState(
            isTv = isTv,
            focusRequester = focusRequester,
            interactionSource = interactionSource,
            isEditingState = isEditingState,
            pendingEditFocusState = pendingEditFocusState
        )
    }

    LaunchedEffect(interactionSource, isTv) {
        if (!isTv) return@LaunchedEffect
        interactionSource.interactions.collect { interaction ->
            if (interaction is PressInteraction.Release) {
                state.beginEdit()
            }
        }
    }

    LaunchedEffect(pendingEditFocusState.value) {
        if (pendingEditFocusState.value) {
            focusManager.clearFocus(force = true)
            delay(32)
            runCatching { focusRequester.requestFocus() }
            keyboardController?.show()
            pendingEditFocusState.value = false
        }
    }

    return state
}

/**
 * Prevents Android TV D-pad focus traps inside Compose TextFields:
 * - When paired with [TvTextFieldEditState], D-pad focus passes across text fields without
 *   auto-opening Gboard TV; pressing OK (DirectionCenter) opens the keyboard on demand.
 * - D-pad Up / Down immediately exits edit mode, hides the keyboard, and moves focus out.
 * - Enter submits (or advances focus down if no submit handler is supplied) instead of inserting newlines.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.tvTextFieldNavigation(
    focusManager: FocusManager? = null,
    editState: TvTextFieldEditState? = null,
    onMoveDown: (() -> Unit)? = null,
    onMoveUp: (() -> Unit)? = null,
    onSubmit: (() -> Unit)? = null
): Modifier = composed {
    val resolvedFocusManager = focusManager ?: LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    this
        .onFocusChanged { editState?.onFocusChanged(it.isFocused) }
        .onPreviewKeyEvent { event ->
            when (TvSupport.resolveTextFieldKeyAction(event.key, event.type, onSubmit != null)) {
                TvSupport.TextFieldKeyAction.MOVE_DOWN -> {
                    editState?.endEdit()
                    keyboardController?.hide()
                    if (onMoveDown != null) onMoveDown()
                    else resolvedFocusManager.moveFocus(FocusDirection.Down)
                    true
                }
                TvSupport.TextFieldKeyAction.MOVE_UP -> {
                    editState?.endEdit()
                    keyboardController?.hide()
                    if (onMoveUp != null) onMoveUp()
                    else resolvedFocusManager.moveFocus(FocusDirection.Up)
                    true
                }
                TvSupport.TextFieldKeyAction.SUBMIT -> {
                    editState?.endEdit()
                    keyboardController?.hide()
                    onSubmit?.invoke()
                    true
                }
                TvSupport.TextFieldKeyAction.SHOW_KEYBOARD -> {
                    if (editState != null && editState.readOnly) {
                        editState.beginEdit()
                        true
                    } else {
                        keyboardController?.show()
                        false
                    }
                }
                TvSupport.TextFieldKeyAction.CONSUME_ONLY -> true
                TvSupport.TextFieldKeyAction.NONE -> false
            }
        }
}
