package dev.grabline.app.ui.browser

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.platform.LocalResources
import dev.grabline.app.ui.theme.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.grabline.app.R
import dev.grabline.app.ui.common.SectionTitle
import dev.grabline.app.browser.AddressInput
import dev.grabline.app.browser.VideoPages
import dev.grabline.app.data.BrowserBookmark
import dev.grabline.app.data.BrowserHistoryEntry
import dev.grabline.app.ui.common.rememberAppSnackbar
import dev.grabline.app.ui.downloads.DownloadIcons
import dev.grabline.app.ui.theme.BrandControlShape
import dev.grabline.app.ui.theme.Button
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Panel { TABS, BOOKMARKS, HISTORY, MEDIA }

private fun Context.activity(): Activity? = generateSequence(this) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()

/** The Browser tab. [onDownload] opens the Add sheet for something found on a page. */
@Composable
fun BrowserScreen(controller: BrowserController, onDownload: (BrowserEvent.Download) -> Unit, modifier: Modifier = Modifier) {
    if (!controller.available) {
        Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.browser_unavailable), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        }
        return
    }
    val context = LocalContext.current
    val resources by rememberUpdatedState(LocalResources.current)
    val activity = remember(context) { context.activity() }
    val (snackbar, _) = rememberAppSnackbar()
    val scope = rememberCoroutineScope()
    val download by rememberUpdatedState(onDownload)

    LaunchedEffect(controller) { controller.restore() }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    LifecycleStartEffect(controller, activity, dark) {
        activity?.let { controller.attach(it, dark) }
        controller.setVisible(true)
        onStopOrDispose {
            controller.setVisible(false)
            activity?.let(controller::detach)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val many = result.data?.clipData?.takeIf { result.resultCode == Activity.RESULT_OK }?.let { c -> Array<Uri>(c.itemCount) { c.getItemAt(it).uri } }
        controller.onFilesPicked(many ?: WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
    }
    var resend by remember { mutableStateOf<BrowserEvent.AskResend?>(null) }
    resend?.let { ask -> ResendDialog(ask) { resend = null } }
    LaunchedEffect(controller) {
        controller.events.collect { e ->
            when (e) {
                is BrowserEvent.Download -> download(e)
                is BrowserEvent.Note -> scope.launch { snackbar.showSnackbar(resources.getString(e.text)) }
                is BrowserEvent.AskResend -> resend = e
                is BrowserEvent.Saved -> scope.launch { snackbar.showSnackbar(resources.getString(R.string.browser_saved_file, e.name)) }
                is BrowserEvent.Leave -> runCatching { context.startActivity(e.intent) }
                is BrowserEvent.PickFiles -> runCatching { picker.launch(e.params.createIntent()) }.onFailure { controller.onFilesPicked(null) }
            }
        }
    }

    val tab = controller.active
    var panel by remember { mutableStateOf<Panel?>(null) }
    var typing by remember { mutableStateOf<String?>(null) }
    // Clearing the focus is not enough: with a keyboard attached it goes straight back to the address box.
    val page = remember { FocusRequester() }
    val leaveAddress = { page.requestFocus(); Unit }
    val bookmarks by controller.bookmarks.collectAsState(emptyList())
    val history by controller.history.collectAsState(emptyList())

    BackHandler(enabled = controller.fullScreen != null || typing != null || (tab != null && (tab.canGoBack || tab.openerId != null))) {
        if (controller.fullScreen == null && typing != null) leaveAddress() else controller.back()
    }
    // Players put their address in the page some time after it has loaded.
    LaunchedEffect(tab?.id, tab?.url) {
        while (tab != null && tab.url.isNotEmpty()) {
            delay(2_500)
            controller.scan()
        }
    }

    Column(modifier.fillMaxSize().imePadding()) {
        BrowserBar(
            controller, tab, bookmarked = bookmarks.any { it.url == tab?.url },
            onTyping = { typing = it }, onPanel = { panel = it }, onLeave = leaveAddress,
        )
        Box(Modifier.fillMaxWidth().weight(1f).focusRequester(page).focusTarget()) {
            when {
                tab == null -> Unit
                tab.problem != null -> ProblemPage(tab.problem!!, onReload = controller::reload)
                tab.url.isEmpty() -> StartPage(bookmarks, history, onOpen = controller::go)
                else -> PageView(tab)
            }
            if (tab != null && tab.url.isNotEmpty() && tab.progress < 100) {
                val loading = stringResource(R.string.browser_loading)
                LinearProgressIndicator(
                    progress = { tab.progress / 100f },
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter).semantics { contentDescription = loading },
                )
            }
            if (tab != null && typing == null && tab.problem == null && controller.canDownload(tab)) {
                val single = VideoPages.isVideoPage(tab.url)
                val label = if (single || tab.media.size == 1) stringResource(R.string.add_download_button)
                else stringResource(R.string.browser_download_count, tab.media.size)
                val what = stringResource(R.string.browser_download_description)
                Button(
                    onClick = {
                        when {
                            single -> controller.downloadPage(tab)
                            tab.media.size == 1 -> controller.downloadMedia(tab, tab.media.first())
                            else -> panel = Panel.MEDIA
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).heightIn(min = 48.dp)
                        .semantics { contentDescription = "$label. $what"; liveRegion = LiveRegionMode.Polite },
                ) {
                    Icon(DownloadIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(label, modifier = Modifier.padding(start = 8.dp))
                }
            }
            typing?.let { text -> Suggestions(text, bookmarks, history) { leaveAddress(); controller.go(it) } }
        }
    }

    FullScreen(controller, activity)
    controller.pressed?.let { item -> if (tab != null) PressedDialog(controller, tab, item) }
    when (panel) {
        Panel.TABS -> TabsSheet(controller, onDismiss = { panel = null })
        Panel.BOOKMARKS -> PagesSheet(
            R.string.browser_bookmarks, R.string.browser_bookmarks_empty, bookmarks.map { PageRow(it.url, it.title) },
            onOpen = { controller.go(it); panel = null }, onRemove = controller::removeBookmark, onDismiss = { panel = null },
        )
        Panel.HISTORY -> PagesSheet(
            R.string.browser_history, R.string.browser_history_empty, history.map { PageRow(it.url, it.title) },
            onOpen = { controller.go(it); panel = null }, onRemove = controller::removeVisit, onDismiss = { panel = null },
        )
        Panel.MEDIA -> tab?.let { MediaSheet(controller, it, onDismiss = { panel = null }) }
        null -> Unit
    }
}

/** Back, the address, the tabs and the menu. [onTyping] gets the text while the address is being typed, then null. */
@Composable
private fun BrowserBar(
    controller: BrowserController,
    tab: BrowserTab?,
    bookmarked: Boolean,
    onTyping: (String?) -> Unit,
    onPanel: (Panel) -> Unit,
    onLeave: () -> Unit,
) {
    val context = LocalContext.current
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(TextFieldValue()) }
    var openedAt by remember { mutableStateOf(0L) }
    var menu by remember { mutableStateOf(false) }
    val url = tab?.url.orEmpty()
    val insecure = url.startsWith("http://", true)

    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!editing) {
            IconButton(onClick = { controller.back() }, enabled = tab != null && (tab.canGoBack || tab.openerId != null)) {
                Icon(DownloadIcons.Back, contentDescription = stringResource(R.string.browser_back))
            }
        }
        val label = stringResource(R.string.browser_address)
        val notSecure = stringResource(R.string.browser_not_secure)
        OutlinedTextField(
            value = if (editing) text else TextFieldValue(if (url.isEmpty()) "" else AddressInput.displayHost(url)),
            onValueChange = {
                // The tap that opens the box also puts a cursor in the short address shown until then. The whole address stays selected.
                val opening = SystemClock.uptimeMillis() - openedAt < 400 && (it.text == text.text || it.text == AddressInput.displayHost(url))
                if (editing && !opening) { text = it; onTyping(it.text) }
            },
            modifier = Modifier.weight(1f).padding(start = if (editing) 8.dp else 0.dp)
                .onFocusChanged { f ->
                    if (f.isFocused == editing) return@onFocusChanged
                    editing = f.isFocused
                    if (f.isFocused) {
                        openedAt = SystemClock.uptimeMillis()
                        text = TextFieldValue(url, TextRange(0, url.length))
                        onTyping("")
                    } else {
                        onTyping(null)
                    }
                }
                .semantics { contentDescription = label; if (insecure && !editing) stateDescription = notSecure },
            placeholder = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingText = if (insecure && !editing) ({ Text(notSecure, color = MaterialTheme.colorScheme.error) }) else null,
            singleLine = true,
            shape = BrandControlShape,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = {
                val wanted = text.text
                onLeave()
                if (wanted.isNotBlank()) controller.go(wanted)
            }),
            trailingIcon = {
                when {
                    editing -> IconButton(onClick = { text = TextFieldValue(); onTyping("") }) {
                        Icon(DownloadIcons.Close, contentDescription = stringResource(R.string.browser_clear_address))
                    }
                    tab == null || url.isEmpty() -> Unit
                    tab.progress < 100 -> IconButton(onClick = controller::stop) {
                        Icon(DownloadIcons.Close, contentDescription = stringResource(R.string.browser_stop))
                    }
                    else -> IconButton(onClick = controller::reload) {
                        Icon(DownloadIcons.Retry, contentDescription = stringResource(R.string.browser_reload))
                    }
                }
            },
        )
        if (!editing) {
            val tabsText = stringResource(R.string.browser_tabs_description, controller.tabs.size)
            IconButton(onClick = { onPanel(Panel.TABS) }, modifier = Modifier.semantics { contentDescription = tabsText }) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_browser_tabs), contentDescription = null)
                    // The number of tabs, inside the square of the icon.
                    // It keeps the icon's size at any text size; the button's description says it in words.
                    Text(
                        if (controller.tabs.size > 99) "99" else controller.tabs.size.toString(),
                        style = MaterialTheme.typography.labelSmall, fontSize = with(LocalDensity.current) { 11.dp.toSp() }, maxLines = 1,
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(painterResource(R.drawable.ic_more), contentDescription = stringResource(R.string.browser_menu))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable
                    fun item(@StringRes res: Int, enabled: Boolean = true, checked: Boolean? = null, action: () -> Unit) {
                        val state = checked?.let { stringResource(if (it) R.string.browser_on else R.string.browser_off) }
                        DropdownMenuItem(
                            text = { Text(stringResource(res)) },
                            onClick = { menu = false; action() },
                            enabled = enabled,
                            trailingIcon = if (checked == true) ({ Icon(DownloadIcons.Check, contentDescription = null) }) else null,
                            modifier = if (state != null) Modifier.semantics { stateDescription = state } else Modifier,
                        )
                    }
                    val onPage = tab != null && url.isNotEmpty()
                    item(R.string.browser_forward, enabled = tab?.canGoForward == true) { controller.forward() }
                    item(R.string.browser_new_tab) { controller.newTab() }
                    HorizontalDivider()
                    item(if (bookmarked) R.string.browser_remove_bookmark else R.string.browser_add_bookmark, enabled = onPage) {
                        if (bookmarked) controller.removeBookmark(url) else tab?.let(controller::addBookmark)
                    }
                    item(R.string.browser_bookmarks) { onPanel(Panel.BOOKMARKS) }
                    item(R.string.browser_history) { onPanel(Panel.HISTORY) }
                    HorizontalDivider()
                    item(R.string.browser_download_page, enabled = onPage) { tab?.let(controller::downloadPage) }
                    item(R.string.browser_desktop_site, checked = tab?.desktop == true) { controller.setDesktop(tab?.desktop != true) }
                    val blocking = !controller.adsAllowed(url)
                    item(R.string.browser_block_ads_here, enabled = onPage, checked = onPage && blocking) { controller.setAdsAllowed(url, blocking) }
                    HorizontalDivider()
                    item(R.string.browser_share, enabled = onPage) { shareText(context, url) }
                    item(R.string.add_open_in_other, enabled = onPage) { openElsewhere(context, url) }
                }
            }
        }
    }
}

