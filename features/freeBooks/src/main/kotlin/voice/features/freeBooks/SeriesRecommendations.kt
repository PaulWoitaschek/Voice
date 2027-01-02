@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.freeBooks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import voice.core.freebooks.SeriesPick
import voice.core.freebooks.SeriesSection
import voice.core.strings.R as StringsR
import voice.core.ui.CoverTheme
import voice.core.ui.MaxContentWidth
import voice.core.ui.R as UiR
import voice.core.ui.bookText

@Composable
internal fun SeriesRecommendations(
  picks: Map<SeriesSection, List<Recommendation>>,
  section: SeriesSection,
  onSelect: (SeriesSection) -> Unit,
  onBookClick: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val sections = SeriesSection.entries.filter { it in picks }
  val selected = section.takeIf { it in picks } ?: sections.first()
  val stories = picks.getValue(selected)
  val fontScale = LocalDensity.current.fontScale
  Column(
    modifier = modifier.wrapContentWidth().widthIn(max = MaxContentWidth),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    FlowRow(
      modifier = Modifier.fillMaxWidth().selectableGroup(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
      itemVerticalAlignment = Alignment.CenterVertically,
    ) {
      sections.forEach { option ->
        SectionButton(
          option,
          selected == option,
          Modifier.widthIn(min = 100.dp * fontScale).weight(1f).fillMaxRowHeight(),
        ) {
          onSelect(option)
        }
      }
    }
    val main = stories.first()
    CoverTheme(main.book.cover) {
      FeaturedSeries(main) { onBookClick(main.book.identifier) }
    }
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(16.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      stories.drop(1).forEach { story ->
        AlternativeSeries(
          story = story,
          onClick = { onBookClick(story.book.identifier) },
          modifier = Modifier.widthIn(min = 280.dp * fontScale).weight(1f),
        )
      }
    }
  }
}

@Composable
private fun SectionButton(
  section: SeriesSection,
  selected: Boolean,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  val (label, icon) =
    when (section) {
      SeriesSection.Tonight ->
        StringsR.string.free_books_discovery_tonight to UiR.drawable.ic_bedtime
      SeriesSection.Nonfiction ->
        StringsR.string.free_books_discovery_nonfiction to UiR.drawable.ic_lightbulb
      SeriesSection.LongListens ->
        StringsR.string.free_books_discovery_long to UiR.drawable.ic_headphones
    }
  val colors = MaterialTheme.colorScheme
  Surface(
    selected = selected,
    onClick = onClick,
    shape = CircleShape,
    color = if (selected) colors.inverseSurface else colors.surface,
    contentColor = if (selected) colors.inverseOnSurface else colors.onSurface,
    border = if (selected) null else BorderStroke(1.dp, colors.outlineVariant),
    modifier = modifier.semantics { role = Role.RadioButton },
  ) {
    Row(
      modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
      Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(16.dp))
      Text(
        stringResource(label),
        style = MaterialTheme.typography.labelLarge,
        textAlign = TextAlign.Center,
      )
    }
  }
}

@Composable
private fun FeaturedSeries(story: Recommendation, onClick: () -> Unit) {
  val (book, pick) = story
  val colors = MaterialTheme.colorScheme
  Surface(
    color = colors.secondaryContainer.copy(alpha = 0.26f).compositeOver(colors.surface),
    contentColor = colors.onSurface,
    shape = MaterialTheme.shapes.extraLarge,
    modifier = Modifier.fillMaxWidth(),
  ) {
    BoxWithConstraints(Modifier.bookButton(book, onClick).padding(14.dp)) {
      val stacked = maxWidth < 260.dp * LocalDensity.current.fontScale
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
          itemVerticalAlignment = Alignment.CenterVertically,
        ) {
          CatalogCover(book, Modifier.fillMaxWidth(if (stacked) 0.23f else 0.32f))
          Column(
            modifier = Modifier.widthIn(min = 124.dp * LocalDensity.current.fontScale).weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text(pick.genre, style = MaterialTheme.typography.labelLarge)
            if (!stacked) StoryIntro(book.title, pick)
          }
        }
        if (stacked) StoryIntro(book.title, pick)
      }
    }
  }
}

@Composable
private fun StoryIntro(title: String, pick: SeriesPick) {
  val colors = MaterialTheme.colorScheme
  val count = pick.episodes
  val episodes = pluralStringResource(StringsR.plurals.free_books_series_episodes, count, count)
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(
      title,
      style =
        MaterialTheme.typography.titleLargeEmphasized.copy(
          textDirection = TextDirection.Content,
          hyphens = Hyphens.Auto,
        ),
    )
    Text(
      pick.pitch,
      style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
    )
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text = listOfNotNull(episodes, pick.length()).joinToString(" · "),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.weight(1f),
      )
      Icon(
        painterResource(UiR.drawable.ic_arrow_forward),
        contentDescription = null,
        tint = colors.surface,
        modifier = Modifier.background(colors.onSurface, CircleShape).padding(6.dp).size(20.dp),
      )
    }
  }
}

@Composable
private fun AlternativeSeries(
  story: Recommendation,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val (book, pick) = story
  FlowRow(
    modifier =
      modifier
        .clip(MaterialTheme.shapes.largeIncreased)
        .bookButton(book, onClick)
        .padding(vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
    itemVerticalAlignment = Alignment.CenterVertically,
  ) {
    CatalogCover(book, Modifier.size(72.dp))
    Row(
      modifier = Modifier.widthIn(min = 164.dp * LocalDensity.current.fontScale).weight(1f),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          pick.pitch,
          style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content),
          color = MaterialTheme.colorScheme.primary,
        )
        Text(
          book.title,
          style =
            MaterialTheme.typography.titleMediumEmphasized
              .bookText()
              .copy(textDirection = TextDirection.Content, hyphens = Hyphens.Auto),
        )
        Text(
          listOfNotNull(pick.length(), pick.genre).joinToString(" · "),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Icon(painterResource(UiR.drawable.ic_chevron_right), contentDescription = null)
    }
  }
}

@Composable
private fun SeriesPick.length(): String? {
  val locale = LocalConfiguration.current.locales[0]
  return remember(duration, locale) { lengthText(duration, locale) }
}
