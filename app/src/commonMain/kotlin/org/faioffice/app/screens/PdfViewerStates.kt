/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.launch
import org.faioffice.app.pdf.PdfViewStatus
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.action_cancel
import org.faioffice.app.resources.action_open
import org.faioffice.app.resources.action_open_other_app
import org.faioffice.app.resources.action_pick_again
import org.faioffice.app.resources.info_missing_body
import org.faioffice.app.resources.info_missing_title
import org.faioffice.app.resources.info_permission_body
import org.faioffice.app.resources.info_permission_title
import org.faioffice.app.resources.info_title
import org.faioffice.app.resources.info_unreadable_body
import org.faioffice.app.resources.info_unreadable_title
import org.faioffice.app.resources.viewer_damaged_body
import org.faioffice.app.resources.viewer_damaged_title
import org.faioffice.app.resources.viewer_opening
import org.faioffice.app.resources.viewer_password_body
import org.faioffice.app.resources.viewer_password_checking
import org.faioffice.app.resources.viewer_password_label
import org.faioffice.app.resources.viewer_password_title
import org.faioffice.app.resources.viewer_password_wrong
import org.faioffice.app.resources.viewer_security_body
import org.faioffice.app.resources.viewer_security_title
import org.faioffice.app.resources.viewer_xfa_body
import org.faioffice.app.resources.viewer_xfa_title
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.PrimaryButton
import org.faioffice.app.shell.SecondaryButton
import org.faioffice.app.shell.ShellLayout
import org.faioffice.app.theme.FaiAlpha
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.faioffice.core.formats.FileFormat
import org.faioffice.engines.pdf.PdfError
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** A viewer state's sign: icon in the status colour on its 14 % tint; null shows the PDF file badge instead. */
private class StateSign(
    val icon: ImageVector,
    val color: Color,
)

/** Badge, title, sentence and which actions a state offers. */
private class ViewerLook(
    val sign: StateSign?,
    val title: String,
    val body: StringResource,
    /** "Open in another app" as the primary action (the file is fine, the viewer cannot show it). */
    val openOther: Boolean = false,
    /** "Pick again" as the primary action (access lost). */
    val pickAgain: Boolean = false,
)

@Composable
private fun lookOf(
    status: PdfViewStatus,
    name: String,
): ViewerLook {
    val c = FaiTheme.colors
    return when (status) {
        PdfViewStatus.Loading, PdfViewStatus.NotAvailable, is PdfViewStatus.Ready -> {
            ViewerLook(null, name, Res.string.viewer_opening)
        }

        is PdfViewStatus.Password -> {
            ViewerLook(
                StateSign(FaiIcons.lock, c.warn),
                stringResource(Res.string.viewer_password_title),
                Res.string.viewer_password_body,
            )
        }

        PdfViewStatus.Damaged -> {
            ViewerLook(
                StateSign(FaiIcons.triangleAlert, c.warn),
                stringResource(Res.string.viewer_damaged_title),
                Res.string.viewer_damaged_body,
                openOther = true,
            )
        }

        is PdfViewStatus.Unsupported -> {
            val xfa = status.feature == PdfError.Feature.XfaForm
            ViewerLook(
                StateSign(if (xfa) FaiIcons.circleAlert else FaiIcons.lock, c.warn),
                stringResource(if (xfa) Res.string.viewer_xfa_title else Res.string.viewer_security_title),
                if (xfa) Res.string.viewer_xfa_body else Res.string.viewer_security_body,
                openOther = true,
            )
        }

        PdfViewStatus.Missing -> {
            ViewerLook(
                StateSign(FaiIcons.circleAlert, c.neg),
                stringResource(Res.string.info_missing_title),
                Res.string.info_missing_body,
            )
        }

        PdfViewStatus.PermissionLost -> {
            ViewerLook(
                StateSign(FaiIcons.lock, c.warn),
                stringResource(Res.string.info_permission_title),
                Res.string.info_permission_body,
                pickAgain = true,
            )
        }

        PdfViewStatus.Unreadable -> {
            ViewerLook(
                StateSign(FaiIcons.circleAlert, c.neg),
                stringResource(Res.string.info_unreadable_title),
                Res.string.info_unreadable_body,
            )
        }
    }
}

