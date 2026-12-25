package dev.grabline.app.ui.entry

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.grabline.app.R
import dev.grabline.app.browser.AddressInput
import dev.grabline.app.ui.theme.TextButton

/** Links in typed or pasted text; a bare "site.com/file" counts as one link. */
fun linksIn(text: String): List<String> =
    IncomingLinks.extract(text).ifEmpty { listOfNotNull(AddressInput.address(text)) }

/**
 * One line to paste or type a link. An empty box offers Paste, which takes the copied link straight to [onLinks];
 * typed text offers Go. Text without a link offers a web search when [onSearch] is given.
 */
@Composable
fun PasteBox(
    onLinks: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    onSearch: ((String) -> Unit)? = null,
    initialText: String = "",
) {
    var text by rememberSaveable(initialText) { mutableStateOf(initialText) }
    var noLink by rememberSaveable(initialText) { mutableStateOf(false) }
    var nothingCopied by rememberSaveable { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    val pasteDesc = stringResource(R.string.paste_button_description)
    val goDesc = stringResource(R.string.go_button_description)

    fun submit(from: String) {
        val links = linksIn(from)
        if (links.isEmpty()) {
            text = from.trim().take(MAX_TEXT)
            noLink = text.isNotEmpty()
            return
        }
        text = ""
        noLink = false
        focus.clearFocus()
        onLinks(links)
    }

    Column(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it; noLink = false; nothingCopied = false },
            label = { Text(stringResource(R.string.paste_or_type_a_link)) },
            singleLine = true,
            isError = noLink,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { submit(text) }),
            trailingIcon = {
                if (text.isBlank()) {
                    TextButton(
                        onClick = {
                            val copied = clipboard.getText()?.text.orEmpty()
                            nothingCopied = copied.isBlank()
                            if (copied.isNotBlank()) submit(copied)
                        },
                        modifier = Modifier.padding(end = 4.dp).heightIn(min = 48.dp).semantics { contentDescription = pasteDesc },
                    ) { Text(stringResource(R.string.paste_button)) }
                } else {
                    TextButton(
                        onClick = { submit(text) },
                        modifier = Modifier.padding(end = 4.dp).heightIn(min = 48.dp).semantics { contentDescription = goDesc },
                    ) { Text(stringResource(R.string.go_button)) }
                }
            },
            supportingText = when {
                noLink -> {
                    { Text(stringResource(R.string.paste_no_link_found), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                }
                nothingCopied -> {
                    { Text(stringResource(R.string.quick_add_nothing_copied), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                }
                else -> null
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (noLink && onSearch != null) {
            TextButton(
                onClick = {
                    val query = text
                    text = ""
                    noLink = false
                    focus.clearFocus()
                    onSearch(query)
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.paste_search_web)) }
        }
    }
}

private const val MAX_TEXT = 2_000
