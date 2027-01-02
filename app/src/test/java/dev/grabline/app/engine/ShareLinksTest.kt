package dev.grabline.app.engine

import dev.grabline.app.ui.entry.LinkKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareLinksTest {
    @Test fun sharePagesLeadToTheirFile() {
        val drive = "https://drive.usercontent.google.com/download?id=abc-1&export=download&confirm=t"
        mapOf(
            "https://drive.google.com/file/d/abc-1/view?usp=sharing" to drive,
            "https://drive.google.com/open?id=abc-1" to drive,
            "https://drive.google.com/uc?export=download&id=abc-1" to drive,
            "https://docs.google.com/document/d/abc/edit" to "https://docs.google.com/document/d/abc/export?format=docx",
            "https://docs.google.com/spreadsheets/u/0/d/abc/edit#gid=0" to "https://docs.google.com/spreadsheets/d/abc/export?format=xlsx",
            "https://docs.google.com/presentation/d/abc/edit" to "https://docs.google.com/presentation/d/abc/export/pptx",
            "https://www.dropbox.com/s/x/a.zip?dl=0" to "https://www.dropbox.com/s/x/a.zip?dl=1",
            "https://github.com/octocat/Hello-World/blob/master/README" to "https://github.com/octocat/Hello-World/raw/master/README",
            "https://huggingface.co/gpt2/blob/main/a%20b.json" to "https://huggingface.co/gpt2/resolve/main/a%20b.json",
            "https://gitlab.com/g/s/p/-/blob/main/a.txt" to "https://gitlab.com/g/s/p/-/raw/main/a.txt",
            "https://pixeldrain.com/u/AbC" to "https://pixeldrain.com/api/file/AbC?download",
            "https://sourceforge.net/projects/sevenzip/files/" to "https://sourceforge.net/projects/sevenzip/files/latest/download",
            "https://cloud.example.org/index.php/s/Tok3n" to "https://cloud.example.org/index.php/s/Tok3n/download",
        ).forEach { (page, file) ->
            assertEquals(file, ShareLinks.direct(page))
            assertEquals(LinkKind.FILE, LinkKind.classify(page))
        }
        assertTrue(ShareLinks.direct("https://1drv.ms/u/s!abc")!!.startsWith("https://api.onedrive.com/v1.0/shares/u!"))
        assertFalse(ShareLinks.isKnown("https://cloud.example.org/s/Tok3n"))
    }

    @Test fun otherPagesAreLeftAlone() {
        for (url in listOf(
            "https://github.com/GrabLine/grabline", "https://drive.google.com/drive/folders/abc", "https://www.dropbox.com/home",
            "https://docs.google.com/document/d/e/2PACX/pub", "https://www.reddit.com/r/videos/s/abc", "https://youtu.be/abc", "not a link",
        )) assertNull(url, ShareLinks.direct(url))
    }

    @Test fun anAddressWordIsNoFileType() {
        assertEquals("11.epub3.images.epub", betterFileName("11.epub3.images", null, "application/epub+zip", null))
        assertEquals("notes.markdown", betterFileName("notes.markdown", null, "text/plain", null))
        assertEquals("holiday", withoutMediaEnding("holiday.MP4"))
        assertEquals("Mr. Smith", withoutMediaEnding("Mr. Smith"))
        assertEquals("a.jpeg", betterFileName("a.jpeg", null, "image/jpeg", null))
    }
}
