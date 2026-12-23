package org.pocketlibre.android.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** One family of icons: 24 dp, a single 1.7 dp line with round ends. Solid only where something is pressed to play. */
object Icons {
    private fun line(name: String, vararg paths: String, solid: String? = null): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            solid?.let { addPath(PathParser().parsePathString(it).toNodes(), fill = SolidColor(Color.Black)) }
            paths.forEach {
                addPath(
                    PathParser().parsePathString(it).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    val Play = line("play", solid = "M8.4,5.6c0,-0.9 1,-1.5 1.8,-1l9,6.1c0.7,0.5 0.7,1.5 0,2l-9,6.1c-0.8,0.5 -1.8,0 -1.8,-1z")
    val Pause = line("pause", solid = "M7.6,5h2a1,1 0,0 1,1 1v12a1,1 0,0 1,-1 1h-2a1,1 0,0 1,-1 -1v-12a1,1 0,0 1,1 -1zM14.4,5h2a1,1 0,0 1,1 1v12a1,1 0,0 1,-1 1h-2a1,1 0,0 1,-1 -1v-12a1,1 0,0 1,1 -1z")
    val Back = line("back", "M19,12H5.5M11,6l-6,6l6,6")
    val Close = line("close", "M6,6l12,12M18,6L6,18")
    val More = line("more", solid = "M12,4.6a1.4,1.4 0,1 1,0 2.8a1.4,1.4 0,1 1,0 -2.8zM12,10.6a1.4,1.4 0,1 1,0 2.8a1.4,1.4 0,1 1,0 -2.8zM12,16.6a1.4,1.4 0,1 1,0 2.8a1.4,1.4 0,1 1,0 -2.8z")
    val Search = line("search", "M10.8,4.5a6.3,6.3 0,1 1,0 12.6a6.3,6.3 0,1 1,0 -12.6zM15.4,15.4L19.8,19.8")
    val Recorder = line("recorder", "M9,3h6a2.5,2.5 0,0 1,2.5 2.5v13a2.5,2.5 0,0 1,-2.5 2.5h-6a2.5,2.5 0,0 1,-2.5 -2.5v-13a2.5,2.5 0,0 1,2.5 -2.5zM12,6.8a2.6,2.6 0,1 1,0 5.2a2.6,2.6 0,1 1,0 -5.2zM10,16.6h4")
    val Library = line("library", "M4.5,9.5v5M8.3,6.5v11M12,9v6M15.7,4.5v15M19.5,9.5v5")
    val Tasks = line("tasks", "M12,3.8a8.2,8.2 0,1 1,0 16.4a8.2,8.2 0,1 1,0 -16.4zM8.3,12.3l2.5,2.5l4.9,-5.2")
    val Check = line("check", "M5.5,12.5l4.2,4.2L18.5,7.5")
    val Share = line("share", "M12,14.5V4M8,7.6L12,3.7l4,3.9M6.5,11H6a1.5,1.5 0,0 0,-1.5 1.5v6A1.5,1.5 0,0 0,6 20h12a1.5,1.5 0,0 0,1.5 -1.5v-6A1.5,1.5 0,0 0,18 11h-0.5")
    val Trash = line("trash", "M5,7h14M9.5,7V4.8a0.8,0.8 0,0 1,0.8 -0.8h3.4a0.8,0.8 0,0 1,0.8 0.8V7M6.8,7l0.8,11.6A1.5,1.5 0,0 0,9.1 20h5.8a1.5,1.5 0,0 0,1.5 -1.4L17.2,7M10.2,11v5M13.8,11v5")
    val Bookmark = line("bookmark", "M7.5,4h9a1,1 0,0 1,1 1v15l-5.5,-4l-5.5,4V5a1,1 0,0 1,1 -1z")
    val Plus = line("plus", "M12,5v14M5,12h14")
    val Send = line("send", "M12,19V5.5M6,11.2l6,-6l6,6")
    val Stop = line("stop", solid = "M8,6.5h8a1.5,1.5 0,0 1,1.5 1.5v8a1.5,1.5 0,0 1,-1.5 1.5h-8a1.5,1.5 0,0 1,-1.5 -1.5v-8a1.5,1.5 0,0 1,1.5 -1.5z")
    val Chevron = line("chevron", "M9.5,6l6,6l-6,6")
    val Tag = line("tag", "M4.5,11.3V5.7a1.2,1.2 0,0 1,1.2 -1.2h5.6a2,2 0,0 1,1.4 0.6l6.4,6.4a1.7,1.7 0,0 1,0 2.4l-5.2,5.2a1.7,1.7 0,0 1,-2.4 0l-6.4,-6.4a2,2 0,0 1,-0.6 -1.4zM8.7,8.7h0.02")
    val Language = line("language", "M12,3.8a8.2,8.2 0,1 1,0 16.4a8.2,8.2 0,1 1,0 -16.4zM3.8,12h16.4M12,3.8c2.4,2.2 3.6,4.9 3.6,8.2s-1.2,6 -3.600,8.200c-2.400,-2.200 -3.600,-4.900 -3.600,-8.200s1.200,-6 3.600,-8.200z")
    val Up = line("up", "M6,14.5l6,-6l6,6")
    val Down = line("down", "M6,9.5l6,6l6,-6")
    val Lock = line("lock", "M7,10.5h10a1.5,1.5 0,0 1,1.5 1.5v6.5a1.5,1.5 0,0 1,-1.5 1.5h-10a1.5,1.5 0,0 1,-1.5 -1.5v-6.5a1.5,1.5 0,0 1,1.5 -1.5zM8.5,10.5v-3a3.5,3.5 0,0 1,7 0v3")
    val Ask = line("ask", "M5.5,5h13a1.5,1.5 0,0 1,1.5 1.5v8.5a1.5,1.5 0,0 1,-1.5 1.5H12l-4.3,3.4V16.5H5.5A1.5,1.5 0,0 1,4 15V6.500A1.5,1.5 0,0 1,5.5 5zM8.3,9.3h7.4M8.3,12.4h4.7")
    val Person = line("person", "M12,4.5a3.6,3.6 0,1 1,0 7.2a3.6,3.6 0,1 1,0 -7.2zM5,19.8c0.6,-3.4 3.3,-5.2 7,-5.2s6.4,1.8 7,5.2")
    val Laptop = line("laptop", "M6,5.5h12a1,1 0,0 1,1 1v8.5h-14v-8.500a1,1 0,0 1,1 -1zM3,18.5h18")
    val Settings = line("settings", "M4.500,7.500h8M17.500,7.500h2M4.500,16.500h2M11.500,16.500h8M15,5.200a2.300,2.300 0,1 1,0 4.600a2.300,2.300 0,1 1,0 -4.600zM9,14.200a2.300,2.300 0,1 1,0 4.600a2.300,2.300 0,1 1,0 -4.600z")
    val Import = line("import", "M12,4v10.500M8,11l4,3.900l4,-3.900M4.500,16.500v2A1.500,1.500 0,0 0,6 20h12a1.500,1.500 0,0 0,1.500 -1.500v-2")
    val Refresh = line("refresh", "M19.500,5v4.500H15M19,9.500A7.600,7.600 0,1 0,19.600 13.500")
}
