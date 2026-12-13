package com.vpnapp.ui.components

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.vpnapp.ui.theme.CurrentAccent
import com.vpnapp.ui.theme.isAppInDarkTheme

/**
 * Explicit indication overload supports the current Material theme's legacy ripple on newer Foundation,
 * while also rendering a clear D-pad focus indicator for Android TV / Google TV and keyboard navigation.
 */
@Composable
fun Modifier.appClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    focusShape: Shape = RoundedCornerShape(12.dp),
    onClick: () -> Unit
): Modifier {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val dark = isAppInDarkTheme()
    val ringColor = if (dark) Color.White else Color(0xFF0D47A1)
    val fillColor = if (dark) CurrentAccent.copy(alpha = 0.22f) else Color(0xFF1565C0).copy(alpha = 0.14f)
    return this
        .then(
            if (focused) {
                Modifier
                    .background(fillColor, focusShape)
                    .border(3.dp, ringColor, focusShape)
            } else {
                Modifier
            }
        )
        .clickable(
            interactionSource = interactionSource,
            indication = LocalIndication.current,
            enabled = enabled,
            onClickLabel = onClickLabel,
            onClick = onClick
        )
}
