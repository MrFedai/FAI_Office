/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import org.faioffice.app.pdf.PageInput
import org.faioffice.app.pdf.PdfViewStatus
import org.faioffice.app.pdf.parsePageInput
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.action_cancel
import org.faioffice.app.resources.action_close
import org.faioffice.app.resources.info_unknown
import org.faioffice.app.resources.viewer_doc_author
import org.faioffice.app.resources.viewer_doc_info
import org.faioffice.app.resources.viewer_doc_none
import org.faioffice.app.resources.viewer_doc_pages
import org.faioffice.app.resources.viewer_doc_password
import org.faioffice.app.resources.viewer_doc_protection
import org.faioffice.app.resources.viewer_doc_title
import org.faioffice.app.resources.viewer_doc_version
import org.faioffice.app.resources.viewer_goto_action
import org.faioffice.app.resources.viewer_goto_invalid
import org.faioffice.app.resources.viewer_goto_label
import org.faioffice.app.resources.viewer_goto_title
import org.faioffice.app.resources.viewer_link_body
import org.faioffice.app.resources.viewer_link_open
import org.faioffice.app.resources.viewer_link_title
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.IconButton
import org.faioffice.app.shell.PrimaryButton
import org.faioffice.app.shell.SecondaryButton
import org.faioffice.app.shell.ShellLayout
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.faioffice.engines.pdf.PdfMetadata
import org.jetbrains.compose.resources.stringResource

/** The viewer's dialogs (P4.4b). */
sealed interface ViewerDialog {
    data object GoToPage : ViewerDialog

    data object DocumentInfo : ViewerDialog

    /** "Open this link?" for [uri] (a web or mail address from the document). */
    data class ExternalLink(
        val uri: String,
    ) : ViewerDialog
}

/**
 * Frame of a viewer dialog (TEMEL 5 form / modal; DESIGN.md section 6, "PDF viewer dialogs"): a floating `surface`
 * card with a `border2` line and the floating shadow, radius `modal`; a bottom sheet on a phone (full width, above the
 * keyboard and the navigation bar), centred and up to `dialogNarrow` wide elsewhere. Title (`cardTitle`) and ✕ in the
 * header, then [content], then [actions] at the end. A click beside it, ✕, Esc and back close it ([dismiss]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ViewerDialogFrame(
    layout: ShellLayout,
    title: String,
    dismiss: () -> Unit,
    actions: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = FaiTheme.colors
    val phone = layout == ShellLayout.Phone
    val radius = FaiRadius.modal
    val shape = if (phone) RoundedCornerShape(topStart = radius, topEnd = radius) else RoundedCornerShape(radius)
    val width = if (phone) Modifier.fillMaxWidth() else Modifier.widthIn(max = FaiSize.dialogNarrow).fillMaxWidth()
    val outside = remember { MutableInteractionSource() }
    val inside = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxSize()
            .clickable(outside, null, onClick = dismiss)
            .windowInsetsPadding(WindowInsets.ime)
            .then(if (phone) Modifier else Modifier.padding(FaiSpace.pagePadX)),
        contentAlignment = if (phone) Alignment.BottomCenter else Alignment.Center,
    ) {
        Column(
            Modifier
                .then(width)
                .shadow(FaiSpace.s8, shape)
                .background(colors.surface, shape)
                .border(FaiSize.border, colors.border2, shape)
                // A click on the card stays on the card.
                .clickable(inside, null, onClick = {})
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .verticalScroll(rememberScrollState())
                .padding(start = FaiSpace.cardPad, end = FaiSpace.s8, top = FaiSpace.s8, bottom = FaiSpace.cardPad),
            verticalArrangement = Arrangement.spacedBy(FaiSpace.s12),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    title,
                    style = FaiTheme.type.cardTitle.copy(color = colors.text),
                    modifier = Modifier.weight(1f),
                )
                IconButton(FaiIcons.x, stringResource(Res.string.action_close), layout.controlHeight, onClick = dismiss)
            }
            Column(
                Modifier.padding(end = FaiSpace.s8),
                verticalArrangement = Arrangement.spacedBy(FaiSpace.s12),
            ) {
                content()
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = FaiSpace.s4),
                    horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(FaiSpace.s8),
                ) { actions() }
            }
        }
    }
}

/**
 * Go to page: "Page number (1–n)" (`small`, `muted`), a number field (control height, `input` fill, `border2` line,
 * `primary` focused, `neg` after an invalid value) holding the current page, "Enter a number from 1 to n." in `neg`
 * with its sign after an invalid Go, then Cancel and Go (primary, disabled while empty). Enter goes.
 */
