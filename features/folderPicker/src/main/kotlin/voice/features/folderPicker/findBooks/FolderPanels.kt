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

/**
 * A folder with books is a panel around its heading and all that is in it, one tone away from what
 * it lies on. The list is lazy, so each row draws its own piece of the panels it is in.
 */
internal data class RowPanels(
  // how many panels are around the row. A folder heading is the top of its own panel.
  val level: Int,
  val opens: Boolean,
  // the outermost panel that ends below this row, null when all of them go on
  val endsFrom: Int?,
)

internal fun List<FindBooksViewState.Row>.panels(): List<RowPanels> {
  return mapIndexed { index, row ->
    val opens = row is FindBooksViewState.Entry && row.content is FindBooksViewState.Content.Books
    val level = row.depth + if (opens) 1 else 0
    // a row at this depth or deeper is still in the panel, a heading above it starts the next one
    val goesOn = getOrNull(index + 1)?.depth ?: 0
    RowPanels(level = level, opens = opens, endsFrom = (goesOn + 1).takeIf { it <= level })
  }
}

// from the fourth panel on the rows keep their width, so deep folders stay readable
internal const val MAX_PANELS = 3
internal val PanelInset = 8.dp
private val PanelGap = 4.dp
private val HeadingGap = 6.dp
private val CardCorner = 20.dp
private val MinCardCorner = 10.dp

// each panel is rounder than what is in it by the inset between them
private fun panelCorner(level: Int): Dp = 32.dp - PanelInset * (level - 1)

// the corner of a book card in this many panels
internal fun cardCorner(level: Int): Dp {
  val drawn = level.coerceAtMost(MAX_PANELS)
  return if (drawn == 0) CardCorner
  else (panelCorner(drawn) - PanelInset).coerceIn(MinCardCorner, CardCorner)
}

/** [tones] are the opaque colors of the panels, from the outermost in. */
internal fun Modifier.folderPanels(
  panels: RowPanels,
  tones: List<Color>,
  // for a row that brings its own space below, like a text button
  flush: Boolean = false,
): Modifier {
  val drawn = panels.level.coerceAtMost(MAX_PANELS)
  val endsFrom = panels.endsFrom?.takeIf { it <= drawn }
  val ended = if (endsFrom == null) 0 else drawn - endsFrom + 1
  val opens = panels.opens && panels.level <= MAX_PANELS
  // the heading sits on the edge of its own panel, all other rows inside of theirs
  val inset = PanelInset * (if (opens) drawn - 1 else drawn)
  return drawBehind {
      for (level in 1..drawn) {
        val corner = panelCorner(level).toPx()
        val x = PanelInset.toPx() * (level - 1)
        // a little space above, so the panel doesn't touch the row before it
        val top = if (opens && level == drawn) HeadingGap.toPx() else -corner
        // panels that end together end as one nested corner, each inside the next by the inset
        val bottom =
          if (endsFrom != null && level >= endsFrom) {
            size.height - PanelGap.toPx() - (level - endsFrom) * PanelInset.toPx()
          } else {
            size.height + corner
          }
        // the pieces of the rows above and below go on outside of this row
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
