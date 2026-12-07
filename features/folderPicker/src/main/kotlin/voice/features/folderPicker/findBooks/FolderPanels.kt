package voice.features.folderPicker.findBooks

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp

/**
 * A folder with books is a faint panel around its heading and all that is in it. The list is lazy,
 * so each row draws its own piece of the panels it is in.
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
private const val MAX_PANELS = 3
private val Inset = 8.dp
private val PanelEnd = 8.dp
private val PanelGap = 6.dp
private val PanelCorner = 24.dp

internal fun Modifier.folderPanels(
  panels: RowPanels,
  tint: Color,
  outline: Color,
): Modifier {
  val drawn = panels.level.coerceAtMost(MAX_PANELS)
  val endsFrom = panels.endsFrom?.takeIf { it <= drawn }
  val ended = if (endsFrom == null) 0 else drawn - endsFrom + 1
  // the heading sits on the edge of its own panel, all other rows inside of theirs
  val inset = Inset * (if (panels.opens && panels.level <= MAX_PANELS) drawn - 1 else drawn)
  return drawBehind {
      val corner = PanelCorner.toPx()
      val radius = CornerRadius(corner)
      for (level in 1..drawn) {
        val x = Inset.toPx() * (level - 1)
        // a little space above, so the panel doesn't touch the row before it
        val top = if (panels.opens && level == panels.level) PanelGap.toPx() else -corner
        val bottom =
          if (endsFrom != null && level >= endsFrom) {
            size.height - PanelGap.toPx() - (level - endsFrom) * (PanelEnd + PanelGap).toPx()
          } else {
            size.height + corner
          }
        val topLeft = Offset(x, top)
        val panelSize = Size(size.width - 2 * x, bottom - top)
        // the pieces of the rows above and below go on outside of this row
        clipRect {
          drawRoundRect(color = tint, topLeft = topLeft, size = panelSize, cornerRadius = radius)
          drawRoundRect(
            color = outline,
            topLeft = topLeft,
            size = panelSize,
            cornerRadius = radius,
            style = Stroke(width = 1.dp.toPx()),
          )
        }
      }
    }
    .padding(
      start = inset,
      end = inset,
      top = if (panels.opens && panels.level <= MAX_PANELS) PanelGap else 0.dp,
      bottom = (PanelEnd + PanelGap) * ended,
    )
}
