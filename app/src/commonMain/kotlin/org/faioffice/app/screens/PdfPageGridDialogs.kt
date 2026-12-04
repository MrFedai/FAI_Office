/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import org.faioffice.app.pdf.PdfPageGridModel
import org.faioffice.app.pdf.parseSplitRanges
import org.faioffice.app.pdf.splitEvery
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.action_cancel
import org.faioffice.app.resources.grid_count
import org.faioffice.app.resources.grid_discard
import org.faioffice.app.resources.grid_discard_body
import org.faioffice.app.resources.grid_discard_title
import org.faioffice.app.resources.grid_merge_action
import org.faioffice.app.resources.grid_merge_after
import org.faioffice.app.resources.grid_merge_end
import org.faioffice.app.resources.grid_merge_title
import org.faioffice.app.resources.grid_move_down
import org.faioffice.app.resources.grid_move_up
import org.faioffice.app.resources.grid_split_action
import org.faioffice.app.resources.grid_split_every
import org.faioffice.app.resources.grid_split_every_invalid
import org.faioffice.app.resources.grid_split_every_label
import org.faioffice.app.resources.grid_split_ranges
import org.faioffice.app.resources.grid_split_ranges_invalid
import org.faioffice.app.resources.grid_split_ranges_label
import org.faioffice.app.resources.grid_split_result
import org.faioffice.app.resources.grid_split_title
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.FilterChip
import org.faioffice.app.shell.IconButton
import org.faioffice.app.shell.PrimaryButton
import org.faioffice.app.shell.SecondaryButton
import org.faioffice.app.shell.ShellLayout
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.jetbrains.compose.resources.stringResource

/** "Discard the page changes?" before an edited grid closes: Cancel, Discard (the open file stays as it is). */
@Composable
internal fun DiscardDialog(
    layout: ShellLayout,
    dismiss: () -> Unit,
    discard: () -> Unit,
) {
    ViewerDialogFrame(
        layout,
        stringResource(Res.string.grid_discard_title),
        dismiss,
        actions = {
            SecondaryButton(stringResource(Res.string.action_cancel), null, layout.controlHeight, dismiss)
            PrimaryButton(stringResource(Res.string.grid_discard), FaiIcons.trash, layout.controlHeight, discard)
        },
    ) {
        BasicText(
            stringResource(Res.string.grid_discard_body),
            style = FaiTheme.type.body.copy(color = FaiTheme.colors.text2),
        )
    }
}

/**
 * Merge order: where the files go ("after page n" / "at the end", `text2`), then one row per picked file in insertion
 * order: its place (`numberSmall`, `muted`), its name (`body`, `text`, up to two lines), its page count (`numberSmall`,
 * `text2`) and Move up / Move down. Cancel closes the picked files again; Insert (primary) adds their pages.
 */
@Composable
internal fun MergeDialog(
    layout: ShellLayout,
    model: PdfPageGridModel,
    done: (insert: Boolean) -> Unit,
) {
    val colors = FaiTheme.colors
    val edits = model.edits
    val target = layout.controlHeight
    val where =
        if (edits.selection.isEmpty()) {
            stringResource(Res.string.grid_merge_end)
        } else {
            stringResource(Res.string.grid_merge_after, edits.insertPosition.toString())
        }
    ViewerDialogFrame(
        layout,
        stringResource(Res.string.grid_merge_title),
        { done(false) },
        actions = {
            SecondaryButton(stringResource(Res.string.action_cancel), null, target, { done(false) })
            PrimaryButton(stringResource(Res.string.grid_merge_action), FaiIcons.filePlus, target) { done(true) }
        },
    ) {
        BasicText(where, style = FaiTheme.type.body.copy(color = colors.text2))
        Column(verticalArrangement = Arrangement.spacedBy(FaiSpace.s4)) {
            val files = model.pending
            files.forEachIndexed { index, file ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = target)
                        .background(colors.surface2, RoundedCornerShape(FaiRadius.control))
                        .padding(start = FaiSpace.s12, end = FaiSpace.s4),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
                ) {
                    BasicText((index + 1).toString(), style = FaiTheme.type.numberSmall.copy(color = colors.muted))
                    BasicText(
                        file.source.name,
                        style = FaiTheme.type.body.copy(color = colors.text),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(vertical = FaiSpace.s6),
                    )
                    val pages = file.source.sizes.size
                    BasicText(
                        stringResource(Res.string.grid_count, pages.toString()),
                        style = FaiTheme.type.numberSmall.copy(color = colors.text2),
                        maxLines = 1,
                    )
                    val up = stringResource(Res.string.grid_move_up)
                    val down = stringResource(Res.string.grid_move_down)
                    IconButton(FaiIcons.arrowUp, up, target, enabled = index > 0) {
                        model.movePending(index, index - 1)
                    }
                    IconButton(FaiIcons.arrowDown, down, target, enabled = index < files.size - 1) {
                        model.movePending(index, index + 1)
                    }
                }
            }
        }
    }
}

