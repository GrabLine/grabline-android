package dev.grabline.app.browser

import java.io.Serializable

/**
 * Where a download found in GrabLine's browser came from. It stays on this phone: a PC only ever gets the link.
 * [knownFile] is true when the browser itself was handed a file, so nobody needs to ask the server again
 * (without the sign-in the answer would be the sign-in page).
 */
data class BrowserVisit(
    val pageUrl: String,
    val knownFile: Boolean = false,
    val mimeType: String? = null,
    /** The browser saw this playing as a video or sound. */
    val knownVideo: Boolean = false,
    /** What the page itself was playing, for when the site answers the browser but nobody else. */
    val playing: String? = null,
    val title: String? = null,
) : Serializable
