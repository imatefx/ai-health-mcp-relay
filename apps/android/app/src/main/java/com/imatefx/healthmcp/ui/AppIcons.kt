package com.imatefx.healthmcp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The handful of Material Symbols the app uses, as in-code vectors (24 dp grid). Cheaper than pulling in
 * material-icons-extended for ~20 glyphs.
 */
object AppIcons {
    val Check by icon("M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z")
    val Close by icon(
        "M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z",
    )
    val ExpandMore by icon("M16.59 8.59L12 13.17 7.41 8.59 6 10l6 6 6-6z")
    val ArrowBack by icon("M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z")
    val Favorite by icon(
        "M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 " +
            "14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z",
    )
    val QrCode by icon(
        "M3 11h8V3H3v8zm2-6h4v4H5V5zM3 21h8v-8H3v8zm2-6h4v4H5v-4zM13 3v8h8V3h-8zm6 6h-4V5h4v4zM19 19h2v2h-2z" +
            "M13 13h2v2h-2zM15 15h2v2h-2zM13 17h2v2h-2zM15 19h2v2h-2zM17 17h2v2h-2zM17 13h2v2h-2zM19 15h2v2h-2z",
    )
    val Keyboard by icon(
        "M20 5H4c-1.1 0-1.99.9-1.99 2L2 17c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm-9 3h2v2h-2V8z" +
            "m0 3h2v2h-2v-2zM8 8h2v2H8V8zm0 3h2v2H8v-2zm-1 2H5v-2h2v2zm0-3H5V8h2v2zm9 7H8v-2h8v2zm0-4h-2v-2h2v2z" +
            "m0-3h-2V8h2v2zm3 3h-2v-2h2v2zm0-3h-2V8h2v2z",
    )
    val Warning by icon("M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z")
    val Info by icon(
        "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-6h2v6zm0-8h-2V7h2v2z",
    )
    val Cloud by icon(
        "M19.35 10.04C18.67 6.59 15.64 4 12 4 9.11 4 6.6 5.64 5.35 8.04 2.34 8.36 0 10.91 0 14c0 3.31 2.69 6 6 " +
            "6h13c2.76 0 5-2.24 5-5 0-2.64-2.05-4.78-4.65-4.96z",
    )
    val Server by icon(
        "M20 13H4c-.55 0-1 .45-1 1v6c0 .55.45 1 1 1h16c.55 0 1-.45 1-1v-6c0-.55-.45-1-1-1zM7 19c-1.1 0-2-.9-2-2" +
            "s.9-2 2-2 2 .9 2 2-.9 2-2 2zM20 3H4c-.55 0-1 .45-1 1v6c0 .55.45 1 1 1h16c.55 0 1-.45 1-1V4c0-.55-.45-1" +
            "-1-1zM7 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2z",
    )
    val Shield by icon(
        "M12 1L3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4zm-2 16l-4-4 1.41-1.41L10 14.17l6.59" +
            "-6.59L18 9l-8 8z",
    )
    val Bolt by icon(
        "M11 21h-1l1-7H7.5c-.58 0-.57-.32-.38-.66.19-.34.05-.08.07-.12C8.48 10.94 10.42 7.54 13 3h1l-1 7h3.5" +
            "c.49 0 .56.33.47.51l-.07.15C12.96 17.55 11 21 11 21z",
    )
    val Logout by icon(
        "M17 7l-1.41 1.41L18.17 11H8v2h10.17l-2.58 2.58L17 17l5-5zM4 5h8V3H4c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h8" +
            "v-2H4V5z",
    )
    val Play by icon("M8 5v14l11-7z")
    val OpenInNew by icon(
        "M19 19H5V5h7V3H5c-1.11 0-2 .9-2 2v14c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2v-7h-2v7zM14 3v2h3.59l-9.83 9.83 " +
            "1.41 1.41L19 6.41V10h2V3h-7z",
    )
    val Tune by icon(
        "M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6h2zM7 9v2H3v2h4v2h2V9H7zm14 4v-2H11v2h10zm-6-4" +
            "h2V7h4V5h-4V3h-2v6z",
    )
    val Sync by icon(
        "M17.65 6.35C16.2 4.9 14.21 4 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08" +
            "c-.82 2.33-3.04 4-5.65 4-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z",
    )
    val Link by icon(
        "M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1z" +
            "M8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5" +
            "s-2.24-5-5-5z",
    )
    val History by icon(
        "M13 3c-4.97 0-9 4.03-9 9H1l3.89 3.89.07.14L9 12H6c0-3.87 3.13-7 7-7s7 3.13 7 7-3.13 7-7 7c-1.93 0-3.68" +
            "-.79-4.94-2.06l-1.42 1.42C8.27 19.99 10.51 21 13 21c4.97 0 9-4.03 9-9s-4.03-9-9-9zm-1 5v5l4.28 2.54" +
            ".72-1.21-3.5-2.08V8H12z",
    )
    val Pulse by icon(
        "M3.5 13h3.62l1.93-4.34 3.04 9.12c.14.41.52.69.95.69h.04c.45-.02.82-.33.93-.77L15.86 11H20.5v-2h-5.42" +
            "c-.46 0-.86.31-.97.76l-1.09 4.37-2.99-8.98c-.13-.39-.49-.67-.9-.68-.42-.03-.8.21-.97.59L6.47 11H3.5v2z",
    )

