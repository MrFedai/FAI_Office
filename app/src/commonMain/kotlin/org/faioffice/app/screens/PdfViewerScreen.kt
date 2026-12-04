/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.faioffice.app.files.FilesModel
import org.faioffice.app.pdf.LinkTarget
import org.faioffice.app.pdf.OutlineRow
import org.faioffice.app.pdf.PdfCanvas
import org.faioffice.app.pdf.PdfViewStatus
import org.faioffice.app.pdf.PdfViewerModel
import org.faioffice.app.pdf.PdfViewerPosition
import org.faioffice.app.pdf.PdfViewerState
import org.faioffice.app.pdf.ViewerKey
import org.faioffice.app.pdf.at
import org.faioffice.app.pdf.flatten
import org.faioffice.app.pdf.rememberPdfViewerState
import org.faioffice.app.pdf.target
import org.faioffice.app.pdf.viewerKeyFor
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.action_back
import org.faioffice.app.resources.action_close
import org.faioffice.app.resources.action_open_other_app
import org.faioffice.app.resources.grid_open
import org.faioffice.app.resources.info_title
import org.faioffice.app.resources.info_unknown
import org.faioffice.app.resources.save_copy_title
import org.faioffice.app.resources.viewer_doc_info
import org.faioffice.app.resources.viewer_more
import org.faioffice.app.resources.viewer_page
import org.faioffice.app.resources.viewer_page_label
import org.faioffice.app.resources.viewer_panels
import org.faioffice.app.resources.viewer_read_only
import org.faioffice.app.resources.viewer_search
import org.faioffice.app.shell.BackLayer
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.FileView
import org.faioffice.app.shell.Hairline
import org.faioffice.app.shell.IconButton
import org.faioffice.app.shell.MenuButton
import org.faioffice.app.shell.MenuItem
import org.faioffice.app.shell.ShellLayout
import org.faioffice.app.shell.ShellNavigator
import org.faioffice.app.shell.VerticalHairline
import org.faioffice.app.shell.activateOnKeys
import org.faioffice.app.shell.focusRing
import org.faioffice.app.shell.rememberInteraction
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.faioffice.core.files.FileRef
import org.faioffice.core.formats.FileFormat
import org.faioffice.engines.pdf.PdfFormType
import org.faioffice.engines.pdf.PdfTextSelection
import org.faioffice.engines.pdf.getOrNull
import org.jetbrains.compose.resources.stringResource
import kotlin.coroutines.CoroutineContext

/** Where the viewer renders its tiles: the engine's own thread plus this context (tests: the scene's thread). */
val LocalPdfRenderContext = staticCompositionLocalOf<CoroutineContext> { Dispatchers.Default }

/**
 * What a viewer opens with instead of nothing (screenshots and tests): a panel, a dialog, and for Go to page the
 * typed text, checked at once when [checkGoTo].
 */
data class ViewerStart(
    val panel: ViewerPanel? = null,
    val dialog: ViewerDialog? = null,
    val goToText: String? = null,
    val checkGoTo: Boolean = false,
    // P4.5: the search bar open with this query, a text selection shown.
    val searchQuery: String? = null,
    val selection: PdfTextSelection? = null,
    // P4.9: the page grid open from the start, as given.
    val pageGrid: PageGridStart? = null,
    // P4.6: annotation mode open from the start, as given.
    val annotations: AnnotationStart? = null,
    // P4.7: a form field in edit, the required dialog, the script notice closed.
    val form: FormStart? = null,
)

/** The [ViewerStart] of viewers below; null in the app. */
val LocalViewerStart = staticCompositionLocalOf<ViewerStart?> { null }

/** Quiet time on a page before it is noted as the file's last page in the library. */
private const val LAST_PAGE_DELAY_MS = 800L

/** What the viewer screen works with: the file, its model, the shell and the layout. */
internal class ViewerScope(
    val ref: FileRef,
    val files: FilesModel,
    val navigator: ShellNavigator,
    val layout: ShellLayout,
    val model: PdfViewerModel?,
    val name: String,
) {
    val canOpenOther: Boolean get() = files.actions.canOpenInOtherApp

    fun openOther() {
        files.actions.openInOtherApp(ref, FileFormat.Pdf.mimeType)
    }
}

