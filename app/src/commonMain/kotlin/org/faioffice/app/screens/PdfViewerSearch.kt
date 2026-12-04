/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.faioffice.app.pdf.PdfSearchState
import org.faioffice.app.pdf.PdfSelectionState
import org.faioffice.app.pdf.PdfViewStatus
import org.faioffice.app.pdf.PdfViewerState
import org.faioffice.app.pdf.reveal
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.viewer_copy
import org.faioffice.app.resources.viewer_no_text
import org.faioffice.app.resources.viewer_search_accents
import org.faioffice.app.resources.viewer_search_close
import org.faioffice.app.resources.viewer_search_count
import org.faioffice.app.resources.viewer_search_count_label
import org.faioffice.app.resources.viewer_search_count_more
import org.faioffice.app.resources.viewer_search_field
import org.faioffice.app.resources.viewer_search_next
import org.faioffice.app.resources.viewer_search_none
import org.faioffice.app.resources.viewer_search_previous
import org.faioffice.app.resources.viewer_search_searching
import org.faioffice.app.resources.viewer_select_page
import org.faioffice.app.resources.viewer_selection_clear
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.Hairline
import org.faioffice.app.shell.IconButton
import org.faioffice.app.shell.PrimaryButton
import org.faioffice.app.shell.SecondaryButton
import org.faioffice.app.shell.ShellLayout
import org.faioffice.app.shell.activateOnKeys
import org.faioffice.app.shell.focusRing
import org.faioffice.app.shell.rememberInteraction
import org.faioffice.app.theme.FaiMotion
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.jetbrains.compose.resources.stringResource

/*
 * Search bar, selection bar and the "No text on this page" notice of the PDF viewer (PHASE4_PLAN P4.5, DESIGN.md
 * section 6 "PDF search and selection"). They only show the state of PdfSearchState / PdfSelectionState.
 */

/** Quiet time after typing before the search starts again (each key would otherwise restart it). */
private const val TYPING_DELAY_MS = FaiMotion.STATE_MS.toLong()

/** Selection and search of one open document. */
internal class ViewerText(
    val selection: PdfSelectionState,
    val search: PdfSearchState,
) {
    /** Copies the selection to the clipboard (Copy, Ctrl + C); nothing without a selection. */
    fun copy(
        scope: CoroutineScope,
        clipboard: ClipboardManager,
    ) {
        if (!selection.hasSelection) return
        scope.launch {
            val text = selection.selectedText()
            if (text.isNotEmpty()) clipboard.setText(AnnotatedString(text))
        }
    }

    /** "No text on this page" for [page]: a selection gesture or the search found it without text. */
    fun noText(page: Int): Boolean = selection.noTextPage == page || (search.isOpen && page in search.noTextPages)
}

/**
 * The selection and search of [ready]'s document while its pages show ([canvas]): a found match scrolls into view,
 * leaving the viewer stops the search. [start] opens with a query or a selection (screenshots).
 */
@Composable
internal fun rememberViewerText(
    ready: PdfViewStatus.Ready?,
    canvas: PdfViewerState?,
    start: ViewerStart?,
): ViewerText? {
    val scope = rememberCoroutineScope()
    if (ready == null || canvas == null) return null
    val document = ready.document
    val text = remember(document) { ViewerText(PdfSelectionState(document, scope), PdfSearchState(document, scope)) }
    LaunchedEffect(text, canvas) {
        text.search.onReveal = { match -> match.rects.firstOrNull()?.let { canvas.reveal(match.page, it) } }
        start?.searchQuery?.let { query ->
            text.search.open()
            text.search.query = query
            text.search.search(canvas.currentPage)
        }
        start?.selection?.let { text.selection.show(it) }
    }
    DisposableEffect(text) { onDispose { text.search.close() } }
    return text
}

/**
 * What the text layer adds over the canvas: the floating search bar (wider layouts; on a phone it is docked under the
 * viewer bar), the selection bar while text is selected and "No text on this page" for the page in view.
 */
@Composable
internal fun BoxScope.ViewerTextOverlays(
    layout: ShellLayout,
    text: ViewerText,
    canvas: PdfViewerState,
) {
    val scope = rememberCoroutineScope()

    @Suppress("DEPRECATION") // LocalClipboard's ClipEntry has no common plain-text constructor yet
    val clipboard = LocalClipboardManager.current
    if (text.search.isOpen && layout != ShellLayout.Phone) {
        PdfSearchBar(layout, text.search, { canvas.currentPage }, text.search::close, Modifier.align(Alignment.TopEnd))
    }
    Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
        if (text.noText(canvas.currentPage)) PdfNoTextNotice()
        if (text.selection.hasSelection) {
            PdfSelectionBar(
                layout,
                copy = { text.copy(scope, clipboard) },
                selectPage = { text.selection.selectPage(canvas.currentPage) },
                clear = text.selection::clear,
            )
        }
    }
}

