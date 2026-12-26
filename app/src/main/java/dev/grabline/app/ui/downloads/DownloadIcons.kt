package dev.grabline.app.ui.downloads

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The desktop app's icon style: outlines on a 16 grid with round ends. The stroke is a little finer at 24dp. */
private const val STROKE = 1.35f

private fun icon(name: String, paths: String, mirror: Boolean = false): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 16f, 16f, autoMirror = mirror).apply {
        paths.split('|').forEach {
            addPath(
                addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = STROKE,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

/** The same drawings as app/ui/icons.py in the desktop app, so the two apps look alike. */
object DownloadIcons {
    val Phone = icon("phone", "M5,1.5h6a1,1,0,0,1,1,1v11a1,1,0,0,1,-1,1H5a1,1,0,0,1,-1,-1v-11a1,1,0,0,1,1,-1z|M7,12h2")
    val Pc = icon("pc", "M2.5,2.5h11a1,1,0,0,1,1,1v7a1,1,0,0,1,-1,1h-11a1,1,0,0,1,-1,-1v-7a1,1,0,0,1,1,-1z|M8,11.5v2.5|M5.5,14h5")
    val Pause = icon("pause", "M5,3v10|M11,3v10")
    val Play = icon("play", "M5,3l9,5l-9,5V3z", mirror = true)
    val Close = icon("close", "M4,4l8,8|M12,4l-8,8")
    val Retry = icon("retry", "M13,8a5,5,0,1,1,-1.5,-3.5|M13,2.5V5h-2.5")
    val Delete = icon("delete", "M3,4h10|M5,4V3a1,1,0,0,1,1,-1h4a1,1,0,0,1,1,1v1|M6,7v5M10,7v5|M4,4l1,9h6l1,-9")
    val Copy = icon("copy", "M5,4H3a1,1,0,0,0,-1,1v8a1,1,0,0,0,1,1h8a1,1,0,0,0,1,-1v-2|M6,2h6a1,1,0,0,1,1,1v8a1,1,0,0,1,-1,1H6a1,1,0,0,1,-1,-1V3a1,1,0,0,1,1,-1z")
    val Back = icon("back", "M13,8H3|M7,4L3,8l4,4", mirror = true)
    val Download = icon("download", "M8,2v8|M5,7l3,3l3,-3|M3,13h10")
    val Check = icon("check", "M3,8.5L6.5,12L13,4")
    val Open = icon("open", "M12,9v3a1,1,0,0,1,-1,1H4a1,1,0,0,1,-1,-1V5a1,1,0,0,1,1,-1h3|M9,3h4v4|M13,3L7,9")
    val Search = icon("search", "M6.5,11a4.5,4.5,0,1,0,0,-9a4.5,4.5,0,0,0,0,9z|M10.5,10.5L14,14")
    val Video = icon("video", "M2,5a1,1,0,0,1,1,-1h7a1,1,0,0,1,1,1v6a1,1,0,0,1,-1,1H3a1,1,0,0,1,-1,-1V5z|M11,7l3,-2v6l-3,-2")
    val Audio = icon("audio", "M9,4v8|M6,6v4|M3,7v2|M12,5v6")
    val Image = icon("image", "M2,4a1,1,0,0,1,1,-1h10a1,1,0,0,1,1,1v8a1,1,0,0,1,-1,1H3a1,1,0,0,1,-1,-1V4z|M2,10l3,-3l3,3l2,-2l3,4")
    val Document = icon("document", "M4,2h6l4,4v8a1,1,0,0,1,-1,1H4a1,1,0,0,1,-1,-1V3a1,1,0,0,1,1,-1z|M10,2v4h4|M5,8h6|M5,11h4")
    val Archive = icon("archive", "M5,2h6l3,3v9a1,1,0,0,1,-1,1H4a1,1,0,0,1,-1,-1V3a1,1,0,0,1,1,-1z|M7,2v4|M9,2v4|M7,6h2")
    val Program = icon("program", "M2,4a1,1,0,0,1,1,-1h10a1,1,0,0,1,1,1v8a1,1,0,0,1,-1,1H3a1,1,0,0,1,-1,-1V4z|M5,8l2,-2l2,2|M9,8l2,2")
    val Torrent = icon("torrent", "M8,2a6,6,0,1,0,0,12A6,6,0,0,0,8,2z|M5,8l3,3l3,-3|M8,5v6")
}