/** The open panel and dialog of the viewer and what they do (P4.4b). */
private class ViewerUi(
    val panel: MutableState<String?>,
    val dialog: MutableState<ViewerDialog?>,
) {
    var current: ViewerPanel?
        get() = panel.value?.let { name -> ViewerPanel.entries.firstOrNull { it.name == name } }
        set(value) {
            panel.value = value?.name
        }
}

/**
 * The PDF viewer screen (PHASE4_PLAN P4.4, DESIGN.md section 6 "PDF viewer"): the viewer bar (back, panels, file
 * name, "page x / n" that opens Go to page, search, more menu) over the canvas of P4.3, or the state that stops the
 * pages (opening, password prompt, damaged, unsupported, missing, access lost, unreadable). It takes the whole window:
 * no navigation beside it, the document is the hero. P4.4b adds the thumbnail / outline panel (beside the canvas, over
 * it on a phone), Go to page, document information, links (internal ones jump, external ones ask first), the last
 * page kept in the library and the desktop page keys. The document stays open in [FilesModel.pdfViewer] while the
 * file is open, so the information page and back keep it; the page, offset, fit and zoom are saved
 * ([rememberSaveable]) and come back after Android process death, when the file is opened again from its reference.
 */
@Composable
fun PdfViewerScreen(
    files: FilesModel,
    navigator: ShellNavigator,
    layout: ShellLayout,
    ref: FileRef,
    modifier: Modifier = Modifier,
) {
    val model = remember(ref) { files.pdfViewer(ref) }
    // The name and the recent entry: read again after process death (no-op when the open request is here).
    LaunchedEffect(ref) { files.ensureOpened(ref) }
    LaunchedEffect(model) { model?.load() }
    val status = model?.status ?: PdfViewStatus.NotAvailable
    if (status == PdfViewStatus.NotAvailable) {
        // No engine here (Web): the information page with "Open in another app" instead.
        LaunchedEffect(Unit) { navigator.replaceView(FileView.Info) }
    }
    val position = rememberSaveable(ref, stateSaver = PdfViewerPosition.Saver) { mutableStateOf(PdfViewerPosition()) }
    val resumed = rememberSaveable(ref) { mutableStateOf(false) }
    val start = LocalViewerStart.current
    val ui =
        ViewerUi(
            rememberSaveable(ref) { mutableStateOf(start?.panel?.name) },
            remember(ref) { mutableStateOf(start?.dialog) },
        )
    val name = files.nameOf(ref) ?: stringResource(Res.string.info_unknown)
    val view = ViewerScope(ref, files, navigator, layout, model, name)
    val ready = status as? PdfViewStatus.Ready
    val renderContext = LocalPdfRenderContext.current
    val canvas = ready?.let { rememberPdfViewerState(it.document, it.pageSizes, renderContext = renderContext) }
    val focus = remember { FocusRequester() }
    val dialog = ui.dialog.value
    // Panels belong to the pages: none over a state card.
    val panel = ui.current?.takeIf { canvas != null }
    val text = rememberViewerText(ready, canvas, start)
    val searching = text?.search?.isOpen == true
    // The canvas takes the focus again once a dialog or the search bar closes (page keys and zoom keys work at once).
    LaunchedEffect(canvas, dialog == null, searching) { if (dialog == null && !searching) focus.requestFocus() }
    val phone = layout == ShellLayout.Phone
    val outline = ready?.let { rememberOutline(it) }
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    @Suppress("DEPRECATION") // LocalClipboard's ClipEntry has no common plain-text constructor yet
    val clipboard = LocalClipboardManager.current
    val pageGrid = rememberSaveable(ref) { mutableStateOf(start?.pageGrid != null) }
    val goTo: (Int) -> Unit = { page ->
        canvas?.scrollToPage(page)
        if (phone) ui.current = null
        ui.dialog.value = null
    }
    val follow: (LinkTarget?) -> Unit = { target ->
        when (target) {
            is LinkTarget.Page -> goTo(target.index)
            is LinkTarget.External -> ui.dialog.value = ViewerDialog.ExternalLink(target.uri)
            null -> Unit
        }
    }
    // P4.6: annotations and the save flow (PdfAnnotationPanel.kt).
    val save = rememberDocumentSave(view, model)
    // The lowest back layer: with unsaved changes back asks first, once panels and dialogs above it are closed.
    val unsavedLayer = rememberUnsavedLayer(navigator, save)
    val annotations = rememberViewerAnnotations(ready, canvas, save, start?.annotations)
    // P4.7: filled fields mark the same save flow changed; a save first ends the field edit (required fields asked).
    val form = rememberPdfForm(ready, canvas, start?.form, save)
    val saving: (suspend () -> Unit) -> Unit = { action ->
        scope.launch { if (form != null) form.save.beforeSave(save = action) else action() }
    }
    val saveNow: () -> Unit = { ready?.let { saving { save.save(it.document) } } }
    val copyName = copyStem(name)
    val copyTitle = stringResource(Res.string.save_copy_title)
    val saveCopy: () -> Unit = { ready?.let { saving { save.saveAsCopy(it.document, copyName, copyTitle) } } }
    var leaving by remember(ref) { mutableStateOf(false) }
    val onTap: (Offset) -> Unit = tap@{ point ->
        if (canvas != null && annotationTap(annotations, canvas, point)) return@tap
        text?.selection?.clear()
        val hit = canvas?.pagePointAt(point)
        // P4.7: a form field under the tap takes it before a link.
        if (form?.tap(hit) != true && canvas != null && hit != null) {
            scope.launch {
                val links = canvas.document.links(hit.page).getOrNull() ?: return@launch
                follow(links.at(hit)?.target(canvas.pageCount))
            }
        }
    }
    Box(modifier.fillMaxSize().background(FaiTheme.colors.bg)) {
        Column(
            Modifier.fillMaxSize().onKeyEvent { event ->
                canvas != null && dialog == null &&
                    (
                        annotationKey(event, annotations, saveNow, scope) ||
                            viewerKey(event, canvas, ui, text, scope, clipboard)
                    )
            },
        ) {
            val edit = ViewerEdit(annotations, save, saveNow, saveCopy)
            ViewerBar(view, status, canvas, ui, text, edit, rememberFormMenu(form)) { pageGrid.value = true }
            if (ready?.formType == PdfFormType.XfaWithFallback) ReadOnlyNotice(layout)
            if (form != null) PdfFormNotices(layout, form)
            if (annotations?.active == true) {
                AnnotationToolbar(layout, annotations, save, text?.selection, saveNow)
            } else {
                SaveNoticeStrip(layout, save)
            }
            if (text != null && searching && phone) {
                PdfSearchBar(layout, text.search, { canvas?.currentPage ?: 0 }, text.search::close)
            }
            // The shell keeps the content inside the horizontal safe area; the bottom inset stays under the page.
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (canvas != null && panel != null && !phone) {
                    val side = Modifier.width(FaiSize.sideNav).fillMaxHeight()
                    PanelOf(view, canvas, panel, outline, ui, goTo, follow, side)
                    VerticalHairline()
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (canvas != null) {
                        KeepPosition(view, canvas, position, resumed)
                        // The canvas takes the focus: zoom keys work at once, back keys reach the shell.
                        val gestures =
                            annotations?.let { Modifier.annotationGestures(canvas, it, text?.selection, scope) }
                        PdfCanvas(
                            canvas,
                            Modifier.fillMaxSize().focusRequester(focus).then(gestures ?: Modifier),
                            onTap,
                            text?.selection,
                            text?.search,
                        )
                        if (form != null) PdfFormOverlay(layout, navigator, form, canvas)
                        if (annotations != null) AnnotationLayer(canvas, annotations)
                        if (text != null) ViewerTextOverlays(layout, text, canvas)
                        if (annotations != null) AnnotationSelectionCard(layout, annotations)
                        if (panel != null && phone) {
                            PanelOf(view, canvas, panel, outline, ui, goTo, follow, Modifier.fillMaxSize())
                        }
                        if (annotations?.listOpen == true && phone) {
                            val open = goToAnnotation(canvas, annotations, phone)
                            AnnotationListPanel(layout, annotations, open, Modifier.fillMaxSize())
                        }
                    } else {
                        // A region, not a control: it holds the focus so the back keys work before the first Tab.
                        Box(Modifier.fillMaxSize().focusRequester(focus).focusable()) { ViewerStateCard(view, status) }
                    }
                }
                if (canvas != null && annotations?.listOpen == true && !phone) {
                    VerticalHairline()
                    val side = Modifier.width(FaiSize.sideNav).fillMaxHeight()
                    AnnotationListPanel(layout, annotations, goToAnnotation(canvas, annotations, phone), side)
                }
            }
        }
        // P4.6: after Save or Don't save in the closing question the viewer leaves, once the dialog has gone.
        LaunchedEffect(leaving, save.asking, save.changed) {
            if (leaving && !save.asking && !save.changed) unsavedLayer.leave()
        }
        if (annotations?.active == true) {
            BackLayer(navigator) { if (annotations.selected != null) annotations.select(null) else annotations.close() }
        }
        if (annotations?.listOpen == true) BackLayer(navigator) { annotations.listOpen = false }
        if (searching) BackLayer(navigator) { text?.search?.close() }
        if (text?.selection?.hasSelection == true) BackLayer(navigator) { text.selection.clear() }
        if (panel != null) BackLayer(navigator) { ui.current = null }
        if (dialog != null && canvas != null && ready != null) {
            BackLayer(navigator) { ui.dialog.value = null }
            val close = { ui.dialog.value = null }
            when (dialog) {
                ViewerDialog.GoToPage -> {
                    val checked = start?.checkGoTo == true
                    val count = canvas.pageCount
                    GoToPageDialog(layout, canvas.currentPage, count, goTo, close, start?.goToText, checked)
                }

                ViewerDialog.DocumentInfo -> {
                    DocumentInfoDialog(layout, ready, close)
                }

                is ViewerDialog.ExternalLink -> {
                    ExternalLinkDialog(layout, dialog.uri, {
                        ui.dialog.value = null
                        // The platform opens it (browser, mail app); the app itself makes no network call.
                        runCatching { uriHandler.openUri(dialog.uri) }
                    }, close)
                }
            }
        }
        if (form != null) PdfFormDialogs(layout, navigator, form)
        // P4.9: the page grid over the viewer (the canvas below keeps its tile cache for the thumbnails).
        if (pageGrid.value && canvas != null && ready != null) {
            PdfPageGridScreen(view, canvas, ready, { pageGrid.value = false }, start?.pageGrid)
        }
        // P4.6: the text of a note or text box, and the unsaved-changes question.
        annotations?.textRequest?.let { request ->
            BackLayer(navigator) { annotations.textRequest = null }
            AnnotationTextDialog(layout, request, { scope.launch { annotations.submitText(it) } }) {
                annotations.textRequest = null
            }
        }
        if (save.asking && ready != null) {
            BackLayer(navigator) { save.asking = false }
            UnsavedChangesDialog(
                layout,
                name,
                save = {
                    save.asking = false
                    saving { if (save.save(ready.document)) leaving = true }
                },
                discard = {
                    save.discard()
                    leaving = true
                },
                cancel = { save.asking = false },
            )
        }
    }
}