/**
 * The search bar. Phone: a strip under the viewer bar (`surface`, hairline below), the field over a second row with
 * the accents chip, the count, previous / next. Wider: a floating `surface` card at the top end of the canvas, up to
 * `dialogNarrow` wide, one row. The field takes the focus; Enter goes to the next match, Shift + Enter to the previous;
 * typing searches again after a short pause, from [fromPage] (the page in view). Esc, back and ✕ close it.
 */
@Composable
internal fun PdfSearchBar(
    layout: ShellLayout,
    search: PdfSearchState,
    fromPage: () -> Int,
    close: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = FaiTheme.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(search.query, search.ignoreAccents) {
        if (search.isCurrent()) return@LaunchedEffect
        delay(TYPING_DELAY_MS)
        search.search(fromPage())
    }
    val target = layout.controlHeight
    if (layout == ShellLayout.Phone) {
        Column(modifier.fillMaxWidth().background(colors.surface)) {
            Row(
                Modifier.fillMaxWidth().padding(start = FaiSpace.mobilePad, end = FaiSpace.s4, top = FaiSpace.s8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FaiSpace.s4),
            ) {
                SearchField(layout, search, focus, Modifier.weight(1f))
                IconButton(FaiIcons.x, stringResource(Res.string.viewer_search_close), target, onClick = close)
            }
            Row(
                Modifier.fillMaxWidth().padding(start = FaiSpace.mobilePad, end = FaiSpace.s4),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FaiSpace.s4),
            ) {
                AccentsChip(search, target)
                SearchCount(search, Modifier.weight(1f))
                StepButtons(search, target)
            }
            Hairline()
        }
    } else {
        val shape = RoundedCornerShape(FaiRadius.card)
        Column(
            modifier
                .padding(FaiSpace.s12)
                .widthIn(max = FaiSize.dialogNarrow)
                .fillMaxWidth()
                .shadow(FaiSpace.s8, shape)
                .background(colors.surface, shape)
                .border(FaiSize.border, colors.border2, shape)
                .padding(start = FaiSpace.s8, end = FaiSpace.s4, top = FaiSpace.s4, bottom = FaiSpace.s8),
            verticalArrangement = Arrangement.spacedBy(FaiSpace.s4),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FaiSpace.s4),
            ) {
                SearchField(layout, search, focus, Modifier.weight(1f))
                SearchCount(search, Modifier)
                StepButtons(search, target)
                IconButton(FaiIcons.x, stringResource(Res.string.viewer_search_close), target, onClick = close)
            }
            AccentsChip(search, target)
        }
    }
}

/** The query field: search sign, the typed text (`body`), the `input` fill and `primary` line while focused. */
@Composable
private fun SearchField(
    layout: ShellLayout,
    search: PdfSearchState,
    focus: FocusRequester,
    modifier: Modifier,
) {
    val colors = FaiTheme.colors
    val label = stringResource(Res.string.viewer_search_field)
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(FaiRadius.control)
    BasicTextField(
        value = search.query,
        onValueChange = { search.query = it },
        singleLine = true,
        textStyle = FaiTheme.type.body.copy(color = colors.text),
        cursorBrush = SolidColor(colors.text),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search.next() }),
        modifier =
            modifier
                .focusRequester(focus)
                .onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent { event ->
                    val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
                    if (enter && event.type == KeyEventType.KeyDown) {
                        if (event.isShiftPressed) search.previous() else search.next()
                    }
                    enter
                }.semantics { contentDescription = label },
        decorationBox = { inner ->
            Row(
                Modifier
                    .heightIn(min = layout.controlHeight)
                    .background(colors.input, shape)
                    .border(FaiSize.border, if (focused) colors.primary else colors.border2, shape)
                    .padding(horizontal = FaiSpace.s10),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
            ) {
                FaiIcon(FaiIcons.search, colors.muted, size = FaiSize.iconSmall)
                Box(Modifier.weight(1f)) {
                    if (search.query.isEmpty()) {
                        BasicText(label, style = FaiTheme.type.body.copy(color = colors.muted), maxLines = 1)
                    }
                    inner()
                }
            }
        },
    )
}

/**
 * "x / n" (`number`, Mono, `text2`; read out as "Match x of n"), "n+" when the search stopped at its limit,
 * "Searching…" before the first match, "No matches" (`small`, `text2`) once every page is searched; nothing while the
 * field is empty.
 */
