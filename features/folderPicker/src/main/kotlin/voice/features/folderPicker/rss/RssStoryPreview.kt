@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.folderPicker.rss

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import voice.core.data.BookId
import voice.core.freebooks.RssCatalog
import voice.core.freebooks.RssChoice
import voice.core.freebooks.RssFollow
import voice.core.freebooks.RssStory
import voice.core.strings.R as StringsR
import voice.core.ui.OnboardingButton
import voice.core.ui.segmentedShape

@Composable
internal fun StoryPreview(
  catalog: RssCatalog,
  books: List<RssStory>,
  fromPicker: Boolean,
  pinActions: Boolean,
  busy: Boolean,
  onChoose: () -> Unit,
  onOpenBook: (BookId) -> Unit,
  onSave: (RssChoice) -> Unit,
) {
  val series = books.first().series
  var seasonNumber by rememberSaveable {
    mutableStateOf(books.singleOrNull()?.season?.takeIf { fromPicker })
  }
  val season = seasonNumber?.let { number -> books.first { it.season == number } }
  val scope = series?.let { RssFollow(it, season?.season) }
  val chosen = season?.let { listOf(it) } ?: books
  val episodes = remember(chosen) { chosen.flatMap { it.episodes } }
  val owners = episodes.mapNotNull { catalog.owners[it.url] }.distinct()
  val hasNew = episodes.any { it.url !in catalog.owners }
  val inherited = scope?.season != null && RssFollow(scope.series) in catalog.follows
  val follows = scope in catalog.follows || inherited
  fun seasonBook(story: RssStory) = series?.let { catalog.seasons[RssFollow(it, story.season)] }
  val hasSeason = chosen.any { seasonBook(it) != null }
  var follow by
    rememberSaveable(scope) {
      mutableStateOf(scope != null && (follows || !hasSeason && owners.isEmpty()))
    }
  val owner = season?.let(::seasonBook) ?: owners.singleOrNull()
  val title = series ?: books.first().title
  val canSave = if (scope == null) hasNew && owners.isEmpty() else hasNew || follows != follow

  ReviewList(
    pinActions = pinActions || scope == null,
    actions = {
      if (!fromPicker && catalog.feed.episodes.size > 1) {
        TextButton(onClick = onChoose, enabled = !busy) {
          Text(stringResource(StringsR.string.rss_choose))
        }
      }
      if (canSave && owner != null) {
        TextButton(onClick = { onOpenBook(owner) }, enabled = !busy) {
          Text(openLabel(catalog, owner))
        }
      }
      if (scope != null && (hasNew || hasSeason || follows)) {
        FollowSelection(scope, follow, inherited) { follow = it }
      }
      when {
        canSave -> {
          val count = chosen.count { story ->
            seasonBook(story) == null && story.episodes.any { it.url !in catalog.owners }
          }
          OnboardingButton(
            text =
              if (count > 0)
                pluralStringResource(StringsR.plurals.folder_review_action_add, count, count)
              else stringResource(StringsR.string.common_action_save),
            enabled = !busy,
            onClick = { onSave(RssChoice(episodes, scope = scope, follow = follow)) },
          )
        }
        owner != null -> {
          OnboardingButton(
            text = openLabel(catalog, owner),
            enabled = !busy,
            onClick = { onOpenBook(owner) },
          )
        }
      }
    },
  ) {
    item {
      if (title != catalog.feed.title && (series != null || episodes.size > 1)) BookHeading(title)
      if (books.sumOf { it.episodes.size } == catalog.feed.episodes.size && !fromPicker) {
        FeedHeader(catalog.feed, chapters = scope == null)
      } else if (scope == null || fromPicker) {
        if (fromPicker)
          Text(stringResource(StringsR.string.rss_season, requireNotNull(season?.season)))
        Detail(summary(episodes, chapters = true))
      }
    }
    if (scope != null && !fromPicker) {
      item { SeriesOptions(books, season) { seasonNumber = it?.season } }
    }
    if (scope == null || season != null) {
      itemsIndexed(episodes) { index, episode ->
        val id = catalog.owners[episode.url]
        ChapterRow(episode, index, episodes.size, catalog.books[id]) {
          if (id != null && id != owner) {
            TextButton(onClick = { onOpenBook(id) }) {
              Text(openLabel(catalog, id))
            }
          }
        }
      }
    }
  }
}

@Composable
private fun openLabel(catalog: RssCatalog, id: BookId): String =
  stringResource(
    if (id in catalog.hidden) StringsR.string.rss_show_open else StringsR.string.rss_open,
  )

@Composable
private fun SeriesOptions(
  books: List<RssStory>,
  selected: RssStory?,
  onSelect: (RssStory?) -> Unit,
) {
  Detail(stringResource(StringsR.string.rss_each_season))
  Column(
    modifier = Modifier.selectableGroup().padding(top = 12.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    val total = books.sumOf { it.episodes.size }
    val count =
      pluralStringResource(StringsR.plurals.folder_mode_book_count, books.size, books.size)
    val episodes = pluralStringResource(StringsR.plurals.free_books_series_episodes, total, total)
    SeasonOption(
      label = stringResource(StringsR.string.rss_entire),
      detail = "$count · $episodes",
      index = 0,
      size = books.size + 1,
      selected = selected == null,
      onClick = { onSelect(null) },
    )
    books.forEachIndexed { index, book ->
      val title = book.title.takeIf { it != book.series }
      SeasonOption(
        label = stringResource(StringsR.string.rss_season, requireNotNull(book.season)),
        detail = listOfNotNull(title, summary(book.episodes)).joinToString(" · "),
        index = index + 1,
        size = books.size + 1,
        selected = selected == book,
        onClick = { onSelect(book) },
      )
    }
  }
}

@Composable
private fun SeasonOption(
  label: String,
  detail: String,
  index: Int,
  size: Int,
  selected: Boolean,
  onClick: () -> Unit,
) {
  Surface(
    color =
      if (selected) MaterialTheme.colorScheme.secondaryContainer
      else MaterialTheme.colorScheme.surfaceContainer,
    shape = segmentedShape(index, size),
  ) {
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .selectable(selected, role = Role.RadioButton, onClick = onClick)
          .padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      RadioButton(selected, onClick = null)
      Column {
        Text(label, style = MaterialTheme.typography.titleMediumEmphasized)
        Detail(detail)
      }
    }
  }
}

@Composable
private fun FollowSelection(
  scope: RssFollow,
  follow: Boolean,
  inherited: Boolean,
  onChange: (Boolean) -> Unit,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .toggleable(follow, enabled = !inherited, role = Role.Checkbox, onValueChange = onChange)
        .padding(14.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Checkbox(follow, onCheckedChange = null, enabled = !inherited)
    Column {
      Text(
        stringResource(
          if (scope.season == null) StringsR.string.rss_follow_series
          else StringsR.string.rss_follow_season,
        ),
        style = MaterialTheme.typography.titleSmallEmphasized,
      )
      Detail(
        stringResource(
          if (inherited) StringsR.string.rss_inherited else StringsR.string.rss_manual,
        ),
      )
    }
  }
}