@Composable
private fun PanelOf(
    view: ViewerScope,
    canvas: PdfViewerState,
    panel: ViewerPanel,
    outline: List<OutlineRow>?,
    ui: ViewerUi,
    goTo: (Int) -> Unit,
    follow: (LinkTarget?) -> Unit,
    modifier: Modifier,
) {
    ViewerPanelContent(
        view,
        canvas,
        panel,
        outline,
        select = { ui.current = it },
        close = { ui.current = null },
        goTo = goTo,
        follow = { row -> follow(row.item.target(canvas.pageCount)) },
        modifier = modifier,
    )
}

/** The outline of [ready]'s document, flattened; null while it loads, empty when it has none or cannot be read. */
@Composable
private fun rememberOutline(ready: PdfViewStatus.Ready): List<OutlineRow>? {
    val outline by produceState<List<OutlineRow>?>(null, ready.document) {
        val items = ready.document.outline().getOrNull()
        value = items?.flatten() ?: emptyList()
    }
    return outline
}

/** The viewer's own keys ([viewerKeyFor]); the canvas's zoom keys and the shell's back keys pass through. */
private fun viewerKey(
    event: KeyEvent,
    canvas: PdfViewerState,
    ui: ViewerUi,
    text: ViewerText?,
    scope: CoroutineScope,
    clipboard: ClipboardManager,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val ctrl = event.isCtrlPressed || event.isMetaPressed
    when (viewerKeyFor(event.key, ctrl, event.isAltPressed, event.isShiftPressed) ?: return false) {
        ViewerKey.PageDown -> {
            canvas.scrollByScreens(1)
        }

        ViewerKey.PageUp -> {
            canvas.scrollByScreens(-1)
        }

        ViewerKey.FirstPage -> {
            canvas.scrollToPage(0)
        }

        ViewerKey.LastPage -> {
            canvas.scrollToPage(canvas.pageCount - 1)
        }

        ViewerKey.GoToPage -> {
            ui.dialog.value = ViewerDialog.GoToPage
        }

        ViewerKey.Search -> {
            text?.search?.open()
        }

        ViewerKey.Copy -> {
            text?.copy(scope, clipboard)
        }

        ViewerKey.SelectAll -> {
            text?.selection?.selectPage(canvas.currentPage)
        }
    }
    return true
}

