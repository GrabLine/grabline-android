package dev.grabline.app.ui.add

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.grabline.app.R
import dev.grabline.app.browser.BrowserVisit
import dev.grabline.app.data.AppSettings
import dev.grabline.app.engine.PhoneEngine
import dev.grabline.app.format.ByteText
import dev.grabline.app.remote.PcRemote
import dev.grabline.app.ui.common.SectionTitle
import dev.grabline.app.ui.common.localizedEngineMessage
import dev.grabline.app.ui.downloads.PHONE_ID
import dev.grabline.app.ui.entry.HttpLinkProbe
import dev.grabline.app.ui.entry.IncomingLinks
import dev.grabline.app.ui.entry.LinkKind
import dev.grabline.app.ui.entry.LinkProbe
import dev.grabline.app.ui.entry.PasteBox
import dev.grabline.app.ui.settings.folderLabel
import dev.grabline.app.ui.settings.rememberFolderPicker
import dev.grabline.app.ui.theme.Button
import dev.grabline.app.ui.theme.LinearProgressIndicator
import dev.grabline.app.ui.theme.OutlinedButton
import dev.grabline.app.ui.theme.TextButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * The Add sheet: the targets are this phone (when [phone] is given) and each paired PC.
 * [onSent] gets the snackbar text; [onDismiss] is called after it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSheetRoute(
    remote: PcRemote,
    settings: AppSettings,
    initialLinks: List<String>,
    sourceTitle: String?,
    onDismiss: () -> Unit,
    /** A .torrent file handed to the app (content:// URI); [initialLinks] then holds its placeholder link. */
    torrentFileUri: String? = null,
    onSent: (String) -> Unit = {},
    onPairClick: () -> Unit = {},
    phone: PhoneEngine? = null,
    linkProbe: LinkProbe = remember { HttpLinkProbe() },
    /** Opens a web address in GrabLine's own browser; null where there is none to open. */
    onOpenInApp: ((String) -> Unit)? = null,
    /** Looks words up in GrabLine's own browser. */
    onSearch: ((String) -> Unit)? = null,
    /** "Find it in the browser" under the link box. */
    onBrowse: (() -> Unit)? = null,
    /** Set when the sheet was opened from GrabLine's browser. */
    visit: BrowserVisit? = null,
) {
    // Opened with the + button there is no link yet: the sheet asks for one first, then shows the options for it.
    var typed by rememberSaveable(initialLinks) { mutableStateOf(listOf<String>()) }
    val links = initialLinks.ifEmpty { typed }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // The sheet's own open animation can be cut short when the screen behind it or the sheet's
    // content changes size mid-way (seen on a Redmi 12: the sheet stayed a sliver at the bottom).
    // Finish opening it if it came to rest anywhere but fully open.
    LaunchedEffect(sheetState, links.isEmpty()) {
        repeat(4) {
            delay(350)
            if (!sheetState.isAnimationRunning && sheetState.currentValue != SheetValue.Expanded) {
                runCatching { sheetState.show() }
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        if (links.isEmpty()) {
            LinkEntry(settings, onLinks = { typed = it }, onSearch = onSearch, onBrowse = onBrowse)
        } else {
            AddOptions(remote, settings, links, sourceTitle, onDismiss, torrentFileUri, onSent, onPairClick, phone, linkProbe, onOpenInApp, visit)
        }
    }
}

/** The first step of the sheet when it was opened without a link. A link copied just before is already in the box. */
@Composable
private fun LinkEntry(settings: AppSettings, onLinks: (List<String>) -> Unit, onSearch: ((String) -> Unit)?, onBrowse: (() -> Unit)?) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        // Reading the clipboard unasked follows the same setting as the "link you copied" offer.
        if (settings.observe(AppSettings.OFFER_COPIED_LINKS).first()) {
            copied = runCatching { IncomingLinks.extract(clipboard.getText()?.text).firstOrNull() }.getOrNull().orEmpty()
        }
    }
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.add_a_link),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(R.string.add_enter_link),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PasteBox(onLinks = onLinks, onSearch = onSearch, initialText = copied)
        if (onBrowse != null) {
            OutlinedButton(onClick = onBrowse, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.add_browse_instead))
            }
        }
    }
}

