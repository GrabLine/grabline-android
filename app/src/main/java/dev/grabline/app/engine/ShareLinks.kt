package dev.grabline.app.engine

import java.util.Base64
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Share links lead to a page with a download button. For the services below the file's own address can be worked out
 * from the link. The PC app knows the same ones (app/core/cloudlinks.py).
 */
object ShareLinks {
    private val driveId = Regex("""/file/(?:u/\d+/)?d/([-\w]+)""")
    private val googleDoc = Regex("""/(document|spreadsheets|presentation|drawings)(?:/u/\d+)?/d/([-\w]+).*""")
    private val googleExports = mapOf("document" to "docx", "spreadsheets" to "xlsx", "presentation" to "pptx", "drawings" to "png")
    private val pixeldrain = Regex("""/u/([-\w]+)/?""")
    private val sourceForge = Regex("""(/projects/[-\w.]+)(?:/files)?/?""")
    private val nextcloud = Regex("""((?:/[-\w.]+)?(?:/index\.php)?/s/[-\w]+)/?""")

    /** Sites whose own /s/ links mean something else. */
    private val notNextcloud = listOf(
        "box.com", "dropbox.com", "google.com", "onedrive.live.com", "reddit.com", "instagram.com", "facebook.com", "medium.com",
        "threads.net", "threads.com", "tiktok.com", "youtube.com", "twitter.com", "x.com", "pinterest.com", "weibo.com", "baidu.com",
        "quora.com", "substack.com", "telegram.org", "t.me",
    )

    private class CodePage(val host: String, val page: Regex, val file: String)

    private val codePages = listOf(
        CodePage("github.com", Regex("""(/[^/]+/[^/]+)/blob/(.+)"""), "$1/raw/$2"),
        CodePage("huggingface.co", Regex("""(/.+?)/blob/(.+)"""), "$1/resolve/$2"),
        CodePage("gitlab.com", Regex("""(/.+?/-)/blob/(.+)"""), "$1/raw/$2"),
        CodePage("codeberg.org", Regex("""(/[^/]+/[^/]+)/src/(.+)"""), "$1/raw/$2"),
        CodePage("bitbucket.org", Regex("""(/[^/]+/[^/]+)/src/([^/]+/.+)"""), "$1/raw/$2"),
    )

    /** The file's own address, or null when [link] is no share link this app knows. */
    fun direct(link: String): String? {
        val url = link.trim().toHttpUrlOrNull() ?: return null
        return known(url) ?: nextcloud(url)
    }

    /** As [direct], without the guess that any /s/ address may be a Nextcloud share. */
    fun isKnown(link: String): Boolean = link.trim().toHttpUrlOrNull()?.let(::known) != null

    private fun known(url: HttpUrl): String? =
        drive(url) ?: googleDoc(url) ?: dropbox(url) ?: oneDrive(url) ?: codePage(url) ?: pixeldrain(url) ?: sourceForge(url)

    private fun HttpUrl.isHost(name: String) = host == name || host.endsWith(".$name")

    private fun drive(url: HttpUrl): String? {
        val id = when (url.host) {
            "drive.usercontent.google.com" -> if (url.encodedPath == "/download") url.queryParameter("id") else null
            "drive.google.com", "docs.google.com" ->
                driveId.find(url.encodedPath)?.groupValues?.get(1)
                    ?: url.queryParameter("id")?.takeIf { url.encodedPath in setOf("/uc", "/open") }
            else -> null
        }?.takeIf { it.isNotBlank() } ?: return null
        val b = HttpUrl.Builder().scheme("https").host("drive.usercontent.google.com").addPathSegment("download")
            .addQueryParameter("id", id).addQueryParameter("export", "download").addQueryParameter("confirm", "t")
        for (key in listOf("resourcekey", "authuser")) url.queryParameter(key)?.let { b.addQueryParameter(key, it) }
        return b.build().toString()
    }

    private fun googleDoc(url: HttpUrl): String? {
        if (url.host != "docs.google.com") return null
        val m = googleDoc.matchEntire(url.encodedPath) ?: return null
        val (kind, id) = m.destructured
        if (id == "e") return null // a published web page
        if ("/export" in url.encodedPath) return url.toString()
        val type = googleExports.getValue(kind)
        val export = if (kind == "document" || kind == "spreadsheets") "export?format=$type" else "export/$type"
        return "https://docs.google.com/$kind/d/$id/$export"
    }

    private fun dropbox(url: HttpUrl): String? = when {
        url.isHost("dropboxusercontent.com") -> url.toString()
        // dl=1 asks for the file instead of the preview page.
        url.isHost("dropbox.com") && url.pathSegments.first() in setOf("s", "scl", "sh", "t") ->
            url.newBuilder().setQueryParameter("dl", "1").fragment(null).build().toString()
        else -> null
    }

    private fun oneDrive(url: HttpUrl): String? {
        if (!url.isHost("1drv.ms") && !url.isHost("onedrive.live.com") && !url.isHost("sharepoint.com")) return null
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(url.toString().toByteArray())
        return "https://api.onedrive.com/v1.0/shares/u!$token/root/content"
    }

    private fun codePage(url: HttpUrl): String? {
        val path = url.encodedPath
        val rule = codePages.firstOrNull { it.host == url.host.removePrefix("www.") && it.page.matches(path) } ?: return null
        // A folder's page has no file behind it.
        if (rule.host == "codeberg.org" && '.' !in path.substringAfterLast('/')) return null
        return url.newBuilder().encodedPath(rule.page.replace(path, rule.file)).query(null).fragment(null).build().toString()
    }

    private fun pixeldrain(url: HttpUrl): String? {
        if (!url.isHost("pixeldrain.com")) return null
        val id = pixeldrain.matchEntire(url.encodedPath)?.groupValues?.get(1) ?: return null
        return "https://pixeldrain.com/api/file/$id?download"
    }

    /** A project's page: its big download button gives the latest version. */
    private fun sourceForge(url: HttpUrl): String? {
        if (url.host.removePrefix("www.") != "sourceforge.net") return null
        val project = sourceForge.matchEntire(url.encodedPath)?.groupValues?.get(1) ?: return null
        return "https://sourceforge.net$project/files/latest/download"
    }

    private fun nextcloud(url: HttpUrl): String? {
        if (notNextcloud.any { url.isHost(it) }) return null
        val path = nextcloud.matchEntire(url.encodedPath)?.groupValues?.get(1) ?: return null
        return url.newBuilder().encodedPath("$path/download").fragment(null).build().toString()
    }
}
