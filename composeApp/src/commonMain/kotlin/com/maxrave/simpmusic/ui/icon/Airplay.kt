package com.maxrave.simpmusic.ui.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Apple AirPlay Audio glyph: upward triangle base with concentric broadcast arcs above. */
@Suppress("CheckReturnValue")
val SimpIcons.Airplay: ImageVector
  get() {
    if (_Airplay != null) {
      return _Airplay!!
    }
    _Airplay =
      ImageVector.Builder(
          name = "Airplay",
          defaultWidth = 24.dp,
          defaultHeight = 24.dp,
          viewportWidth = 24f,
          viewportHeight = 24f,
        )
        .apply {
          // Bottom solid triangle
          path(
            fill = SolidColor(Color.Black),
            fillAlpha = 1f,
            stroke = null,
            pathFillType = PathFillType.Companion.NonZero,
          ) {
            moveTo(12f, 14.4f)
            lineTo(7.4f, 20.2f)
            quadTo(6.9f, 20.8f, 7.65f, 20.8f)
            lineTo(16.35f, 20.8f)
            quadTo(17.1f, 20.8f, 16.6f, 20.2f)
            close()
          }
          // Inner arc
          path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.85f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
          ) {
            moveTo(9.1f, 14.5f)
            arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 14.9f, 14.5f)
          }
          // Middle arc
          path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.85f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
          ) {
            moveTo(6.6f, 16.4f)
            arcTo(6.5f, 6.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.4f, 16.4f)
          }
          // Outer arc
          path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.85f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
          ) {
            moveTo(4.2f, 18.2f)
            arcTo(9.5f, 9.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 19.8f, 18.2f)
          }
        }
        .buildSimpIcon()
    return _Airplay!!
  }

private var _Airplay: ImageVector? = null