@Composable
private fun AddOptions(
    remote: PcRemote,
    settings: AppSettings,
    initialLinks: List<String>,
    sourceTitle: String?,
    onDismiss: () -> Unit,
    torrentFileUri: String?,
    onSent: (String) -> Unit,
    onPairClick: () -> Unit,
    phone: PhoneEngine?,
    linkProbe: LinkProbe,
    onOpenInApp: ((String) -> Unit)?,
    visit: BrowserVisit?,
) {
    val vm: AddViewModel = viewModel(
        key = "add:" + initialLinks.joinToString("\n") + "|" + torrentFileUri.orEmpty() + "|" + visit?.toString().orEmpty(),
        factory = viewModelFactory {
            initializer { AddViewModel(remote, settings, createSavedStateHandle(), phone, linkProbe) }
        },
    )
    LaunchedEffect(initialLinks, sourceTitle) { vm.init(initialLinks, sourceTitle, torrentFileUri, visit) }
    val state by vm.state.collectAsState()

    val context = LocalContext.current
    val sentTo = stringResource(R.string.add_sent_to, state.sent?.pcName ?: "")
    val later = stringResource(R.string.add_will_send_later)
    val pickFolder = rememberFolderPicker { vm.selectPhoneFolder(it) }
    LaunchedEffect(state.sent) {
        val sent = state.sent ?: return@LaunchedEffect
        onSent(
            when (sent.outcome) {
                SendOutcome.SENT -> sentTo
                SendOutcome.WILL_SEND_LATER -> later
                SendOutcome.ADDED_ON_PHONE ->
                    context.resources.getQuantityString(R.plurals.add_added_on_phone, sent.count, sent.count)
            },
        )
        vm.consumeSent()
        onDismiss()
    }

    AddSheetContent(
        state = state,
        onSelectPc = vm::selectPc,
        onSelectPhone = vm::selectPhone,
        onChangeFolder = pickFolder,
        onUpdateEngine = vm::updateEngine,
        onSelectQuality = vm::selectQuality,
        onSelectFormat = vm::selectFormat,
        onSelectSubtitles = vm::selectSubtitles,
        onClipStart = vm::setClipStart,
        onClipEnd = vm::setClipEnd,
        onStartLater = vm::setStartLater,
        onChecksum = vm::setChecksum,
        onSelectQueue = vm::selectQueue,
        onSelectFolder = vm::selectFolder,
        onToggleLinks = vm::toggleLinks,
        onRetry = vm::retryAnalyze,
        onTryAsVideo = vm::tryAsVideo,
        onStart = vm::startNow,
        onPairClick = onPairClick,
        onOpenInApp = onOpenInApp,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddSheetContent(
    state: AddUiState,
    onSelectPc: (String) -> Unit,
    onSelectQuality: (String) -> Unit,
    onSelectQueue: (Int?) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onToggleLinks: () -> Unit,
    onRetry: () -> Unit,
    onTryAsVideo: () -> Unit,
    onStart: () -> Unit,
    onPairClick: () -> Unit,
    onSelectPhone: () -> Unit = {},
    onChangeFolder: () -> Unit = {},
    onUpdateEngine: () -> Unit = {},
    onSelectFormat: (String?) -> Unit = {},
    onSelectSubtitles: (String?) -> Unit = {},
    onClipStart: (String) -> Unit = {},
    onClipEnd: (String) -> Unit = {},
    onStartLater: (Long?) -> Unit = {},
    onChecksum: (String) -> Unit = {},
    onOpenInApp: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.add_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        if (!state.ready) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        LinkSummary(state, onToggleLinks)

        state.skippedMessage?.takeUnless { state.notDownloadable }?.let {
            Text(localizedEngineMessage(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state.torrentFileNeedsPhone) {
            Text(stringResource(R.string.add_torrent_file_phone_only), style = MaterialTheme.typography.bodyMedium)
        }
        if (state.checking) {
            Text(stringResource(R.string.add_checking_link), style = MaterialTheme.typography.bodyLarge)
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        if (state.notDownloadable) {
            val page = state.links.firstOrNull { it.startsWith("http://", true) || it.startsWith("https://", true) }
            // A page is a step on the way, not a dead end: its video or file can be found in GrabLine's own browser.
            val openHere = onOpenInApp?.takeIf { page != null && state.blockedMessage == null }
            Text(
                state.blockedMessage?.let { localizedEngineMessage(it) } ?: stringResource(if (openHere != null) R.string.add_page_explain else R.string.add_not_downloadable),
                style = MaterialTheme.typography.bodyLarge,
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val wide = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                if (openHere != null) Button(onClick = { openHere(page!!) }, modifier = wide) { Text(stringResource(R.string.add_open_in_app)) }
                if (state.canTryAsVideo) OutlinedButton(onClick = onTryAsVideo, modifier = wide) { Text(stringResource(R.string.add_try_as_video)) }
                if (page != null) {
                    val openDesc = stringResource(R.string.add_open_in_browser_description)
                    TextButton(onClick = { openInBrowser(context, page) }, modifier = wide.semantics { contentDescription = openDesc }) {
                        Text(stringResource(R.string.add_open_in_other))
                    }
                }
            }
            return@Column
        }

        if (state.pcs.isEmpty() && !state.phoneAvailable) {
            Text(stringResource(R.string.add_pair_first), style = MaterialTheme.typography.bodyLarge)
            Button(onClick = onPairClick, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.add_pair_button))
            }
            return@Column
        }

        // Without a paired PC there is nothing to choose.
        if (state.pcs.isNotEmpty()) Section(stringResource(R.string.add_download_on)) {
            DeviceChoice(state, onSelectPc, onSelectPhone)
            if (!state.deviceIsPhone && !state.pcOnline) {
                Text(
                    stringResource(R.string.add_offline_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (state.showQuality) {
            Section(stringResource(R.string.add_quality)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    state.qualityOptions.forEach { wire ->
                        QualityChip(wire, wire == state.quality, state.sizes[wire], context) { onSelectQuality(wire) }
                    }
                }
                when (val a = state.analysis) {
                    AnalysisUi.Loading -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.add_analysing), style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is AnalysisUi.Failed -> Column {
                        val signIn = a.reason == FailureReason.SIGN_IN
                        // Without onOpenInApp the sheet is already over GrabLine's own browser.
                        val message = when {
                            a.playFirst -> stringResource(if (onOpenInApp == null) R.string.add_play_first else R.string.add_open_and_play)
                            signIn && onOpenInApp == null -> stringResource(R.string.add_sign_in_here)
                            else -> localizedEngineMessage(a.message)
                        }
                        Text(message, style = MaterialTheme.typography.bodyMedium)
                        if (!signIn && !a.playFirst) {
                            Text(
                                stringResource(R.string.add_analyse_failed_best),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val page = state.links.firstOrNull()
                        if ((signIn || a.playFirst) && page != null && onOpenInApp != null) {
                            Button(onClick = { onOpenInApp(page) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.add_open_in_app)) }
                        }
                        if (a.reason == FailureReason.SITE_CHANGED && state.deviceIsPhone) {
                            Button(onClick = onUpdateEngine, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.add_update_engine))
                            }
                        }
                        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.add_analyse_retry))
                        }
                    }
                    is AnalysisUi.Ready -> a.playlistCount?.let {
                        Text(
                            pluralStringResource(R.plurals.add_playlist_count, it, it),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> Unit
                }
            }
        }

        val hasExtras = state.deviceIsPhone || state.showQuality || state.queues.isNotEmpty() || state.folders.size > 1
        var moreOpen by rememberSaveable { mutableStateOf(false) }
        // Something typed here that stops the download must stay in sight.
        val more = hasExtras && (moreOpen || !state.clipValid || !state.checksumValid)
        if (hasExtras) {
            val moreDesc = stringResource(R.string.add_more_options_description)
            TextButton(
                onClick = { moreOpen = !more },
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = moreDesc },
            ) { Text(stringResource(if (more) R.string.add_fewer_options else R.string.add_more_options)) }
        }
        if (more && state.deviceIsPhone) PhoneOptions(state, onChangeFolder)
        if (more && state.showQuality) {
            MoreFormats(state, context, onSelectFormat, onSelectSubtitles, onClipStart, onClipEnd)
        }
        if (more && state.showChecksum) ChecksumField(state, onChecksum)
        if (more && state.canStartLater) StartLaterRow(state.startAt, onStartLater)

        if (more && state.queues.isNotEmpty()) {
            val default = stringResource(R.string.add_queue_default)
            val items = listOf<Pair<Int?, String>>(null to default) + state.queues.map { it.id.toInt() to it.name }
            val current = items.firstOrNull { it.first == state.queueId }?.second ?: default
            Menu(stringResource(R.string.add_queue), current, items.map { it.second }) { index ->
                onSelectQueue(items[index].first)
            }
        }
        if (more && state.folders.size > 1) {
            val current = state.folders.firstOrNull { it.id == (state.folderId ?: state.folders.first().id) }?.name.orEmpty()
            Menu(stringResource(R.string.add_folder), current, state.folders.map { it.name }) { index ->
                onSelectFolder(state.folders[index].id)
            }
        }

        val startDesc = stringResource(if (state.deviceIsPhone) R.string.add_download_description else R.string.add_start_now_description)
        Button(
            onClick = onStart,
            enabled = state.canStart && !state.sending,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = startDesc },
        ) {
            Text(
                stringResource(
                    when {
                        state.sending -> R.string.add_sending
                        state.startAt != null -> R.string.add_start_later_button
                        else -> R.string.add_download_button
                    },
                ),
            )
        }
        state.notice?.let {
            Text(
                stringResource(if (it == Notice.ALREADY_SENT) R.string.add_already_sent else R.string.add_send_failed),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title)
        content()
    }
}

@Composable
private fun LinkSummary(state: AddUiState, onToggle: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // The title arrives while the user is choosing: keep its two lines from the start, or the quality
        // chips slide down under the finger and the wrong one is picked.
        val video = state.showQuality && state.links.size == 1
        state.title?.let {
            Text(
                it,
                style = MaterialTheme.typography.titleMedium,
                minLines = if (video) 2 else 1,
                maxLines = if (video) 2 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (state.links.size == 1) {
            Text(state.links[0], maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(stringResource(R.string.add_links_count, state.links.size), style = MaterialTheme.typography.bodyLarge)
            val toggleDesc = stringResource(R.string.add_links_toggle_description)
            TextButton(onClick = onToggle, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = toggleDesc }) {
                Text(stringResource(if (state.linksExpanded) R.string.add_links_hide else R.string.add_links_show))
            }
            if (state.linksExpanded) {
                state.links.forEach {
                    Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        state.kind?.takeUnless { state.checking && it == LinkKind.PAGE }?.let { kind ->
            val label = stringResource(kindLabel(kind))
            val desc = stringResource(R.string.add_kind_description, label)
            Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.semantics { contentDescription = desc })
        }
    }
}

private fun kindLabel(kind: LinkKind): Int = when (kind) {
    LinkKind.MAGNET, LinkKind.TORRENT -> R.string.kind_torrent
    LinkKind.VIDEO -> R.string.kind_video
    LinkKind.FILE -> R.string.kind_file
    LinkKind.CLOUD -> R.string.kind_cloud
    LinkKind.PAGE -> R.string.kind_page
}

private data class DeviceOption(val id: String, val name: String, val status: String?, val desc: String, val selected: Boolean, val pick: () -> Unit)

@Composable
private fun PhoneOptions(state: AddUiState, onChangeFolder: () -> Unit) {
    Section(stringResource(R.string.add_phone_folder)) {
        val label = folderLabel(state.phoneFolder)
        val changeDesc = stringResource(R.string.add_phone_folder_change_description, label)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = onChangeFolder, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = changeDesc }) {
                Text(stringResource(R.string.add_phone_folder_change))
            }
        }
    }
}

@Composable
private fun DeviceChoice(state: AddUiState, onSelect: (String) -> Unit, onSelectPhone: () -> Unit) {
    val online = stringResource(R.string.add_pc_online)
    val offline = stringResource(R.string.add_pc_offline)
    val phone = stringResource(R.string.add_this_phone)
    val phoneDesc = stringResource(R.string.add_phone_description)
    val options = buildList {
        if (state.phoneAvailable) add(DeviceOption(PHONE_ID, phone, null, phoneDesc, state.deviceIsPhone, onSelectPhone))
        state.pcs.forEach { pc ->
            val status = if (pc.online) online else offline
            add(
                DeviceOption(
                    pc.id, pc.name, status, stringResource(R.string.add_pc_description, pc.name, status),
                    !state.deviceIsPhone && pc.id == state.selectedPcId,
                ) { onSelect(pc.id) },
            )
        }
    }
    val big = LocalDensity.current.fontScale > 1.3f
    if (options.size <= 3 && !big) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { o ->
                val colors = MaterialTheme.colorScheme
                Surface(
                    selected = o.selected,
                    onClick = o.pick,
                    modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                        .semantics { role = Role.RadioButton; contentDescription = o.desc },
                    shape = MaterialTheme.shapes.small,
                    color = if (o.selected) colors.secondaryContainer else colors.surface,
                    contentColor = if (o.selected) colors.onSecondaryContainer else colors.onSurface,
                    border = BorderStroke(1.dp, if (o.selected) colors.primary else colors.outlineVariant),
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = o.selected, onClick = null)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(o.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            o.status?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                }
            }
        }
    } else {
        Column(Modifier.selectableGroup()) {
            options.forEach { o ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(o.selected, onClick = o.pick, role = Role.RadioButton)
                        .semantics { contentDescription = o.desc },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = o.selected, onClick = null)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(o.name, style = MaterialTheme.typography.bodyLarge)
                        o.status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}

@Composable
private fun QualityChip(wire: String, selected: Boolean, size: Long?, context: Context, onClick: () -> Unit) {
    val name = if (wire == "best") stringResource(R.string.add_quality_best) else wire.let {
        if (it.endsWith("p")) it else it.uppercase()
    }
    val sizeText = size?.let { ByteText.size(it) }
    val desc = if (sizeText != null) {
        stringResource(R.string.add_quality_description_size, name, sizeText)
    } else {
        stringResource(R.string.add_quality_description, name)
    }
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(if (sizeText != null) "$name · $sizeText" else name) },
        modifier = Modifier.semantics { contentDescription = desc },
    )
}

@Composable
internal fun Menu(title: String, current: String, items: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val desc = stringResource(R.string.add_menu_description, title, current)
    Section(title) {
        Box {
            OutlinedButton(
                onClick = { open = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = desc },
            ) { Text(current, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                items.forEachIndexed { index, name ->
                    DropdownMenuItem(
                        text = { Text(name) },
                        onClick = { open = false; onPick(index) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }
    }
}

private fun openInBrowser(context: Context, link: String?) {
    if (link == null) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
    }
}