/**
 * Starts the canvas where [saved] says and keeps [saved] in step with the reader. A file opened afresh (nothing saved
 * yet, [resumed] false) starts at the last page the library noted; the page in view is noted again after a quiet
 * spell and when the viewer leaves.
 */
@OptIn(FlowPreview::class)
@Composable
private fun KeepPosition(
    view: ViewerScope,
    canvas: PdfViewerState,
    saved: MutableState<PdfViewerPosition>,
    resumed: MutableState<Boolean>,
) {
    LaunchedEffect(canvas) {
        if (!resumed.value) {
            resumed.value = true
            val last = view.files.lastPage(view.ref)
            if (last != null && saved.value == PdfViewerPosition()) saved.value = PdfViewerPosition(page = last)
        }
        canvas.startAt(saved.value)
        // Before the first layout the canvas reports its default; the start position waits for that layout.
        snapshotFlow { if (canvas.viewportWidth > 0f) canvas.position else null }
            .collect { position -> if (position != null) saved.value = position }
    }
    LaunchedEffect(canvas) {
        snapshotFlow { if (canvas.viewportWidth > 0f && resumed.value) canvas.currentPage else null }
            .filterNotNull()
            .distinctUntilChanged()
            .debounce(LAST_PAGE_DELAY_MS)
            .collect { page -> view.files.saveLastPage(view.ref, page) }
    }
    DisposableEffect(canvas) {
        onDispose { if (canvas.viewportWidth > 0f) view.files.saveLastPage(view.ref, canvas.currentPage) }
    }
}

