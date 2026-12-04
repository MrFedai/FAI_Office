/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme

/** One entry of a [MenuButton]: icon, label and what it does. */
class MenuItem(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

/**
 * Icon button that opens a menu below its end edge (DESIGN.md section 6, viewer chrome): a floating `surface` panel
 * with a `border2` line, radius `card`, the floating shadow, as wide as its longest entry; rows at [touchTarget]
 * height with icon (`iconSmall`, `text2`) and label (`button`, `text`), `surface2` on hover. Focus moves into the
 * menu when it opens, Up / Down move between rows, Esc or a click outside closes it.
 */
@Composable
fun MenuButton(
    icon: ImageVector,
    label: String,
    touchTarget: Dp,
    items: List<MenuItem>,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(icon, label, touchTarget, selected = open) { open = true }
        if (open) {
            val below = with(LocalDensity.current) { (touchTarget + FaiSpace.s4).roundToPx() }
            Popup(
                alignment = Alignment.TopEnd,
                offset = IntOffset(0, below),
                onDismissRequest = { open = false },
                properties = PopupProperties(focusable = true),
            ) {
                MenuPanel(items, touchTarget) { open = false }
            }
        }
    }
}

@Composable
private fun MenuPanel(
    items: List<MenuItem>,
    rowHeight: Dp,
    close: () -> Unit,
) {
    val colors = FaiTheme.colors
    val shape = RoundedCornerShape(FaiRadius.card)
    val first = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { first.requestFocus() }
    Column(
        Modifier
            .width(IntrinsicSize.Max)
            .shadow(FaiSpace.s8, shape)
            .background(colors.surface, shape)
            .border(FaiSize.border, colors.border2, shape)
            .padding(vertical = FaiSpace.s4)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> {
                        focus.moveFocus(FocusDirection.Next)
                    }

                    Key.DirectionUp -> {
                        focus.moveFocus(FocusDirection.Previous)
                    }

                    Key.Escape -> {
                        close()
                        true
                    }

                    else -> {
                        false
                    }
                }
            },
    ) {
        items.forEachIndexed { index, item ->
            MenuRow(item, rowHeight, if (index == 0) Modifier.focusRequester(first) else Modifier) {
                close()
                item.onClick()
            }
        }
    }
}

@Composable
private fun MenuRow(
    item: MenuItem,
    height: Dp,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val interaction = rememberInteraction()
    val colors = FaiTheme.colors
    val shape = RoundedCornerShape(FaiRadius.control)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .padding(horizontal = FaiSpace.s4)
            .focusRing(interaction, shape)
            .background(if (interaction.hovered) colors.surface2 else Color.Transparent, shape)
            .activateOnKeys(onClick)
            .clickable(interaction.source, null, role = Role.Button, onClick = onClick)
            .padding(horizontal = FaiSpace.s12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s10),
    ) {
        FaiIcon(item.icon, colors.text2, size = FaiSize.iconSmall)
        BasicText(item.label, style = FaiTheme.type.button.copy(color = colors.text), maxLines = 1)
    }
}