/**
 * Split: two chips (Page ranges, Every n pages), the field for the chosen way (`small` `muted` label, Mono field as in
 * Go to page), "Makes k new files" (`text2`) while the input is valid, or the reason in `neg` with its sign; Cancel
 * and Split (primary, disabled while the input is not valid).
 */
@Composable
internal fun SplitDialog(
    layout: ShellLayout,
    pageCount: Int,
    typed: String?,
    dismiss: () -> Unit,
    split: (List<IntRange>) -> Unit,
) {
    val colors = FaiTheme.colors
    var everyMode by remember { mutableStateOf(false) }
    var rangesText by remember { mutableStateOf(typed.orEmpty()) }
    var everyText by remember { mutableStateOf(maxOf(1, pageCount / 2).toString()) }
    val text = if (everyMode) everyText else rangesText
    val parts =
        if (everyMode) {
            everyText.trim().toIntOrNull()?.let { splitEvery(it, pageCount) }
        } else {
            parseSplitRanges(rangesText, pageCount)
        }
    val count = pageCount.toString()
    val submit: (() -> Unit)? = parts?.let { { split(it) } }
    ViewerDialogFrame(
        layout,
        stringResource(Res.string.grid_split_title),
        dismiss,
        actions = {
            SecondaryButton(stringResource(Res.string.action_cancel), null, layout.controlHeight, dismiss)
            PrimaryButton(stringResource(Res.string.grid_split_action), FaiIcons.scissors, layout.controlHeight, submit)
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(FaiSpace.s6)) {
            FilterChip(stringResource(Res.string.grid_split_ranges), !everyMode, layout.controlHeight) {
                everyMode = false
            }
            FilterChip(stringResource(Res.string.grid_split_every), everyMode, layout.controlHeight) {
                everyMode = true
            }
        }
        val labelRes = if (everyMode) Res.string.grid_split_every_label else Res.string.grid_split_ranges_label
        val label = stringResource(labelRes, count)
        val invalid = text.isNotBlank() && parts == null
        Column(verticalArrangement = Arrangement.spacedBy(FaiSpace.s6)) {
            BasicText(label, style = FaiTheme.type.small.copy(color = colors.muted))
            GridField(
                text,
                { if (everyMode) everyText = it else rangesText = it },
                label,
                invalid,
                layout,
                number = everyMode,
            )
            when {
                invalid -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s6),
                    ) {
                        FaiIcon(FaiIcons.circleAlert, colors.neg, size = FaiSize.iconSmall)
                        val reason =
                            if (everyMode) Res.string.grid_split_every_invalid else Res.string.grid_split_ranges_invalid
                        BasicText(stringResource(reason, count), style = FaiTheme.type.small.copy(color = colors.neg))
                    }
                }

                parts != null -> {
                    BasicText(
                        stringResource(Res.string.grid_split_result, parts.size.toString()),
                        style = FaiTheme.type.small.copy(color = colors.text2),
                    )
                }
            }
        }
    }
}

/** One-line field of the grid's dialogs: control height, `input`, `border2` line, `primary` focused, `neg` invalid. */
@Composable
private fun GridField(
    text: String,
    change: (String) -> Unit,
    label: String,
    invalid: Boolean,
    layout: ShellLayout,
    number: Boolean,
) {
    val colors = FaiTheme.colors
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val shape = RoundedCornerShape(FaiRadius.control)
    val style: TextStyle = FaiTheme.type.number.copy(color = colors.text)
    BasicTextField(
        value = text,
        onValueChange = change,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(colors.text),
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text),
        modifier =
            Modifier
                .fillMaxWidth()
                .focusRequester(focus)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label },
        decorationBox = { field ->
            val line =
                when {
                    invalid -> colors.neg
                    focused -> colors.primary
                    else -> colors.border2
                }
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = layout.controlHeight)
                    .background(colors.input, shape)
                    .border(FaiSize.border, line, shape)
                    .padding(horizontal = FaiSpace.s12),
                contentAlignment = Alignment.CenterStart,
            ) { field() }
        },
    )
}