/**
 * Viewer bar (DESIGN.md section 6, viewer chrome): `surface`, top bar height plus the status bar inset, a hairline
 * below. Back, panels (once the pages show), the file name (`pageTitle`, one line, ellipsis), "x / n" (`number`,
 * Mono, `text2`; read out as "Page x of n"; opens Go to page), search (P4.5: the search bar) and the more menu (Open
 * in another app, Document information, File information).
 */
@Composable
private fun ViewerBar(
    view: ViewerScope,
    status: PdfViewStatus,
    canvas: PdfViewerState?,
    ui: ViewerUi,
    text: ViewerText?,
    edit: ViewerEdit,
    formMenu: List<MenuItem>,
    editPages: () -> Unit,
) {
    val colors = FaiTheme.colors
    val target = view.layout.controlHeight
    val phone = view.layout == ShellLayout.Phone
    val readable = status !is PdfViewStatus.Missing && status !is PdfViewStatus.PermissionLost
    val openOther = stringResource(Res.string.action_open_other_app)
    val docInfo = stringResource(Res.string.viewer_doc_info)
    val info = stringResource(Res.string.info_title)
    val gridOpen = stringResource(Res.string.grid_open)
    val saveItems = saveMenuItems(edit, phone)
    val menu =
        buildList {
            if (view.canOpenOther && readable) add(MenuItem(openOther, FaiIcons.externalLink) { view.openOther() })
            if (status is PdfViewStatus.Ready) {
                add(MenuItem(docInfo, FaiIcons.fileText) { ui.dialog.value = ViewerDialog.DocumentInfo })
            }
            add(MenuItem(info, FaiIcons.info) { view.navigator.showInfo() })
            // P4.7: Reset form (a fillable form only).
            addAll(formMenu)
            // P4.9: page operations, merge and split.
            if (status is PdfViewStatus.Ready && canvas != null) add(MenuItem(gridOpen, FaiIcons.layoutGrid, editPages))
            // P4.6: Save and Save as copy.
            if (status is PdfViewStatus.Ready) addAll(saveItems)
        }
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .fillMaxWidth()
                .height(FaiSize.desktopTopBar - FaiSize.border)
                .padding(horizontal = if (phone) FaiSpace.s4 else FaiSpace.s8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FaiSpace.s4),
        ) {
            IconButton(FaiIcons.arrowLeft, stringResource(Res.string.action_back), target) { view.navigator.back() }
            if (canvas != null) {
                val open = ui.current != null
                IconButton(FaiIcons.panelLeft, stringResource(Res.string.viewer_panels), target, selected = open) {
                    ui.current = if (open) null else ViewerPanel.Thumbnails
                }
            }
            BasicText(
                view.name,
                style = FaiTheme.type.pageTitle.copy(color = colors.text),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = FaiSpace.s4),
            )
            if (edit.save.changed) UnsavedMark()
            if (canvas != null) {
                PageIndicator(canvas.currentPage + 1, canvas.pageCount, target) {
                    ui.dialog.value = ViewerDialog.GoToPage
                }
            }
            // P4.6: on a phone the name keeps its room; Annotate is then in the more menu.
            if (!phone) edit.annotations?.let { AnnotateButton(it, target) }
            // P4.5: opens and closes the search bar once the pages show (Ctrl+F opens it too).
            val searchOpen = text?.search?.isOpen == true
            IconButton(FaiIcons.search, stringResource(Res.string.viewer_search), target, searchOpen, text != null) {
                if (searchOpen) text?.search?.close() else text?.search?.open()
            }
            MenuButton(FaiIcons.ellipsisVertical, stringResource(Res.string.viewer_more), target, menu)
        }
        Hairline()
    }
}