    /**
     * The product logo (docs/images/logo.svg, 128-unit grid): emerald tile, the phone (white) and AI (amber)
     * strands of a heart joined at a node, and a pulse line. The SVG's blur shadow and node glow are approximated
     * with translucent offset strokes and a halo.
     */
    val Logo by lazy {
        val tile = "M30,0H98A30,30 0 0 1 128,30V98A30,30 0 0 1 98,128H30A30,30 0 0 1 0,98V30A30,30 0 0 1 30,0Z"
        val left = "M64,102L26,64A19,19 0 0 1 53,37L64,48"
        val right = "M64,102L102,64A19,19 0 0 0 75,37L64,48"
        val pulse = "M40,70H52L57,61L64,79L70,68H88"
        val shadow = Color(0xFF032A20)
        fun ImageVector.Builder.stroke(d: String, brush: Brush, width: Float) = addPath(
            pathData = addPathNodes(d),
            stroke = brush,
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        ImageVector.Builder(defaultWidth = 48.dp, defaultHeight = 48.dp, viewportWidth = 128f, viewportHeight = 128f)
            .addPath(
                pathData = addPathNodes(tile),
                fill = Brush.linearGradient(
                    0f to Color(0xFF14A07D),
                    0.55f to Color(0xFF0D7A5F),
                    1f to Color(0xFF094A3B),
                    start = Offset.Zero,
                    end = Offset(128f, 128f),
                ),
            )
            .addPath(
                pathData = addPathNodes(tile),
                fill = Brush.radialGradient(
                    0f to Color.White.copy(alpha = 0.28f),
                    0.6f to Color.Transparent,
                    center = Offset(38.4f, 25.6f),
                    radius = 115.2f,
                ),
            )
            .addPath(
                pathData = addPathNodes(
                    "M30,1H98A29,29 0 0 1 127,30V98A29,29 0 0 1 98,127H30A29,29 0 0 1 1,98V30A29,29 0 0 1 30,1Z",
                ),
                stroke = SolidColor(Color.White.copy(alpha = 0.14f)),
                strokeLineWidth = 2f,
            )
            .addGroup(translationY = 3.5f)
            .stroke("$left$right", SolidColor(shadow.copy(alpha = 0.15f)), 13f)
            .stroke("$left$right", SolidColor(shadow.copy(alpha = 0.2f)), 10f)
            .stroke(pulse, SolidColor(shadow.copy(alpha = 0.25f)), 7f)
            .clearGroup()
            .stroke(left, Brush.verticalGradient(listOf(Color.White, Color(0xFFE3F4EE)), 31f, 102f), 9f)
            .stroke(right, Brush.verticalGradient(listOf(Color(0xFFFFD978), Color(0xFFF2AE2E)), 31f, 102f), 9f)
            .stroke(pulse, SolidColor(Color.White), 5f)
            .addPath(
                pathData = addPathNodes("M64,35A13,13 0 1 1 64,61A13,13 0 1 1 64,35Z"),
                fill = SolidColor(Color.White.copy(alpha = 0.08f)),
            )
            .addPath(
                pathData = addPathNodes("M64,38A10,10 0 1 1 64,58A10,10 0 1 1 64,38Z"),
                fill = SolidColor(Color.White.copy(alpha = 0.12f)),
            )
            .addPath(pathData = addPathNodes("M64,41A7,7 0 1 1 64,55A7,7 0 1 1 64,41Z"), fill = SolidColor(Color.White))
            .build()
    }

    private fun icon(pathData: String) = lazy {
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(pathData = addPathNodes(pathData), fill = SolidColor(Color.Black))
            .build()
    }
}
