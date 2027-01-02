package dev.grabline.app.ui.browser

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.WebViewCompat
import dev.grabline.app.R
import dev.grabline.app.browser.AdBlocker
import dev.grabline.app.browser.AddressInput
import dev.grabline.app.browser.BrowserVisit
import dev.grabline.app.browser.FoundMedia
import dev.grabline.app.browser.MediaFinder
import dev.grabline.app.browser.MediaKind
import dev.grabline.app.browser.Sites
import dev.grabline.app.browser.VideoPages
import dev.grabline.app.browser.WebViewSession
import dev.grabline.app.data.AppSettings
import dev.grabline.app.data.BrowserBookmark
import dev.grabline.app.data.BrowserDao
import dev.grabline.app.data.BrowserHistoryEntry
import dev.grabline.app.data.BrowserTabRow
import dev.grabline.app.engine.dispositionName
import dev.grabline.app.engine.fileNameFor
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONTokener

/** What the page in a tab is held up by, shown over it. */
enum class PageProblem { CERTIFICATE, STOPPED, UNREACHABLE }

/** One open tab. The page itself ([view]) exists only while the tab is among the few kept loaded. */
class BrowserTab(val id: Long, url: String = "", title: String = "", desktop: Boolean = false) {
    /** The address on screen; empty on the start page. */
    var url by mutableStateOf(url)
        internal set
    var title by mutableStateOf(title)
        internal set
    var progress by mutableStateOf(100)
        internal set
    var canGoBack by mutableStateOf(false)
        internal set
    var canGoForward by mutableStateOf(false)
        internal set
    var desktop by mutableStateOf(desktop)
        internal set
    var media by mutableStateOf<List<FoundMedia>>(emptyList())
        internal set
    var problem by mutableStateOf<PageProblem?>(null)
        internal set
    var view by mutableStateOf<WebView?>(null)
        internal set

    internal val finder = MediaFinder()
    internal var saved: Bundle? = null
    internal var usedAt = 0L
    internal var openerId: Long? = null
    /** A bare name typed by the user goes to https; when that fails it may be tried once over http. */
    internal var plainFallback: String? = null
    internal var stoppedAt = 0L
    /** The last page that really came on screen. A WebView's own address may already be that of a file about to download. */
    internal var shownPage: String? = null

    /** Read off the main thread while the page loads its parts. */
    @Volatile internal var pageUrl: String = url
    @Volatile internal var finderPage: String = url
    /** The page did not load: what is on screen is the web engine's own error page. */
    @Volatile internal var failed = false
}

sealed interface BrowserEvent {
    /** Open the Add sheet for [links]. */
    data class Download(val links: List<String>, val title: String?, val visit: BrowserVisit) : BrowserEvent
    data class Note(@StringRes val text: Int) : BrowserEvent
    /** Getting a file again means sending a form again, which could also be an order: only after [onYes]. */
    class AskResend(val site: String, val onYes: () -> Unit, val onNo: () -> Unit) : BrowserEvent
    /** A file made inside a page was saved as [name]. */
    data class Saved(val name: String) : BrowserEvent
    /** Leave the app for a mail, phone or message link the user tapped. */
    data class Leave(val intent: Intent) : BrowserEvent
    data class PickFiles(val params: WebChromeClient.FileChooserParams) : BrowserEvent
}

/** What a long press landed on. */
data class PressedItem(val link: String?, val image: String?)

/** A video shown over the whole screen. */
class FullScreenView(val view: View, val onHidden: WebChromeClient.CustomViewCallback)

/**
 * The built-in browser: its tabs, and one WebView for each of the last few used ones. It lives as long as the app does,
 * so moving between screens keeps the pages. Main thread only, except [intercept].
 *
 * Pages get no way into the app: no native bridge, no file or content access, no camera, microphone or location, and
 * no opening of other apps except mail and phone links the user tapped.
 */
