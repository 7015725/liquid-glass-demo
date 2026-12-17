// Adapted from Kyant0/AndroidLiquidGlass (Apache-2.0): components/LiquidBottomTab.kt
package com.flowglass.demo.liquid

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule

internal val LocalLiquidBottomTabScale =
    staticCompositionLocalOf { { 1f } }
internal val LocalLiquidBottomTabDecorative = staticCompositionLocalOf { false }

@Composable
fun RowScope.LiquidBottomTab(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    reselectActionLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val scale = LocalLiquidBottomTabScale.current
    val selection = if (LocalLiquidBottomTabDecorative.current) Modifier else {
        val selectable = Modifier.selectable(
            selected = selected,
            interactionSource = null,
            indication = null,
            role = Role.Tab,
            onClick = onClick,
        )
        // Android omits ACTION_CLICK on a selected Tab, even when touch can reselect it.
        if (selected && reselectActionLabel != null) {
            selectable.semantics {
                customActions = listOf(CustomAccessibilityAction(reselectActionLabel) {
                    onClick()
                    true
                })
            }
        } else selectable
    }
    Column(
        modifier
            .clip(Capsule())
            .then(selection)
            .heightIn(min = 56.dp)
            .weight(1f)
            .graphicsLayer {
                val scale = scale()
                scaleX = scale
                scaleY = scale
            },
        verticalArrangement = Arrangement.spacedBy(2f.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content
    )
}
