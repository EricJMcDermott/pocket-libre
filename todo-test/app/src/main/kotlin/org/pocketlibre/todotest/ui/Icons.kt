package org.pocketlibre.todotest.ui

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

    val Back = line("back", "M19,12H5.5M11,6l-6,6l6,6")
    val Add = line("add", "M12,5.500v13M5.500,12h13")
    val Close = line("close", "M6,6l12,12M18,6L6,18")
    val Library = line("library", "M4.5,9.5v5M8.3,6.5v11M12,9v6M15.7,4.5v15M19.5,9.5v5")
    val Tasks = line("tasks", "M12,3.8a8.2,8.2 0,1 1,0 16.4a8.2,8.2 0,1 1,0 -16.4zM8.3,12.3l2.5,2.5l4.9,-5.2")
    val Check = line("check", "M5.5,12.5l4.2,4.2L18.5,7.5")
    val Trash = line("trash", "M5,7h14M9.5,7V4.8a0.8,0.8 0,0 1,0.8 -0.8h3.4a0.8,0.8 0,0 1,0.8 0.8V7M6.8,7l0.8,11.6A1.5,1.5 0,0 0,9.1 20h5.8a1.5,1.5 0,0 0,1.5 -1.4L17.2,7M10.2,11v5M13.8,11v5")
    val Chevron = line("chevron", "M9.5,6l6,6l-6,6")
    val Import = line("import", "M12,4v10.500M8,11l4,3.900l4,-3.900M4.500,16.500v2A1.500,1.500 0,0 0,6 20h12a1.500,1.500 0,0 0,1.500 -1.500v-2")
}
