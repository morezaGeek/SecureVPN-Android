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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.vpnapp.ui.theme.CurrentAccent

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
    return this
        .then(
            if (focused) {
                Modifier
                    .background(CurrentAccent.copy(alpha = 0.14f), focusShape)
                    .border(2.dp, CurrentAccent, focusShape)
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
