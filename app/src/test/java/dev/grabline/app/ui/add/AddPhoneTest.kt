package dev.grabline.app.ui.add

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import dev.grabline.app.browser.BrowserVisit
import dev.grabline.app.data.AppSettings
import dev.grabline.app.data.PairedPc
import dev.grabline.app.engine.PhoneEngine
import dev.grabline.app.engine.video.EngineUpdateState
import dev.grabline.app.engine.video.VideoAnalysis
import dev.grabline.app.engine.video.VideoDownload
import dev.grabline.app.engine.video.VideoEngine
import dev.grabline.app.engine.video.VideoException
import dev.grabline.app.engine.video.VideoFailure
import dev.grabline.app.engine.video.VideoProgress
import dev.grabline.app.engine.video.VideoText
import dev.grabline.app.remote.PcRemote
import dev.grabline.app.ui.downloads.FakePcRemote
import dev.grabline.app.ui.downloads.FakePhoneEngine
import dev.grabline.app.ui.downloads.PHONE_ID
import dev.grabline.app.ui.entry.LinkKind
import dev.grabline.app.ui.entry.LinkProbe
import dev.grabline.app.ui.settings.RulesCodec
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class PcsRemote(list: List<PairedPc>) : PcRemote by FakePcRemote() {
    override val pcs: Flow<List<PairedPc>> = MutableStateFlow(list)
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddPhoneTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var settings: AppSettings
    private val phone = FakePhoneEngine()
    private val video = "https://www.youtube.com/watch?v=abc"
    private val file = "https://example.com/a.zip"
    private val song = "https://example.com/a.mp3"

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val f = File.createTempFile("add-phone", ".preferences_pb").also { it.delete() }
        settings = AppSettings(PreferenceDataStoreFactory.create(scope = scope) { f })
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        scope.cancel()
    }

    private fun pc(id: String) = PairedPc(
        pcId = id, name = "PC $id", fingerprint = "f", deviceId = "d", addresses = listOf("10.0.0.2"),
        port = 1, protocolVersion = 6, pairedAt = 0,
    )

    private fun vm(links: List<String>, pcs: List<PairedPc> = emptyList()) =
        AddViewModel(PcsRemote(pcs), settings, SavedStateHandle(), phone).also { it.init(links, null) }

    private fun probedVm(link: String, probe: LinkProbe) =
        AddViewModel(PcsRemote(emptyList()), settings, SavedStateHandle(), phone, probe).also { it.init(listOf(link), null) }

    private fun AddViewModel.await(cond: (AddUiState) -> Boolean = { true }): AddUiState =
        runBlocking { withTimeout(10_000) { state.first { it.ready && it.links.isNotEmpty() && cond(it) } } }

    @Test fun phoneIsTheTargetWhenNoPcIsPaired() {
        val s = vm(listOf(file)).await()
        assertTrue(s.deviceIsPhone && s.phoneAvailable && s.canStart)
        assertFalse(s.showQuality)
    }

    @Test fun defaultDeviceSettingPicksPhoneOverPc() {
        runBlocking { settings.set(AppSettings.DEFAULT_DEVICE, "phone") }
        assertTrue(vm(listOf(file), listOf(pc("a"))).await().deviceIsPhone)
    }

    @Test fun rulesChooseTheDeviceByType() {
        runBlocking {
            settings.set(AppSettings.DEFAULT_DEVICE, "a")
            settings.set(AppSettings.RULES, RulesCodec.encode(mapOf("music" to "phone", "torrent" to "b")))
        }
        val pcs = listOf(pc("a"), pc("b"))
        // The saved rules can arrive a moment after the first state; wait for the settled choice.
        assertTrue(vm(listOf(song), pcs).await { it.deviceIsPhone }.deviceIsPhone)
        assertEquals("b", vm(listOf("magnet:?xt=urn:btih:abc"), pcs).await { it.selectedPcId == "b" }.selectedPcId)
        assertEquals("a", vm(listOf(file), pcs).await { it.selectedPcId != null }.selectedPcId)
    }

    @Test fun manyLinksMakeManyAdds() {
        val links = listOf(file, song, "https://example.com/b.zip")
        val vm = vm(links)
        vm.await { it.canStart } // a press before the button is enabled is ignored
        vm.startNow()
        val s = vm.await { it.sent != null }
        assertEquals(links, phone.added.map { it.url })
        assertEquals(SendOutcome.ADDED_ON_PHONE, s.sent?.outcome)
        assertEquals(3, s.sent?.count)
        assertEquals(PHONE_ID, runBlocking { settings.observe(AddViewModel.LAST_PC).first() })
    }

    @Test fun savedFolderIsPassedOnlyWhenItIsATree() {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMovies"
        val vm = vm(listOf(file))
        vm.await()
        vm.selectPhoneFolder(tree)
        vm.await { it.phoneFolder == tree }
        vm.startNow()
        vm.await { it.sent != null }
        assertEquals(tree, phone.added.single().folderUri)
    }

    @Test fun videoLinksGoToThePhoneWithTheChosenQuality() {
        val vm = vm(listOf(video, file), listOf(pc("a")))
        vm.await()
        vm.selectPhone()
        val s = vm.await { it.deviceIsPhone }
        assertEquals(2, s.phoneAddCount)
        assertTrue(s.showQuality)
        vm.selectQuality("720p")
        vm.await { it.quality == "720p" }
        vm.startNow()
        vm.await { it.sent != null }
        assertEquals(listOf(video, file), phone.added.map { it.url })
        assertEquals("720p", phone.added[0].quality)
        assertEquals(null, phone.added[1].quality)
    }

    @Test fun drmLinkIsRefusedUpFrontOnThePhone() {
        val vm = vm(listOf("https://www.netflix.com/watch/123"), listOf(pc("a")))
        vm.await()
        vm.selectPhone()
        val s = vm.await { it.deviceIsPhone }
        assertEquals("Netflix protects its media with DRM. GrabLine can't download it", s.blockedMessage)
        assertTrue(s.notDownloadable)
        assertFalse(s.canStart)
    }

    /** A site that answers every question with [failure]. */
    private inner class Refusing(private val failure: VideoFailure) : PhoneEngine by phone {
        val asked = AtomicInteger()
        override val video = object : VideoEngine {
            override val updateState = MutableStateFlow<EngineUpdateState>(EngineUpdateState.Idle)
            override suspend fun ensureReady() = Unit
            override suspend fun analyze(url: String): VideoAnalysis {
                if (asked.incrementAndGet() > 3) awaitCancellation() // asked over and over: let the test end and fail
                withContext(Dispatchers.IO) { delay(20) }
                throw VideoException(failure, VideoText.forFailure(failure))
            }
            override suspend fun download(request: VideoDownload, onProgress: (VideoProgress) -> Unit): List<File> = emptyList()
            override suspend fun version(): String? = null
            override suspend fun update() = Unit
        }
    }

    @Test fun aRefusedVideoIsAskedAboutOnceAndSaysWhy() {
        for (failure in VideoFailure.entries) {
            val engine = Refusing(failure)
            val vm = AddViewModel(PcsRemote(emptyList()), settings, SavedStateHandle(), engine).also { it.init(listOf(video), null) }
            vm.await { it.analysis is AnalysisUi.Failed }
            Thread.sleep(300)
            val s = vm.await()
            assertEquals("$failure", 1, engine.asked.get())
            assertEquals("$failure", VideoText.forFailure(failure), (s.analysis as AnalysisUi.Failed).message)
            val hopeless = failure in setOf(VideoFailure.DRM, VideoFailure.NOT_FOUND, VideoFailure.LIVE, VideoFailure.NO_VIDEO)
            assertEquals("$failure", if (hopeless) VideoText.forFailure(failure) else null, s.blockedMessage)
            assertEquals("$failure", !hopeless && failure != VideoFailure.NO_MEDIA, s.canStart)
        }
    }

    @Test fun retryAsksOnceMoreAndASignInRefusalLeavesThePcToChoose() {
        val engine = Refusing(VideoFailure.SIGN_IN)
        val vm = AddViewModel(PcsRemote(listOf(pc("a"))), settings, SavedStateHandle(), engine).also { it.init(listOf(video), null) }
        vm.await { it.pcs.isNotEmpty() }
        vm.selectPhone()
        val s = vm.await { it.deviceIsPhone && it.analysis is AnalysisUi.Failed }
        assertEquals(FailureReason.SIGN_IN, (s.analysis as AnalysisUi.Failed).reason)
        assertFalse(s.notDownloadable)
        val before = engine.asked.get()
        vm.retryAnalyze()
        runBlocking { withTimeout(5_000) { while (engine.asked.get() == before) delay(10) } }
        vm.await { it.analysis is AnalysisUi.Failed }
        assertEquals(before + 1, engine.asked.get())
        vm.selectPc("a")
        assertFalse(vm.await { !it.deviceIsPhone }.notDownloadable)
    }

    @Test fun aDrmLinkAmongOthersIsLeftOutAndTheRestStart() {
        val vm = vm(listOf(file, "https://www.netflix.com/watch/123", song))
        val s = vm.await { it.canStart }
        assertEquals("Netflix protects its media with DRM. GrabLine can't download it", s.skippedMessage)
        assertEquals(null, s.blockedMessage)
        assertFalse(s.notDownloadable)
        assertEquals(2, s.phoneAddCount)
        vm.startNow()
        vm.await { it.sent != null }
        assertEquals(listOf(file, song), phone.added.map { it.url })
    }

    @Test fun extensionlessLinkProbedAsFileCanStartOnThePhone() {
        val link = "https://example.com/get/tool"
        val vm = probedVm(link, LinkProbe { true })
        val s = vm.await { !it.checking }
        assertFalse(s.notDownloadable)
        assertEquals(LinkKind.FILE, s.kind)
        assertTrue(s.canStart)
        assertEquals(1, s.phoneAddCount)
        vm.startNow()
        vm.await { it.sent != null }
        assertEquals(listOf(link), phone.added.map { it.url })
    }

    @Test fun linkProbedAsPageStaysANonDownloadablePage() {
        val s = probedVm("https://example.com/blog/post", LinkProbe { false }).await { !it.checking }
        assertTrue(s.notDownloadable)
        assertFalse(s.canStart)
    }

    @Test fun pageIsNotClaimedWhileTheProbeIsPending() {
        val gate = CompletableDeferred<Boolean>()
        val vm = probedVm("https://example.com/get/12345", LinkProbe { gate.await() })
        val s = vm.await()
        assertTrue(s.checking)
        assertFalse(s.notDownloadable || s.canStart)
        gate.complete(true)
        assertTrue(vm.await { !it.checking }.canStart)
    }

    // ---- opened from GrabLine's browser ----

    private fun visitVm(link: String, visit: BrowserVisit, pcs: List<PairedPc> = emptyList()) =
        AddViewModel(PcsRemote(pcs), settings, SavedStateHandle(), phone, object : LinkProbe {
            override suspend fun isFile(url: String): Boolean = error("a file the browser was handed is not checked again")
        }).also { it.init(listOf(link), null, null, visit) }

    @Test fun aFileTheBrowserWasHandedIsAFileWhateverItsAddress() = runBlocking {
        for (link in listOf("https://site.com/get?id=7", "https://www.reddit.com/export")) {
            val vm = visitVm(link, BrowserVisit("https://site.com/page", knownFile = true, mimeType = "application/zip"))
            val s = withTimeout(5_000) { vm.state.first { it.canStart } }
            assertEquals(LinkKind.FILE, s.kind)
            assertFalse(s.showQuality)
            vm.startNow()
            withTimeout(5_000) { vm.state.first { it.sent != null } }
            val request = phone.added.last()
            assertEquals("https://site.com/page", request.pageUrl)
            assertEquals("application/zip", request.expectedType)
            assertTrue(request.asFile)
        }
    }

    @Test fun whatTheBrowserPlaysIsAVideo() = runBlocking {
        val vm = visitVm("https://site.com/stream?id=7", BrowserVisit("https://site.com/page", knownVideo = true))
        assertEquals(LinkKind.VIDEO, withTimeout(5_000) { vm.state.first { it.ready && it.links.isNotEmpty() } }.kind)
    }

    private fun refusedVm(failure: VideoFailure, visit: BrowserVisit) =
        AddViewModel(PcsRemote(emptyList()), settings, SavedStateHandle(), Refusing(failure)).also { it.init(listOf(visit.pageUrl), null, null, visit) }

    @Test fun whatPlaysOnThePageIsTakenWhenTheSiteRefusesTheEngine() {
        val page = "https://vimeo.com/1084537"
        for (failure in listOf(VideoFailure.SIGN_IN, VideoFailure.REFUSED, VideoFailure.SITE_CHANGED)) {
            val s = refusedVm(failure, BrowserVisit(page, knownVideo = true, playing = song, title = "A song")).await { it.links == listOf(song) }
            assertEquals("$failure", LinkKind.FILE, s.kind)
            assertTrue("$failure", s.canStart)
        }
    }

    @Test fun nothingPlayedYetAsksForThatAndAProtectedVideoStaysRefused() {
        val page = "https://vimeo.com/1084537"
        val quiet = refusedVm(VideoFailure.SIGN_IN, BrowserVisit(page, knownVideo = true)).await { it.analysis is AnalysisUi.Failed }
        assertTrue((quiet.analysis as AnalysisUi.Failed).playFirst)
        // A pasted link: GrabLine's browser is offered for a refusal, never for a protected video.
        for ((failure, offered) in listOf(VideoFailure.SIGN_IN to true, VideoFailure.REFUSED to true, VideoFailure.DRM to false)) {
            val vm = AddViewModel(PcsRemote(emptyList()), settings, SavedStateHandle(), Refusing(failure)).also { it.init(listOf(page), null) }
            assertEquals("$failure", offered, (vm.await { it.analysis is AnalysisUi.Failed }.analysis as AnalysisUi.Failed).playFirst)
        }
        val drm = refusedVm(VideoFailure.DRM, BrowserVisit(page, knownVideo = true, playing = song)).await { it.analysis is AnalysisUi.Failed }
        assertEquals(listOf(page), drm.links)
        assertFalse((drm.analysis as AnalysisUi.Failed).playFirst)
    }

    @Test fun browserDownloadsGoToThisPhoneUnlessADeviceWasChosen() = runBlocking {
        val visit = BrowserVisit("https://site.com/page", knownFile = true)
        settings.set(AddViewModel.LAST_PC, "a")
        // The saved PC can arrive before the visit does; wait for the settled choice.
        visitVm(file, visit, listOf(pc("a"))).await { it.pcs.isNotEmpty() && it.deviceIsPhone }
        settings.set(AppSettings.DEFAULT_DEVICE, "a")
        visitVm(file, visit, listOf(pc("a"))).await { it.pcs.isNotEmpty() && it.selectedPcId == "a" }
        Unit
    }
}