/** "x / n" in Mono, read out as "Page x of n"; a button that opens Go to page. */
@Composable
private fun PageIndicator(
    page: Int,
    count: Int,
    height: Dp,
    onClick: () -> Unit,
) {
    val label = stringResource(Res.string.viewer_page_label, page.toString(), count.toString())
    val interaction = rememberInteraction()
    val shape = RoundedCornerShape(FaiRadius.control)
    val colors = FaiTheme.colors
    Box(
        Modifier
            .heightIn(min = height)
            .focusRing(interaction, shape)
            .background(if (interaction.hovered) colors.surface2 else colors.surface, shape)
            .activateOnKeys(onClick)
            .clickable(interaction.source, null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = FaiSpace.s8),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            stringResource(Res.string.viewer_page, page.toString(), count.toString()),
            style = FaiTheme.type.number.copy(color = colors.text2),
            maxLines = 1,
        )
    }
}

/**
 * Read-only notice under the bar for an XFA form with page fallback: the pages show, the form cannot be filled in.
 * `surface` strip with a hairline, `warn` sign and the sentence (`small`, `text2`), ✕ hides it for this file.
 */
@Composable
private fun ReadOnlyNotice(layout: ShellLayout) {
    var hidden by rememberSaveable { mutableStateOf(false) }
    if (hidden) return
    val colors = FaiTheme.colors
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = if (layout == ShellLayout.Phone) FaiSpace.mobilePad else FaiSpace.pagePadX),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
        ) {
            FaiIcon(FaiIcons.triangleAlert, colors.warn, size = FaiSize.iconSmall)
            BasicText(
                stringResource(Res.string.viewer_read_only),
                style = FaiTheme.type.small.copy(color = colors.text2),
                modifier = Modifier.weight(1f).padding(vertical = FaiSpace.s8),
            )
            IconButton(FaiIcons.x, stringResource(Res.string.action_close), layout.controlHeight) { hidden = true }
        }
        Hairline()
    }
}
