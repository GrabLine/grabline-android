package dev.grabline.app.ui.browser

import android.net.Uri
import android.util.Base64
import android.webkit.WebView
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Files a page makes itself (converters, "Export" buttons): blob: and data: addresses that no server knows.
 * The file is read out of the page piece by piece; the page gets no way to call into the app.
 */
object PageFiles {
    /** What the page said about a file now lying in the target of [read]. */
    data class Made(val name: String?, val type: String?)

    /** More than this is refused: it would have to fit in the page's memory first. */
    const val MAX_BYTES = 512L * 1024 * 1024
    private const val PIECE = 768 * 1024
    private const val PATIENCE_MS = 30_000L
    /** For the whole file. A page that answers as slowly as it may would otherwise keep other saves waiting for hours. */
    private const val WHOLE_FILE_MS = 10 * 60_000L

    /**
     * Run in every page once it has loaded. Pages often drop the file's address and its name right after the click,
     * before the app hears of the download, so both are kept for half a minute. The last form sent with POST is kept too:
     * its answer can be a file, and the address alone would not bring that file again.
     */
    const val HOOK = """(function(){if(window.__grabline)return;var g={b:{},n:{},r:null,f:null};
Object.defineProperty(window,'__grabline',{value:g});
var mk=URL.createObjectURL,rv=URL.revokeObjectURL,P=HTMLAnchorElement.prototype,ck=P.click,de=EventTarget.prototype.dispatchEvent;
function note(a){if(a&&a.download&&/^(blob|data):/.test(a.href))g.n[a.href]=a.download}
URL.createObjectURL=function(o){var u=mk.apply(URL,arguments);if(o instanceof Blob)g.b[u]=o;return u};
URL.revokeObjectURL=function(u){rv.apply(URL,arguments);setTimeout(function(){delete g.b[u];delete g.n[u]},30000)};
P.click=function(){note(this);return ck.apply(this,arguments)};
EventTarget.prototype.dispatchEvent=function(){if(this instanceof HTMLAnchorElement)note(this);return de.apply(this,arguments)};
var F=HTMLFormElement.prototype,sb=F.submit;
function form(f,by){if(String(f.method).toLowerCase()!=='post')return;var d=new FormData(f);if(by&&by.name)d.append(by.name,by.value);
var multi=f.enctype==='multipart/form-data';g.f={u:new URL(f.getAttribute('action')||'',document.baseURI).href,b:multi?d:new URLSearchParams(d),t:Date.now()}}
F.submit=function(){try{form(this)}catch(e){}return sb.apply(this,arguments)};
document.addEventListener('submit',function(e){try{form(e.target,e.submitter)}catch(x){}},true);
document.addEventListener('click',function(e){var t=e.target;note(t&&t.closest?t.closest('a[download]'):null)},true)})()"""

    fun isPageFile(url: String) = url.startsWith("blob:", true) || url.startsWith("data:", true)

    /** True when the page has just sent a form with POST to [url]; [read] then sends it once more for the file. */
    suspend fun isFormAnswer(view: WebView, url: String): Boolean =
        text(view, "(function(u){var f=window.__grabline&&window.__grabline.f;return f&&f.u===u&&Date.now()-f.t<120000?'y':''})(${JSONObject.quote(url)})") == "y"

    /** Writes the file behind [url] into [into]. Call on the main thread. Throws [IOException] when the page does not give it. */
    suspend fun read(view: WebView, url: String, into: File): Made =
        withTimeoutOrNull(WHOLE_FILE_MS) { readAll(view, url, into) } ?: throw IOException("The page took too long")

    private suspend fun readAll(view: WebView, url: String, into: File): Made {
        val name = text(view, "(window.__grabline&&window.__grabline.n[${JSONObject.quote(url)}])||''").takeIf { it.isNotBlank() }
        if (url.startsWith("data:", true)) return withContext(Dispatchers.IO) { Made(name, decodeData(url, into)) }

        text(
            view,
            """(function(u){var g=window.__grabline||(window.__grabline={b:{},n:{}}),r=g.r={n:-1,p:null};
function take(b){r.b=b;r.n=b.size}
var post=!/^blob:/.test(u)&&g.f&&g.f.u===u;
if(g.b[u])take(g.b[u]);else fetch(u,post?{method:'POST',body:g.f.b,credentials:'include'}:{}).then(function(x){if(!x.ok)throw 0;return x.blob()}).then(take).catch(function(){r.n=-2});return ''})(${JSONObject.quote(url)})""",
        )
        val size = waitFor(view, "String(window.__grabline.r.n)") { it != "-1" }.toLongOrNull() ?: -2
        if (size < 0) throw IOException("The page did not give the file")
        if (size > MAX_BYTES || size > into.parentFile!!.usableSpace) throw IOException("Too big")
        val type = text(view, "String(window.__grabline.r.b.type||'')").takeIf { it.isNotBlank() }
        into.outputStream().use { out ->
            var at = 0L
            while (at < size) {
                val end = minOf(at + PIECE, size)
                text(
                    view,
                    """(function(){var r=window.__grabline.r,f=new FileReader();r.p=null;
f.onload=function(){r.p=f.result.slice(f.result.indexOf(',')+1)};f.onerror=function(){r.p='!'};f.readAsDataURL(r.b.slice($at,$end));return ''})()""",
                )
                val piece = waitFor(view, "window.__grabline.r.p||''") { it.isNotEmpty() }
                val bytes = decode(piece)
                if (bytes.size.toLong() != end - at) throw IOException("A piece is missing")
                withContext(Dispatchers.IO) { out.write(bytes) }
                at = end
            }
        }
        text(view, "(function(){window.__grabline.r=null;return ''})()")
        return Made(name, type)
    }

    /** Decodes a data: address into [into] and returns its type. */
    internal fun decodeData(url: String, into: File): String? {
        val comma = url.indexOf(',')
        if (comma < 0) throw IOException("Not a data address")
        val head = url.substring("data:".length, comma)
        val body = url.substring(comma + 1)
        into.writeBytes(if (head.endsWith(";base64", true)) decode(Uri.decode(body)) else percentDecode(body))
        return head.substringBefore(';').takeIf { it.isNotBlank() }
    }

    private fun decode(text: String): ByteArray = try {
        Base64.decode(text, Base64.DEFAULT)
    } catch (e: IllegalArgumentException) {
        throw IOException(e)
    }

    private fun percentDecode(text: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            val hex = if (text[i] == '%' && i + 2 < text.length) text.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) {
                out.write(hex)
                i += 3
            } else {
                val cp = text.codePointAt(i)
                out.write(String(Character.toChars(cp)).toByteArray())
                i += Character.charCount(cp)
            }
        }
        return out.toByteArray()
    }

    private suspend fun waitFor(view: WebView, script: String, ready: (String) -> Boolean): String = try {
        withTimeout(PATIENCE_MS) {
            while (true) {
                val value = text(view, script)
                if (ready(value)) return@withTimeout value
                delay(15)
            }
            @Suppress("UNREACHABLE_CODE") ""
        }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw IOException("The page took too long", e)
    }

    /** A page that was closed meanwhile never answers, so the wait has an end. */
    private suspend fun text(view: WebView, script: String): String = withTimeoutOrNull(PATIENCE_MS) {
        suspendCancellableCoroutine { c ->
            view.evaluateJavascript(script) { json ->
                c.resume(runCatching { JSONTokener(json ?: "null").nextValue() as? String }.getOrNull().orEmpty())
            }
        }
    } ?: throw IOException("The page does not answer")
}