class BrowserController(
    private val app: Application,
    private val dao: BrowserDao,
    private val settings: AppSettings,
    private val session: WebViewSession,
    private val blocker: AdBlocker,
    private val scope: CoroutineScope,
    /** Keeps a file a page made: its name, its type, the file, and the page's address. Returns the name it got. */
    private val keepFile: (suspend (String?, String?, File, String) -> String)? = null,
) {
    private val main = Handler(Looper.getMainLooper())
    private var dark = false
    private val context = MutableContextWrapper(themed(app))

    val tabs = mutableStateListOf<BrowserTab>()
    var activeId by mutableStateOf<Long?>(null)
        private set
    val active: BrowserTab? get() = tabs.firstOrNull { it.id == activeId }

    var fullScreen by mutableStateOf<FullScreenView?>(null)
        private set
    var pressed by mutableStateOf<PressedItem?>(null)

    private val eventChannel = Channel<BrowserEvent>(Channel.BUFFERED)
    val events: Flow<BrowserEvent> = eventChannel.receiveAsFlow()

    /** True while something outside the browser asked for it to come on screen. */
    val showRequest = MutableStateFlow(false)

    /** False on a phone whose WebView is missing or switched off. */
    val available: Boolean by lazy { runCatching { WebViewCompat.getCurrentWebViewPackage(app) }.getOrNull() != null }

    val bookmarks = dao.observeBookmarks()
    val history = dao.observeHistory(HISTORY_KEEP)

    @Volatile private var blockAds = true
    @Volatile private var allowedSites: Set<String> = emptySet()
    private var keepHistory = true
    private var engine = AddressInput.DEFAULT_ENGINE
    private var nextId = 1L
    private var starting = false
    private var restored = false
    /** The web engine is loaded. Until then a tab only knows its address. */
    private var ready = false
    private var visible = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var saveJob: Job? = null

    init {
        scope.launch { settings.observe(AppSettings.BLOCK_ADS).collect { blockAds = it } }
        scope.launch { settings.observe(AppSettings.ADS_ALLOWED_ON).collect { v -> allowedSites = v.split('\n').filter { it.isNotBlank() }.toSet() } }
        scope.launch(Dispatchers.Main) { settings.observe(AppSettings.BROWSER_HISTORY).collect { keepHistory = it } }
        scope.launch(Dispatchers.Main) { settings.observe(AppSettings.SEARCH_ENGINE).collect { engine = it } }
    }

    // ---- tabs ----

    /** Brings back the tabs of the last time, once. Pages load only when their tab is looked at. */
    fun restore() {
        if (starting) return
        starting = true
        // In the app's scope: leaving the screen half way must not leave the browser half started.
        scope.launch(Dispatchers.Main) {
            runCatching { dao.trimHistory(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(HISTORY_DAYS), HISTORY_KEEP) }
            val rows = runCatching { dao.tabs() }.getOrDefault(emptyList())
            // A link may have been opened while the rows were read: it stays in front.
            val already = tabs.toList()
            val old = rows.map { BrowserTab(nextId++, it.url, it.title, it.desktop) }
            tabs.addAll(0, old)
            if (already.isEmpty()) activeId = old.getOrNull(rows.indexOfFirst { it.active })?.id ?: old.lastOrNull()?.id
            restored = true
            if (tabs.isEmpty()) newTab() else save()
            // The first use loads the whole web engine from storage, seconds on a slow phone: never on the main thread.
            if (available) withContext(Dispatchers.IO) { runCatching { WebSettings.getDefaultUserAgent(app) } }
            ready = true
            wake()
        }
    }

    fun newTab(url: String? = null, front: Boolean = true, opener: BrowserTab? = null): BrowserTab {
        val tab = BrowserTab(nextId++).apply { openerId = opener?.id }
        val at = opener?.let { o -> tabs.indexOfFirst { it.id == o.id } + 1 }?.takeIf { it > 0 } ?: tabs.size
        tabs.add(at, tab)
        if (front) select(tab.id)
        if (url != null) load(tab, url)
        save()
        return tab
    }

    fun select(id: Long) {
        if (tabs.none { it.id == id }) return
        if (activeId != id) {
            leaveFullScreen()
            active?.view?.onPause()
            activeId = id
        }
        wake()
        save()
    }

    fun close(id: Long) {
        val at = tabs.indexOfFirst { it.id == id }
        if (at < 0) return
        val tab = tabs[at]
        val wasActive = id == activeId
        if (wasActive) leaveFullScreen()
        drop(tab, keepState = false)
        tabs.removeAt(at)
        if (tabs.isEmpty()) {
            activeId = null
            newTab()
        } else if (wasActive) {
            activeId = null
            select(tab.openerId?.takeIf { o -> tabs.any { it.id == o } } ?: tabs[at.coerceAtMost(tabs.lastIndex)].id)
        }
        save()
    }

    fun closeAll() {
        leaveFullScreen()
        tabs.forEach { drop(it, keepState = false) }
        tabs.clear()
        activeId = null
        newTab()
    }

    // ---- navigation ----

    /** Text from the address box: an address opens, words are searched. */
    fun go(text: String) {
        val address = AddressInput.address(text)
        val tab = active ?: newTab()
        val target = address ?: AddressInput.searchUrl(text, engine)
        val bare = address != null && !text.trim().startsWith("http", ignoreCase = true)
        load(tab, target)
        tab.plainFallback = if (bare && target.startsWith("https://")) target else null
    }

    /** Opens [url] from elsewhere in the app, in a tab of its own unless an empty one is in front, and shows the browser. */
    fun open(url: String) {
        val tab = active?.takeIf { it.url.isEmpty() }
        if (tab != null) load(tab, url) else newTab(url)
        showRequest.value = true
    }

    /** Words from a paste box elsewhere in the app. */
    fun search(text: String) = open(AddressInput.resolve(text, engine))

    private fun load(tab: BrowserTab, url: String) {
        if (!isWeb(url)) return
        tab.plainFallback = null
        tab.problem = null
        tab.url = url
        tab.pageUrl = url
        tab.saved = null
        tab.progress = 5
        save()
        // Not ready yet: [wake] opens the address as soon as the engine is there.
        if (!ready) return
        val view = tab.view ?: create(tab) ?: return
        view.loadUrl(url)
    }

    fun reload() {
        val tab = active ?: return
        tab.problem = null
        val view = tab.view
        if (view == null) wake() else if (view.url.isNullOrEmpty()) load(tab, tab.url) else view.reload()
    }

    fun stop() { active?.view?.stopLoading() }

    fun forward() {
        val tab = active ?: return
        val view = tab.view?.takeIf { it.canGoForward() } ?: return
        tab.problem = null
        view.goForward()
    }

    /** One step back: out of a full-screen video, to the previous page, or to the tab this one was opened from. False when there is none. */
    fun back(): Boolean {
        if (fullScreen != null) {
            leaveFullScreen()
            return true
        }
        val tab = active ?: return false
        val view = tab.view
        if (view != null && view.canGoBack()) {
            tab.problem = null
            view.goBack()
            return true
        }
        if (tab.openerId != null && tabs.any { it.id == tab.openerId }) {
            close(tab.id)
            return true
        }
        return false
    }

    fun setDesktop(on: Boolean) {
        val tab = active ?: return
        tab.desktop = on
        tab.view?.let { v ->
            v.settings.userAgentString = userAgent(on)
            v.reload()
        }
        save()
    }

    fun adsAllowed(url: String): Boolean = Sites.of(AddressInput.host(url)) in allowedSites

    fun setAdsAllowed(url: String, allowed: Boolean) {
        val site = Sites.of(AddressInput.host(url)).ifEmpty { return }
        val sites = if (allowed) allowedSites + site else allowedSites - site
        allowedSites = sites
        scope.launch { settings.set(AppSettings.ADS_ALLOWED_ON, sites.joinToString("\n")) }
        reload()
    }

    // ---- bookmarks and history ----

    fun addBookmark(tab: BrowserTab) {
        if (tab.url.isEmpty()) return
        val row = BrowserBookmark(url = tab.url, title = tab.title.ifBlank { AddressInput.displayHost(tab.url) }, createdAt = System.currentTimeMillis())
        scope.launch { dao.addBookmark(row) }
    }

    fun removeBookmark(url: String) { scope.launch { dao.removeBookmark(url) } }

    fun removeVisit(url: String) { scope.launch { dao.removeVisit(url) } }

    /** History, cookies (and with them every sign-in), saved site data, cache and the open tabs. */
    suspend fun clearData() {
        dao.clearHistory()
        runCatching {
            val open = tabs.firstNotNullOfOrNull { it.view }
            (open ?: WebView(app)).apply { clearCache(true) }.also { if (open == null) it.destroy() }
        }
        closeAll()
        runCatching {
            WebStorage.getInstance().deleteAllData()
            val cookies = CookieManager.getInstance()
            cookies.removeAllCookies(null)
            cookies.flush()
        }
    }

    private fun remember(tab: BrowserTab) {
        if (!keepHistory || !isWeb(tab.url) || tab.problem != null || tab.failed) return
        val row = BrowserHistoryEntry(tab.url, tab.title.ifBlank { AddressInput.displayHost(tab.url) }, System.currentTimeMillis())
        scope.launch { dao.addVisit(row) }
    }

    // ---- on and off screen ----

    private var host: Context? = null

    /** Pages read light or dark from the theme of their context, and the app's own window theme is always a dark one. */
    private fun themed(base: Context): Context =
        ContextThemeWrapper(base, if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)

    /** The browser is on screen in [activity], in GrabLine's [dark] or light look. */
    fun attach(activity: Context, dark: Boolean) {
        val changed = this.dark != dark
        this.dark = dark
        host = activity
        context.baseContext = themed(activity)
        if (changed) tabs.forEach { t -> t.view?.let { it.dispatchConfigurationChanged(it.resources.configuration) } }
    }

    fun detach(activity: Context) {
        if (host !== activity) return
        host = null
        context.baseContext = themed(app)
    }

    /** The browser came on screen ([shown]) or left it. A page in the background stops playing and working. */
    fun setVisible(shown: Boolean) {
        visible = shown
        if (shown) {
            if (restored && tabs.isEmpty()) newTab()
            wake()
        } else {
            leaveFullScreen()
            active?.view?.onPause()
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    /** Makes sure the tab in front has its page, and lets go of pages not used for longest. */
    private fun wake() {
        val tab = active ?: return
        tab.usedAt = SystemClock.elapsedRealtime()
        if (tab.view == null && tab.url.isNotEmpty() && visible && ready && tab.problem == null) {
            val view = create(tab)
            val state = tab.saved
            tab.saved = null
            if (view != null && (state == null || view.restoreState(state) == null)) view.loadUrl(tab.url)
        }
        if (visible) tab.view?.onResume()
        tabs.filter { it.view != null && it.id != activeId }.sortedByDescending { it.usedAt }.drop(LIVE_PAGES - 1).forEach { drop(it, keepState = true) }
    }

    private fun drop(tab: BrowserTab, keepState: Boolean) {
        val view = tab.view ?: return
        tab.saved = if (keepState) Bundle().also { view.saveState(it) } else null
        tab.view = null
        tab.progress = 100
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        view.webChromeClient = null
        view.destroy()
    }

    private fun save() {
        if (!restored) return
        saveJob?.cancel()
        val rows = tabs.filter { it.url.isNotEmpty() }.mapIndexed { i, t -> BrowserTabRow(t.id, i, t.url, t.title, t.desktop, t.id == activeId) }
        saveJob = scope.launch {
            delay(500)
            runCatching { dao.replaceTabs(rows) }
        }
    }

    // ---- downloads ----

    /** True when the page on screen has something the Download button can offer. */
    fun canDownload(tab: BrowserTab): Boolean = tab.url.isNotEmpty() && (VideoPages.isVideoPage(tab.url) || tab.media.isNotEmpty())

    /** The page itself, for the video engine to look at. */
    fun downloadPage(tab: BrowserTab) = send(
        BrowserEvent.Download(
            listOf(tab.url), null,
            BrowserVisit(tab.url, knownVideo = true, playing = tab.finder.playing?.url, title = tab.title.trim().takeIf { it.isNotEmpty() }),
        ),
    )

    fun downloadMedia(tab: BrowserTab, item: FoundMedia) {
        // The site knows the video's own title; the page's may be about something else.
        if (item.player) return send(BrowserEvent.Download(listOf(item.url), null, BrowserVisit(tab.url, knownVideo = true)))
        val ending = item.name.substringAfterLast('.', "")
        val title = tab.title.trim().takeIf { it.isNotEmpty() && (tab.media.size == 1 || item.kind == MediaKind.STREAM) }
        // A stream gets its ending from the video engine; a file keeps the one it has.
        val name = title?.let { if (item.kind == MediaKind.STREAM || ending.isEmpty()) it else "$it.$ending" }
        send(BrowserEvent.Download(listOf(item.url), name, BrowserVisit(tab.url, knownVideo = true)))
    }

    fun downloadLink(tab: BrowserTab, url: String, image: Boolean = false) {
        if (!isWeb(url) && !url.startsWith("magnet:", true)) {
            touched = true // chosen in GrabLine's own menu
            return savePageFile(tab, url, null)
        }
        send(BrowserEvent.Download(listOf(url), null, BrowserVisit(tab.url, knownFile = image)))
    }

    private fun onDownload(tab: BrowserTab, url: String, disposition: String?, mime: String?) {
        // The page stays, so what was found on it still counts.
        tab.finder.undoReset()
        tab.media = tab.finder.found
        val page = tab.shownPage ?: tabs.firstOrNull { it.id == tab.openerId }?.url ?: url
        tab.pageUrl = page
        tab.finderPage = page
        if (!isWeb(url)) {
            savePageFile(tab, url, dispositionName(disposition)) { closeIfEmpty(tab) }
            return
        } else {
            val name = dispositionName(disposition)
            val download = BrowserEvent.Download(listOf(url), name, BrowserVisit(page, knownFile = true, mimeType = mime?.takeIf { it.isNotBlank() }))
            val view = tab.view
            if (view == null || keepFile == null) {
                send(download)
            } else {
                scope.launch(Dispatchers.Main) {
                    val form = runCatching { PageFiles.isFormAnswer(view, url) }.getOrDefault(false)
                    if (form) askToResend(tab, url, name ?: fileNameFor(null, url), download) else { send(download); closeIfEmpty(tab) }
                }
                return
            }
        }
        closeIfEmpty(tab)
    }

    private fun askToResend(tab: BrowserTab, url: String, name: String, download: BrowserEvent) = send(
        BrowserEvent.AskResend(
            AddressInput.displayHost(url),
            onYes = {
                touched = true
                savePageFile(tab, url, name, orElse = download) { closeIfEmpty(tab) }
            },
            onNo = { closeIfEmpty(tab) },
        ),
    )

    private var savingPageFile = false

    /** The person touched a page since the last file a page made. Without it, a page could save file after file by itself. */
    private var touched = false

    /** Only for the page on screen, one file at a time and one for each touch. [done] runs when it is over. */
    private fun savePageFile(
        tab: BrowserTab, url: String, name: String?, orElse: BrowserEvent = BrowserEvent.Note(R.string.browser_built_in_page), done: () -> Unit = {},
    ) {
        val view = tab.view
        val keep = keepFile
        if (view == null || keep == null || (isWeb(url) && orElse !is BrowserEvent.Download)) {
            send(BrowserEvent.Note(R.string.browser_built_in_page))
            return done()
        }
        if (savingPageFile || !touched || tab.id != activeId) return done()
        touched = false
        savingPageFile = true
        val page = tab.url
        scope.launch(Dispatchers.Main) {
            var file: File? = null
            try {
                file = File.createTempFile("page", ".part", app.cacheDir)
                val made = PageFiles.read(view, url, file)
                send(BrowserEvent.Saved(keep(name ?: made.name, made.type, file, page)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                send(orElse)
            } finally {
                savingPageFile = false
                file?.delete()
                done()
            }
        }
    }

    /** A window that was opened only to start a download has nothing to show. */
    private fun closeIfEmpty(tab: BrowserTab) {
        val shown = tab.shownPage
        if (shown != null) {
            tab.url = shown
        } else if (tab.openerId != null) {
            main.post { close(tab.id) }
        } else {
            // The address was a file, typed or opened from elsewhere: back to the start page.
            tab.url = ""
            tab.title = ""
            tab.pageUrl = ""
            save()
        }
    }

    private fun send(event: BrowserEvent) { eventChannel.trySend(event) }

    fun onFilesPicked(uris: Array<Uri>?) {
        fileCallback?.onReceiveValue(uris)
        fileCallback = null
    }

    fun leaveFullScreen() {
        val f = fullScreen ?: return
        fullScreen = null
        f.onHidden.onCustomViewHidden()
    }

    /** Looks for video and audio elements and embedded players in the page; their addresses do not always show in its requests. */
    fun scan() {
        val tab = active ?: return
        val view = tab.view ?: return
        view.evaluateJavascript(SCAN) { result ->
            val before = tab.media.size
            runCatching {
                val list = JSONArray(JSONTokener(result ?: "\"[]\"").nextValue() as? String ?: "[]")
                for (i in 0 until list.length()) list.getJSONObject(i).let {
                    if (it.optBoolean("f")) tab.finder.onPlayer(it.getString("u")) else tab.finder.onElement(it.getString("u"), it.getBoolean("a"))
                }
            }
            val found = tab.finder.found
            if (found.size != before) tab.media = found
        }
    }

    // ---- the pages ----

    private fun userAgent(desktop: Boolean): String? {
        val own = runCatching { WebSettings.getDefaultUserAgent(app) }.getOrNull() ?: return null
        return if (desktop) WebViewSession.desktop(own) else session.userAgent
    }

    @SuppressLint("SetJavaScriptEnabled") // A browser needs it. No native object is ever handed to a page.
    private fun create(tab: BrowserTab): WebView? {
        if (!available) return null
        val view = runCatching { WebView(context) }.getOrNull() ?: return null
        view.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        with(view.settings) {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = userAgent(tab.desktop)
        }
        view.webViewClient = Client(tab)
        view.webChromeClient = Chrome(tab)
        view.setDownloadListener { url, _, disposition, mime, _ -> onDownload(tab, url, disposition, mime) }
        view.setOnLongClickListener { onLongPress(view) }
        view.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) touched = true
            false
        }
        view.setOnKeyListener { _, _, e ->
            if (e.action == KeyEvent.ACTION_UP) touched = true // a keyboard or a screen reader's switch
            false
        }
        tab.view = view
        return view
    }

    private fun onLongPress(view: WebView): Boolean {
        val hit = view.hitTestResult
        return when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> hit.extra?.let { pressed = PressedItem(it, null); true } ?: false
            WebView.HitTestResult.IMAGE_TYPE -> hit.extra?.let { pressed = PressedItem(null, it); true } ?: false
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                val image = hit.extra
                view.requestFocusNodeHref(
                    Handler(Looper.getMainLooper()) { m ->
                        val link = m.data.getString("url")
                        if (link != null || image != null) pressed = PressedItem(link, image)
                        true
                    }.obtainMessage(),
                )
                true
            }
            else -> false
        }
    }

    /** Runs on a WebView thread for every part of a page. */
    private fun intercept(tab: BrowserTab, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        if (request.isForMainFrame) {
            tab.finder.reset()
            tab.finderPage = url
            tab.pageUrl = url
            tab.failed = false
        }
        val page = tab.pageUrl
        if (blockAds && Sites.of(AddressInput.host(page)) !in allowedSites && blocker.shouldBlock(url, page, request.isForMainFrame)) {
            return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        // The page itself is no media, even at "/wiki/File:Film.webm". A real video opened by itself is found as its <video> element.
        if (!request.isForMainFrame && tab.finder.onRequest(url)) main.post { tab.media = tab.finder.found }
        return null
    }

    /** A page moved on without loading a new document (YouTube, Instagram...), or came back from the page history. */
    private fun onAddress(tab: BrowserTab, url: String) {
        if (tab.finderPage != url) {
            if (tab.finderPage.substringBefore('#') != url.substringBefore('#')) tab.finder.reset()
            tab.finderPage = url
        }
        tab.pageUrl = url
        tab.url = if (isWeb(url)) url else ""
        tab.media = tab.finder.found
    }

    private inner class Client(private val tab: BrowserTab) : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = intercept(tab, request)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            val scheme = request.url.scheme?.lowercase()
            if (scheme == "http" || scheme == "https") {
                // A window that turns out to be an advertisement closes again.
                if (blockAds && tab.openerId != null && tab.shownPage == null && blocker.isAdHost(AddressInput.host(url)) &&
                    !adsAllowed(tabs.firstOrNull { it.id == tab.openerId }?.url.orEmpty())
                ) {
                    main.post { close(tab.id) }
                    return true
                }
                return false
            }
            if (!request.isForMainFrame && !request.hasGesture()) return true
            when (scheme) {
                "magnet" -> {
                    send(BrowserEvent.Download(listOf(url), null, BrowserVisit(tab.pageUrl)))
                    closeIfEmpty(tab)
                }
                "mailto", "tel", "sms", "smsto" -> if (request.hasGesture()) {
                    val action = if (scheme == "tel") Intent.ACTION_DIAL else Intent.ACTION_SENDTO
                    send(BrowserEvent.Leave(Intent(action, Uri.parse(url))))
                }
                "intent" -> {
                    // Pages may name a web address for when the app is not there; that is the only part used.
                    val web = runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") }.getOrNull()
                    if (web != null && isWeb(web)) view.loadUrl(web) else if (request.hasGesture()) send(BrowserEvent.Note(R.string.browser_other_app))
                }
                "about", "blob", "data", "javascript" -> return false
                else -> if (request.hasGesture()) send(BrowserEvent.Note(R.string.browser_other_app))
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            // The web engine reports its own error page as a page too; the problem stays up over that one.
            if (!tab.failed) tab.problem = null
            tab.title = ""
            onAddress(tab, url)
            steps(view)
        }

        private fun steps(view: WebView) {
            tab.canGoBack = view.canGoBack()
            tab.canGoForward = view.canGoForward()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            val moved = tab.url != url
            onAddress(tab, url)
            if (isWeb(url)) tab.shownPage = url
            steps(view)
            if (moved) {
                if (!tab.failed) view.title?.let { tab.title = it }
                remember(tab)
                save()
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            tab.plainFallback = null
            view.title?.takeIf { it != url && !tab.failed }?.let { tab.title = it }
            steps(view)
            remember(tab)
            save()
            if (tab.id == activeId) scan()
            view.evaluateJavascript(PageFiles.HOOK, null)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            val typed = tab.plainFallback
            if (!request.isForMainFrame) return
            tab.failed = true
            tab.title = ""
            tab.plainFallback = null
            if (typed != null && error.errorCode in listOf(ERROR_CONNECT, ERROR_TIMEOUT)) {
                view.loadUrl("http://" + typed.removePrefix("https://"))
            } else if (tab.problem == null) {
                // Said in the app's own words and language, in place of the web engine's bare error page.
                tab.problem = PageProblem.UNREACHABLE
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            // Only the page itself: a broken part of a page is simply missing.
            if (error.url == tab.pageUrl || view.url.isNullOrEmpty()) {
                tab.problem = PageProblem.CERTIFICATE
                tab.url = error.url
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            val now = SystemClock.elapsedRealtime()
            val again = now - tab.stoppedAt < 30_000
            tab.stoppedAt = now
            tab.saved = null
            if (tab.view === view) tab.view = null
            tab.progress = 100
            if (tab.id == activeId) fullScreen = null
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
            // Once is reloaded quietly; a page that keeps failing says so instead of trying for ever.
            if (again) tab.problem = PageProblem.STOPPED else if (tab.id == activeId) main.post { wake() }
            return true
        }
    }

    private inner class Chrome(private val tab: BrowserTab) : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) { tab.progress = newProgress }

        override fun onReceivedTitle(view: WebView, title: String?) {
            if (!title.isNullOrBlank() && title != view.url && !tab.failed) tab.title = title
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            if (!isUserGesture) return false
            val fresh = newTab(front = true, opener = tab)
            val target = create(fresh)
            if (target == null) {
                close(fresh.id)
                return false
            }
            (resultMsg.obj as WebView.WebViewTransport).webView = target
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) { if (tab.openerId != null) close(tab.id) }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (fullScreen != null || tab.id != activeId || !visible) callback.onCustomViewHidden()
            else fullScreen = FullScreenView(view, callback)
        }

        override fun onHideCustomView() { fullScreen = null }

        /** Instead of Android's large grey play sign behind every video that has no picture yet. */
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override fun onShowFileChooser(webView: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            onFilesPicked(null)
            fileCallback = callback
            send(BrowserEvent.PickFiles(params))
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) = request.deny()

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)
    }

    private companion object {
        /** Pages kept loaded at once; phones with little memory close the app otherwise. */
        const val LIVE_PAGES = 3
        const val HISTORY_KEEP = 1000
        const val HISTORY_DAYS = 90L
        const val SCAN = "(function(){var r=[];document.querySelectorAll('video,audio').forEach(function(m){" +
            "var a=m.tagName==='AUDIO';var l=[m.currentSrc||m.src];m.querySelectorAll('source').forEach(function(s){l.push(s.src)});" +
            "l.forEach(function(u){if(u&&u.indexOf('http')===0)r.push({u:u,a:a})})});r=r.slice(0,20);" +
            "var n=0;document.querySelectorAll('iframe').forEach(function(f){if(f.src.indexOf('http')===0&&f.src.length<2000&&n++<50)" +
            "r.push({u:f.src,f:true})});return JSON.stringify(r)})()"

        fun isWeb(url: String) = url.startsWith("https://", true) || url.startsWith("http://", true)
    }
}
