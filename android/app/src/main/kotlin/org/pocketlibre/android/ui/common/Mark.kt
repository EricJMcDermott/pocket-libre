package org.pocketlibre.android.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.theme.Pocket

private const val WIDTH = 580f
private const val HEIGHT = 526f

// The same drawing as the launcher icon and the Mac's icon.svg. Ear and tusk are holes, so the page shows through.
private const val BODY = "M235.9,521.7C248.4,521.4 270.2,520.1 281.1,519.1C317.1,515.8 338.9,509.1 358.9,495.2C398.4,468 412.3,418.7 393.6,373C389.4,362.9 385.5,355.7 379.1,346" +
    ".8C376.5,343.2 370.6,335.9 367.7,332.8C365.1,330 365.9,329.6 370.8,331.4C378.9,334.4 389.9,341.5 400.4,350.4C427.7,373.7 457.2,383.9 487,380.1C542.7,3" +
    "73.2 582.4,317 566.9,267.1C557.6,237.3 525.6,221.2 503.9,235.4C486.2,246.9 492.7,276.4 511.3,268.8C520.2,265.2 524.4,266.3 527.9,273.4C538.6,295.2 512" +
    ".6,320.1 485.3,314.1C462.2,309.1 447,290.1 440.7,258.6C439.5,252.3 438.9,241.2 439.2,232C441.4,181.6 439.9,163.6 431,133.8C418,90.4 387.8,51.1 350.6,2" +
    "8.9C331.7,17.7 310.2,9.5 291.6,6.5C289.8,6.2 287.3,5.8 286,5.6C271.8,3.3 250.7,2.8 237.1,4.4C224.8,5.9 219.7,6.8 211.5,8.9C195.4,13 181.8,18.4 168.4,2" +
    "5.9C162.7,29.1 162.8,29 158.2,28C136.8,23.4 110.7,25.9 88.6,34.7C52.4,49.3 25.9,77.8 11.5,117.9C10.6,120.3 9.8,122.9 7.7,130.6C6.1,136.7 4.2,149.2 3.7" +
    ",157.1C1.2,200.5 15,238.8 44.8,270.9C47.1,273.4 47.1,273.3 43.7,278C28.6,298.7 17.4,325.4 13.9,348.9C13.7,350.2 13.2,353.2 12.9,355.5C10.6,370.9 10.9," +
    "388.7 13.8,406.1C16.9,424.8 26.6,446.1 39.4,462.2C67.3,497.4 111.1,516.6 171.4,520.1C174.9,520.3 178.4,520.6 179,520.6C187.4,521.6 219.7,522.2 235.9,5" +
    "21.7ZM373.4,317.1C357.8,316 351.3,302.2 359.6,287.6C363.2,281.3 366.2,280.8 373,285.1C382.7,291.1 387.3,293.5 397.1,297.5C408.8,302.3 407.7,307.2 393." +
    "4,313.5C388.1,315.9 379.1,317.5 373.4,317.1ZM166.6,303.8C112,296.4 65.7,248.6 61.9,195.5C58,142.3 91.5,100.7 142,95.6C150.3,94.8 152.5,95.4 147.2,97.3" +
    "C107.3,111.2 84.3,142.6 83.3,184.9C83.1,195.8 83.7,201.6 86.1,212.6C94.7,250.8 125.8,285.2 166.7,301.7C171.9,303.7 171.9,304.5 166.6,303.8Z"
private const val EYE = "M342.5,226.1C350.6,224.7 357.9,219.3 361.7,211.6C366.5,202.1 358.3,196.7 352.6,205.6C344.8,217.7 331.6,218.7 324.5,207.8C324,207 323.1,205.7 322.6,204" +
    ".9C319.2,199.8 312.1,202.3 313,208.3C314.8,219.6 329.3,228.3 342.5,226.1Z"
private const val DOT = "M540.2,378.8a18.1,18.1 0,1 1,36.1 0a18.1,18.1 0,1 1,-36.1 0Z"

/** Pochette's elephant. Decoration only: the name is always written next to it. */
@Composable
fun PochetteMark(height: Dp, modifier: Modifier = Modifier) {
    val dark = Pocket.colors.dark
    val paper = Pocket.colors.paper
    val image = remember(dark) {
        ImageVector.Builder("pochette", WIDTH.dp, HEIGHT.dp, WIDTH, HEIGHT)
            .addPath(addPathNodes(BODY), PathFillType.EvenOdd, fill = SolidColor(if (dark) Color(0xFFFAF9F5) else Color(0xFF185D4A)))
            .addPath(addPathNodes(EYE), fill = SolidColor(if (dark) paper else Color(0xFF0A3529)))
            .addPath(addPathNodes(DOT), fill = SolidColor(Color(0xFFD9944A)))
            .build()
    }
    Image(rememberVectorPainter(image), null, modifier.height(height).aspectRatio(WIDTH / HEIGHT))
}