internal fun shareText(context: Context, text: String) {
    runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
}

private fun openElsewhere(context: Context, url: String) {
    runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE), null)) }
}

/** Shows the WebView of [tab]. The view belongs to the controller; this only gives it a place. */
@Composable
private fun PageView(tab: BrowserTab) {
    val view = tab.view
    AndroidView(
        factory = { FrameLayout(it) },
        modifier = Modifier.fillMaxSize().clipToBounds(),
        update = { place ->
            if (place.getChildAt(0) !== view) {
                place.removeAllViews()
                if (view != null) {
                    (view.parent as? ViewGroup)?.removeView(view)
                    place.addView(view)
                }
            }
        },
        onRelease = { it.removeAllViews() },
    )
}

@Composable
private fun ProblemPage(problem: PageProblem, onReload: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(
                when (problem) {
                    PageProblem.CERTIFICATE -> R.string.browser_bad_certificate
                    PageProblem.STOPPED -> R.string.browser_page_stopped
                    PageProblem.UNREACHABLE -> R.string.msg_cloud_unreachable
                },
            ),
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
        )
        Button(onClick = onReload, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.browser_reload)) }
    }
}

/** What an empty tab shows: saved and recent pages, or how the browser helps. */
@Composable
private fun StartPage(bookmarks: List<BrowserBookmark>, history: List<BrowserHistoryEntry>, onOpen: (String) -> Unit) {
    val recent = remember(history) { history.distinctBy { AddressInput.host(it.url) }.take(8) }
    LazyColumn(Modifier.fillMaxSize()) {
        if (bookmarks.isEmpty() && recent.isEmpty()) item {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.browser_start_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(
                    stringResource(R.string.browser_start_text),
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (bookmarks.isNotEmpty()) {
            item { ListHeading(R.string.browser_bookmarks) }
            items(bookmarks.take(12), key = { "b" + it.url }) { PageLine(it.title, it.url, onClick = { onOpen(it.url) }) }
        }
        if (recent.isNotEmpty()) {
            item { ListHeading(R.string.browser_recent) }
            items(recent, key = { "h" + it.url }) { PageLine(it.title, it.url, onClick = { onOpen(it.url) }) }
        }
    }
}

@Composable
internal fun ListHeading(@StringRes res: Int) {
    SectionTitle(stringResource(res), Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
}

@Composable
internal fun PageLine(title: String, url: String, onClick: () -> Unit, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(start = 16.dp, end = if (trailing == null) 16.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                AddressInput.displayHost(url), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        trailing?.invoke()
    }
}

/** Pages seen or saved before that fit what is being typed. Nothing is sent anywhere until Go. */
@Composable
private fun Suggestions(text: String, bookmarks: List<BrowserBookmark>, history: List<BrowserHistoryEntry>, onOpen: (String) -> Unit) {
    val wanted = text.trim()
    val found = remember(wanted, bookmarks, history) {
        if (wanted.isEmpty()) emptyList()
        else (bookmarks.map { PageRow(it.url, it.title) } + history.map { PageRow(it.url, it.title) })
            .filter { it.url.contains(wanted, true) || it.title.contains(wanted, true) }.distinctBy { it.url }.take(8)
    }
    LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        items(found, key = { it.url }) { PageLine(it.title, it.url, onClick = { onOpen(it.url) }) }
    }
}

/** Puts a full-screen video over everything, system bars included, for as long as the page asks for it. */
@Composable
private fun FullScreen(controller: BrowserController, activity: Activity?) {
    val shown = controller.fullScreen
    DisposableEffect(shown, activity) {
        if (shown == null || activity == null) return@DisposableEffect onDispose { }
        val root = activity.window.decorView as ViewGroup
        val holder = FrameLayout(activity).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            keepScreenOn = true
            (shown.view.parent as? ViewGroup)?.removeView(shown.view)
            addView(shown.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(holder, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val bars = WindowCompat.getInsetsController(activity.window, root)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        val before = activity.requestedOrientation
        // Turning the phone turns the video, also when auto-rotate is off.
        activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
        onDispose {
            holder.removeAllViews()
            root.removeView(holder)
            bars.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = before
        }
    }
}

/** A file that answers a form can only be had by sending the form again. */
@Composable
private fun ResendDialog(ask: BrowserEvent.AskResend, close: () -> Unit) {
    val no = { close(); ask.onNo() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = no,
        title = { Text(stringResource(R.string.browser_resend_title)) },
        text = { Text(stringResource(R.string.browser_resend_text, ask.site)) },
        confirmButton = {
            dev.grabline.app.ui.theme.TextButton(onClick = { close(); ask.onYes() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.browser_resend_yes)) }
        },
        dismissButton = {
            dev.grabline.app.ui.theme.TextButton(onClick = no, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.browser_cancel)) }
        },
    )
}

/** What to do with a link or picture that was pressed and held. */
@Composable
private fun PressedDialog(controller: BrowserController, tab: BrowserTab, item: PressedItem) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val close = { controller.pressed = null }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = close,
        title = { Text(AddressInput.displayHost(item.link ?: item.image.orEmpty()), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                @Composable
                fun choice(@StringRes res: Int, action: () -> Unit) = Text(
                    stringResource(res), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { close(); action() }.heightIn(min = 48.dp).padding(vertical = 12.dp),
                )
                item.link?.let { link ->
                    choice(R.string.browser_download_link) { controller.downloadLink(tab, link) }
                    choice(R.string.browser_open_new_tab) { controller.newTab(link, opener = tab) }
                    choice(R.string.browser_copy_link) { clipboard.setText(AnnotatedString(link)) }
                    choice(R.string.browser_share_link) { shareText(context, link) }
                }
                item.image?.let { image -> choice(R.string.browser_download_picture) { controller.downloadLink(tab, image, image = true) } }
            }
        },
        confirmButton = {
            dev.grabline.app.ui.theme.TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.browser_cancel)) }
        },
    )
}