/**
 * State card of the viewer (DESIGN.md section 6, viewer states): one bordered `surface` card filling the canvas
 * area, content centred like the empty state: the sign (status icon on its tint, or the PDF badge while opening),
 * the title (`pageTitle`), one sentence (`text2`), then the fix (primary) and "File information" (secondary). The
 * password state holds the password prompt in the same card. The card scrolls when the window is short (keyboard).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ViewerStateCard(
    view: ViewerScope,
    status: PdfViewStatus,
) {
    val layout = view.layout
    val colors = FaiTheme.colors
    val phone = layout == ShellLayout.Phone
    val shape = RoundedCornerShape(FaiRadius.card)
    val center = TextAlign.Center
    val look = lookOf(status, view.name)
    val pad = if (phone) FaiSpace.mobilePad else FaiSpace.pagePadX
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime).padding(pad)) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.surface, shape)
                .border(FaiSize.border, colors.border, shape)
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = if (phone) FaiSpace.s16 else FaiSpace.s32, vertical = FaiSpace.s32),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(FaiSpace.s12, Alignment.CenterVertically),
        ) {
            val sign = look.sign
            if (sign == null) FileBadge(FileFormat.Pdf, large = true) else SignBadge(sign)
            BasicText(look.title, style = FaiTheme.type.pageTitle.copy(color = colors.text, textAlign = center))
            val bodyStyle = if (phone) FaiTheme.type.bodyMobile else FaiTheme.type.body
            BasicText(stringResource(look.body), style = bodyStyle.copy(color = colors.text2, textAlign = center))
            if (status is PdfViewStatus.Password) {
                PasswordPrompt(view, status)
            } else if (status !is PdfViewStatus.Loading && status !is PdfViewStatus.NotAvailable) {
                StateActions(view, look)
            }
        }
    }
}

@Composable
private fun SignBadge(sign: StateSign) {
    Box(
        Modifier
            .size(FaiSize.emptyBadge)
            .background(sign.color.copy(alpha = FaiAlpha.FILE_TINT), RoundedCornerShape(FaiRadius.card)),
        contentAlignment = Alignment.Center,
    ) {
        FaiIcon(sign.icon, sign.color, size = FaiSize.iconLarge)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StateActions(
    view: ViewerScope,
    look: ViewerLook,
) {
    val height = view.layout.controlHeight
    FlowRow(
        Modifier.padding(top = FaiSpace.s4),
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(FaiSpace.s8),
    ) {
        if (look.pickAgain) {
            PrimaryButton(stringResource(Res.string.action_pick_again), FaiIcons.folderOpen, height) {
                view.files.openFiles()
            }
        }
        if (look.openOther && view.canOpenOther) {
            PrimaryButton(stringResource(Res.string.action_open_other_app), FaiIcons.externalLink, height) {
                view.openOther()
            }
        }
        SecondaryButton(stringResource(Res.string.info_title), FaiIcons.info, height, { view.navigator.showInfo() })
    }
}

/**
 * Password prompt (DESIGN.md section 6, password prompt): label, masked field (`input` fill, `border2` line, `primary`
 * when focused, `neg` after a wrong password), the sign and words "Wrong password" in `neg`, then Cancel (secondary,
 * back to where the file was opened) and Open (primary, disabled while empty or checking). Enter opens, Esc cancels
 * (the shell's back keys). The field takes the focus; nothing typed is saved.
 */
@Composable
private fun PasswordPrompt(
    view: ViewerScope,
    status: PdfViewStatus.Password,
) {
    val colors = FaiTheme.colors
    val layout = view.layout
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var password by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    // A wrong password empties the field for the next try.
    LaunchedEffect(status.wrong, status.checking) {
        if (status.wrong && !status.checking) password = ""
        focus.requestFocus()
    }
    val model = view.model
    val submit: (() -> Unit)? =
        if (password.isEmpty() || status.checking || model == null) {
            null
        } else {
            { scope.launch { model.submitPassword(password) } }
        }
    val label = stringResource(Res.string.viewer_password_label)
    val shape = RoundedCornerShape(FaiRadius.control)
    val textStyle = (if (layout == ShellLayout.Phone) FaiTheme.type.bodyMobile else FaiTheme.type.body)
    Column(
        Modifier.widthIn(max = FaiSize.dialogMax).fillMaxWidth().padding(top = FaiSpace.s8),
        verticalArrangement = Arrangement.spacedBy(FaiSpace.s6),
    ) {
        BasicText(label, style = FaiTheme.type.small.copy(color = colors.muted))
        BasicTextField(
            value = password,
            onValueChange = { password = it },
            singleLine = true,
            enabled = !status.checking,
            textStyle = textStyle.copy(color = colors.text),
            cursorBrush = SolidColor(colors.text),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit?.invoke() }),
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
                        status.wrong -> colors.neg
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
        PromptNote(status)
        Row(
            Modifier.fillMaxWidth().padding(top = FaiSpace.s6),
            horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SecondaryButton(stringResource(Res.string.action_cancel), null, layout.controlHeight, {
                view.navigator.back()
            })
            PrimaryButton(stringResource(Res.string.action_open), null, layout.controlHeight, submit)
        }
    }
}

/** Under the field: "! Wrong password…" in `neg`, or "Checking the password…" in `muted`. */
@Composable
private fun PromptNote(status: PdfViewStatus.Password) {
    val colors = FaiTheme.colors
    when {
        status.checking -> {
            BasicText(
                stringResource(Res.string.viewer_password_checking),
                style = FaiTheme.type.small.copy(color = colors.muted),
            )
        }

        status.wrong -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FaiSpace.s6),
            ) {
                FaiIcon(FaiIcons.circleAlert, colors.neg, size = FaiSize.iconSmall)
                BasicText(
                    stringResource(Res.string.viewer_password_wrong),
                    style = FaiTheme.type.small.copy(color = colors.neg),
                )
            }
        }
    }
}