@Composable
internal fun GoToPageDialog(
    layout: ShellLayout,
    current: Int,
    pageCount: Int,
    goTo: (Int) -> Unit,
    dismiss: () -> Unit,
    typed: String? = null,
    checked: Boolean = false,
) {
    val colors = FaiTheme.colors
    var text by remember { mutableStateOf(typed ?: (current + 1).toString()) }
    var invalid by remember { mutableStateOf(checked && parsePageInput(text, pageCount) == PageInput.Invalid) }
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val submit: (() -> Unit)? =
        if (text.isBlank()) {
            null
        } else {
            {
                when (val input = parsePageInput(text, pageCount)) {
                    is PageInput.Valid -> goTo(input.index)
                    PageInput.Invalid -> invalid = true
                }
            }
        }
    val count = pageCount.toString()
    val label = stringResource(Res.string.viewer_goto_label, count)
    ViewerDialogFrame(
        layout,
        stringResource(Res.string.viewer_goto_title),
        dismiss,
        actions = {
            SecondaryButton(stringResource(Res.string.action_cancel), null, layout.controlHeight, dismiss)
            PrimaryButton(stringResource(Res.string.viewer_goto_action), null, layout.controlHeight, submit)
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FaiSpace.s6)) {
            BasicText(label, style = FaiTheme.type.small.copy(color = colors.muted))
            val shape = RoundedCornerShape(FaiRadius.control)
            BasicTextField(
                value = text,
                onValueChange = {
                    text = it
                    invalid = false
                },
                singleLine = true,
                textStyle = FaiTheme.type.number.copy(color = colors.text),
                cursorBrush = SolidColor(colors.text),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit?.invoke() }),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onFocusChanged { focused = it.isFocused }
                        .onPreviewKeyEvent { event ->
                            val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
                            if (enter && event.type == KeyEventType.KeyDown) submit?.invoke()
                            enter
                        }.semantics { contentDescription = label },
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
            if (invalid) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FaiSpace.s6),
                ) {
                    FaiIcon(FaiIcons.circleAlert, colors.neg, size = FaiSize.iconSmall)
                    BasicText(
                        stringResource(Res.string.viewer_goto_invalid, count),
                        style = FaiTheme.type.small.copy(color = colors.neg),
                    )
                }
            }
        }
    }
}

/**
 * Document information: label / value rows (label `small` `muted` in the `detailLabel` column, value `body` `text`,
 * numbers in Mono): title, author, pages, PDF version, protection; Close.
 */
@Composable
internal fun DocumentInfoDialog(
    layout: ShellLayout,
    ready: PdfViewStatus.Ready,
    dismiss: () -> Unit,
) {
    val unknown = stringResource(Res.string.info_unknown)
    val meta: PdfMetadata? = ready.metadata
    val protection =
        stringResource(if (ready.passwordProtected) Res.string.viewer_doc_password else Res.string.viewer_doc_none)
    ViewerDialogFrame(
        layout,
        stringResource(Res.string.viewer_doc_info),
        dismiss,
        actions = { SecondaryButton(stringResource(Res.string.action_close), null, layout.controlHeight, dismiss) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FaiSpace.s8)) {
            InfoRow(stringResource(Res.string.viewer_doc_title), meta?.title.orIfBlank(unknown), layout)
            InfoRow(stringResource(Res.string.viewer_doc_author), meta?.author.orIfBlank(unknown), layout)
            InfoRow(stringResource(Res.string.viewer_doc_pages), ready.pageSizes.size.toString(), layout, number = true)
            val version = meta?.version
            InfoRow(stringResource(Res.string.viewer_doc_version), version.orIfBlank(unknown), layout, version != null)
            InfoRow(stringResource(Res.string.viewer_doc_protection), protection, layout)
        }
    }
}

private fun String?.orIfBlank(fallback: String): String = this?.takeIf { it.isNotBlank() } ?: fallback

@Composable
private fun InfoRow(
    label: String,
    value: String,
    layout: ShellLayout,
    number: Boolean = false,
) {
    val colors = FaiTheme.colors
    val body = if (layout == ShellLayout.Phone) FaiTheme.type.bodyMobile else FaiTheme.type.body
    Row(horizontalArrangement = Arrangement.spacedBy(FaiSpace.s12)) {
        BasicText(
            label,
            style = FaiTheme.type.small.copy(color = colors.muted),
            modifier = Modifier.width(FaiSize.detailLabel).padding(top = FaiSpace.s2),
        )
        BasicText(
            value,
            style = (if (number) FaiTheme.type.number else body).copy(color = colors.text),
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * "Open this link?": the sentence (`text2`), the whole address in Mono on `surface2` (radius `control`, wraps), then
 * Cancel and Open link (primary, `external-link`). The app opens nothing itself: the platform's browser or mail app
 * does, after this yes.
 */
@Composable
internal fun ExternalLinkDialog(
    layout: ShellLayout,
    uri: String,
    open: () -> Unit,
    dismiss: () -> Unit,
) {
    val colors = FaiTheme.colors
    val body = if (layout == ShellLayout.Phone) FaiTheme.type.bodyMobile else FaiTheme.type.body
    ViewerDialogFrame(
        layout,
        stringResource(Res.string.viewer_link_title),
        dismiss,
        actions = {
            SecondaryButton(stringResource(Res.string.action_cancel), null, layout.controlHeight, dismiss)
            val label = stringResource(Res.string.viewer_link_open)
            PrimaryButton(label, FaiIcons.externalLink, layout.controlHeight, open)
        },
    ) {
        BasicText(stringResource(Res.string.viewer_link_body), style = body.copy(color = colors.text2))
        BasicText(
            uri,
            style = FaiTheme.type.number.copy(color = colors.text),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(colors.surface2, RoundedCornerShape(FaiRadius.control))
                    .padding(horizontal = FaiSpace.s12, vertical = FaiSpace.s8),
        )
    }
}
