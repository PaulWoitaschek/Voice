package voice.features.folderPicker.findBooks

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp

// platform: the list is lazy, so each row draws its own piece of the folder panels around it
internal data class RowPanels(
  val level: Int,
  val opens: Boolean,
  val endsFrom: Int?,
)

internal fun List<FindBooksViewState.Row>.panels(): List<RowPanels> {
  return mapIndexed { index, row ->
    val opens = row is FindBooksViewState.Entry && row.content is FindBooksViewState.Content.Books
    val level = row.depth + if (opens) 1 else 0
    val goesOn = getOrNull(index + 1)?.depth ?: 0
    RowPanels(level = level, opens = opens, endsFrom = (goesOn + 1).takeIf { it <= level })
  }
}

// ux: from the fourth panel on the rows keep their width, so deep folders stay readable
internal const val MAX_PANELS = 3
internal val PanelInset = 8.dp
private val PanelGap = 4.dp
private val HeadingGap = 6.dp
private val CardCorner = 20.dp
private val MinCardCorner = 10.dp

private fun panelCorner(level: Int): Dp = 32.dp - PanelInset * (level - 1)

internal fun cardCorner(level: Int): Dp {
  val drawn = level.coerceAtMost(MAX_PANELS)
  return if (drawn == 0) CardCorner
  else (panelCorner(drawn) - PanelInset).coerceIn(MinCardCorner, CardCorner)
}

internal fun Modifier.folderPanels(
  panels: RowPanels,
  tones: List<Color>,
  flush: Boolean = false,
): Modifier {
  val drawn = panels.level.coerceAtMost(MAX_PANELS)
  val endsFrom = panels.endsFrom?.takeIf { it <= drawn }
  val ended = if (endsFrom == null) 0 else drawn - endsFrom + 1
  val opens = panels.opens && panels.level <= MAX_PANELS
  val inset = PanelInset * (if (opens) drawn - 1 else drawn)
  return drawBehind {
      for (level in 1..drawn) {
        val corner = panelCorner(level).toPx()
        val x = PanelInset.toPx() * (level - 1)
        val top = if (opens && level == drawn) HeadingGap.toPx() else -corner
        val bottom =
          if (endsFrom != null && level >= endsFrom) {
            size.height - PanelGap.toPx() - (level - endsFrom) * PanelInset.toPx()
          } else {
            size.height + corner
          }
        // ux: the pieces of the rows above and below go on outside of this row
        clipRect {
          drawRoundRect(
            color = tones[level - 1],
            topLeft = Offset(x, top),
            size = Size(size.width - 2 * x, bottom - top),
            cornerRadius = CornerRadius(corner),
          )
        }
      }
    }
    .padding(
      start = inset,
      end = inset,
      top = if (opens) HeadingGap else 0.dp,
      bottom = if (ended == 0) 0.dp else PanelInset * (if (flush) ended - 1 else ended) + PanelGap,
    )
}
