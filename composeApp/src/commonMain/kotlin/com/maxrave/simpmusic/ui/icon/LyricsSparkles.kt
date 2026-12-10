package com.maxrave.simpmusic.ui.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Apple Music Sing / Lyrics Tools glyph: diagonal microphone with small 4-point sparkles. */
@Suppress("CheckReturnValue")
val SimpIcons.LyricsSparkles: ImageVector
  get() {
    if (_LyricsSparkles != null) {
      return _LyricsSparkles!!
    }
    _LyricsSparkles =
      ImageVector.Builder(
          name = "LyricsSparkles",
          defaultWidth = 24.dp,
          defaultHeight = 24.dp,
          viewportWidth = 24f,
          viewportHeight = 24f,
        )
        .apply {
          // Microphone head (top-right circle)
          path(
            fill = SolidColor(Color.Black),
            pathFillType = PathFillType.Companion.NonZero,
          ) {
            moveTo(15.8f, 5.2f)
            arcTo(3.1f, 3.1f, 0f, isMoreThanHalf = true, isPositiveArc = false, 18.8f, 8.2f)
            arcTo(3.1f, 3.1f, 0f, isMoreThanHalf = false, isPositiveArc = false, 15.8f, 5.2f)
            close()
          }
          // Microphone handle (diagonal tapered bar to bottom-left)
          path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.4f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
          ) {
            moveTo(13.2f, 10.8f)
            lineTo(6.8f, 17.2f)
          }
          // Top-left sparkle
          path(
            fill = SolidColor(Color.Black),
            pathFillType = PathFillType.Companion.NonZero,
          ) {
            moveTo(7.5f, 4.5f)
            lineTo(8.2f, 6.3f)
            lineTo(10.0f, 7.0f)
            lineTo(8.2f, 7.7f)
            lineTo(7.5f, 9.5f)
            lineTo(6.8f, 7.7f)
            lineTo(5.0f, 7.0f)
            lineTo(6.8f, 6.3f)
            close()
          }
          // Bottom-right sparkle
          path(
            fill = SolidColor(Color.Black),
            pathFillType = PathFillType.Companion.NonZero,
          ) {
            moveTo(16.5f, 13.5f)
            lineTo(17.1f, 15.1f)
            lineTo(18.7f, 15.7f)
            lineTo(17.1f, 16.3f)
            lineTo(16.5f, 17.9f)
            lineTo(15.9f, 16.3f)
            lineTo(14.3f, 15.7f)
            lineTo(15.9f, 15.1f)
            close()
          }
        }
        .buildSimpIcon()
    return _LyricsSparkles!!
  }

private var _LyricsSparkles: ImageVector? = null