@Composable
private fun SearchCount(
    search: PdfSearchState,
    modifier: Modifier,
) {
    val colors = FaiTheme.colors
    val count = search.matches.size
    val index = (search.currentIndex + 1).toString()
    val text: String?
    val spoken: String?
    when {
        count > 0 -> {
            val format = if (search.capped) Res.string.viewer_search_count_more else Res.string.viewer_search_count
            text = stringResource(format, index, count.toString())
            spoken = stringResource(Res.string.viewer_search_count_label, index, count.toString())
        }

        search.running -> {
            text = stringResource(Res.string.viewer_search_searching)
            spoken = text
        }

        search.isCurrent() && search.query.isNotBlank() -> {
            text = stringResource(Res.string.viewer_search_none)
            spoken = text
        }

        else -> {
            text = null
            spoken = null
        }
    }
    Box(modifier.padding(horizontal = FaiSpace.s6), contentAlignment = Alignment.CenterEnd) {
        if (text != null && spoken != null) {
            val style = if (count > 0) FaiTheme.type.number else FaiTheme.type.small
            BasicText(
                text,
                style = style.copy(color = colors.text2),
                maxLines = 1,
                modifier =
                    Modifier.semantics {
                        contentDescription = spoken
                        liveRegion = LiveRegionMode.Polite
                    },
            )
        }
    }
}

/** Previous (`arrow-up`) and next (`arrow-down`) match; disabled while there is none. */
@Composable
private fun StepButtons(
    search: PdfSearchState,
    target: Dp,
) {
    val some = search.matches.isNotEmpty()
    IconButton(FaiIcons.arrowUp, stringResource(Res.string.viewer_search_previous), target, enabled = some) {
        search.previous()
    }
    IconButton(FaiIcons.arrowDown, stringResource(Res.string.viewer_search_next), target, enabled = some) {
        search.next()
    }
}

/**
 * "Ignore accents": a chip with check box semantics (radius 999), `primarySoft` fill and `primaryInk` label when on,
 * a `border` outline and `text2` label when off, the check sign while on.
 */
@Composable
private fun AccentsChip(
    search: PdfSearchState,
    height: Dp,
) {
    val interaction = rememberInteraction()
    val shape = RoundedCornerShape(FaiRadius.chip)
    val colors = FaiTheme.colors
    val on = search.ignoreAccents
    val toggle = { search.ignoreAccents = !on }
    Row(
        Modifier
            .heightIn(min = height)
            .focusRing(interaction, shape)
            .background(
                when {
                    on -> colors.primarySoft
                    interaction.hovered -> colors.surface2
                    else -> colors.surface
                },
                shape,
            ).border(FaiSize.border, if (on) colors.primarySoft else colors.border, shape)
            .activateOnKeys(toggle)
            .toggleable(on, interaction.source, null, role = Role.Checkbox) { search.ignoreAccents = it }
            .padding(horizontal = FaiSpace.s12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s6),
    ) {
        if (on) FaiIcon(FaiIcons.circleCheck, colors.primaryInk, size = FaiSize.iconSmall)
        BasicText(
            stringResource(Res.string.viewer_search_accents),
            style = FaiTheme.type.button.copy(color = if (on) colors.primaryInk else colors.text2),
            maxLines = 1,
        )
    }
}

/**
 * Selection bar: a floating `surface` card (`border2` line, shadow 8, radius `card`) at the bottom centre of the
 * canvas, above the navigation bar: Copy (primary), Select page (secondary), ✕ clears the selection.
 */
@Composable
internal fun PdfSelectionBar(
    layout: ShellLayout,
    copy: () -> Unit,
    selectPage: () -> Unit,
    clear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = FaiTheme.colors
    val shape = RoundedCornerShape(FaiRadius.card)
    val target = layout.controlHeight
    Row(
        modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(FaiSpace.s12)
            .shadow(FaiSpace.s8, shape)
            .background(colors.surface, shape)
            .border(FaiSize.border, colors.border2, shape)
            .padding(FaiSpace.s4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s4),
    ) {
        PrimaryButton(stringResource(Res.string.viewer_copy), null, target, copy)
        SecondaryButton(stringResource(Res.string.viewer_select_page), null, target, selectPage)
        IconButton(FaiIcons.x, stringResource(Res.string.viewer_selection_clear), target, onClick = clear)
    }
}

/**
 * "No text on this page" (a scan without a text layer): a floating `surface` pill (`border2` line, shadow 8) with the
 * `info` sign and the sentence (`small`, `text2`), at the top centre of the canvas; read out politely.
 */
@Composable
internal fun PdfNoTextNotice(modifier: Modifier = Modifier) {
    val colors = FaiTheme.colors
    val shape = RoundedCornerShape(FaiRadius.chip)
    val text = stringResource(Res.string.viewer_no_text)
    Row(
        modifier
            .padding(FaiSpace.s12)
            .shadow(FaiSpace.s8, shape)
            .background(colors.surface, shape)
            .border(FaiSize.border, colors.border2, shape)
            .padding(horizontal = FaiSpace.s12, vertical = FaiSpace.s8)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
    ) {
        FaiIcon(FaiIcons.info, colors.text2, size = FaiSize.iconSmall)
        BasicText(text, style = FaiTheme.type.small.copy(color = colors.text2), maxLines = 1)
    }
}
