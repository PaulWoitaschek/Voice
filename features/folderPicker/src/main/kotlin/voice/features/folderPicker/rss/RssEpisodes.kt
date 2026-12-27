@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.folderPicker.rss

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import voice.core.data.BookId
import voice.core.freebooks.FreeBookChapter
import voice.core.freebooks.RssCatalog
import voice.core.freebooks.RssChoice
import voice.core.strings.R as StringsR
import voice.core.ui.OnboardingButton
import voice.core.ui.R as UiR
import voice.core.ui.bookText
import voice.core.ui.formatTime
import voice.core.ui.segmentedShape

@Composable
internal fun EpisodePicker(
  catalog: RssCatalog,
  page: RssPage.Search,
  selected: List<FreeBookChapter>,
  onSelection: (List<FreeBookChapter>) -> Unit,
  appendTo: BookId?,
  onCreate: () -> Unit,
  onAppend: () -> Unit,
) {
  val query = page.query
  val matches =
    remember(catalog, query) {
      catalog.feed.episodes.withIndex().filter { it.value.name.contains(query.trim(), true) }
    }
  ReviewList(
    listState = page.listState,
    actions = {
      Detail(
        pluralStringResource(
          StringsR.plurals.library_selection_count,
          selected.size,
          selected.size,
        ),
      )
      if (catalog.books.isNotEmpty() && appendTo == null) {
        TextButton(onClick = onAppend, enabled = selected.isNotEmpty()) {
          Text(stringResource(StringsR.string.rss_add_existing))
        }
      }
      OnboardingButton(
        text =
          stringResource(
            if (appendTo == null) StringsR.string.rss_create else StringsR.string.rss_preview,
          ),
        onClick = onCreate,
        enabled = selected.isNotEmpty(),
      )
    },
  ) {
    if (appendTo != null) item { BookHeading(catalog.books.getValue(appendTo)) }
    item { FeedSearch(query, { page.query = it }, matches.isEmpty()) }
    itemsIndexed(matches) { index, (position, episode) ->
      val owner = catalog.owners[episode.url]
      val checked = episode in selected
      Surface(
        shape = segmentedShape(index, matches.size),
        color = MaterialTheme.colorScheme.surfaceContainer,
      ) {
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .toggleable(
                value = checked,
                enabled = owner == null,
                role = Role.Checkbox,
                onValueChange = { onSelection(if (it) selected + episode else selected - episode) },
              )
              .padding(12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Checkbox(checked, onCheckedChange = null, enabled = owner == null)
          EpisodeText(episode, position, catalog.books[owner])
        }
      }
    }
  }
}

@Composable
internal fun BookPicker(
  books: Map<BookId, String>,
  listState: LazyListState,
  onClick: (BookId) -> Unit,
) {
  ReviewList(listState) {
    itemsIndexed(books.entries.toList()) { index, (id, name) ->
      Surface(
        onClick = { onClick(id) },
        shape = segmentedShape(index, books.size),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
      ) {
        Text(
          name,
          Modifier.fillMaxWidth().padding(16.dp),
          style = MaterialTheme.typography.titleMedium.bookText(),
        )
      }
    }
  }
}

@Composable
internal fun EditBook(
  listState: LazyListState,
  episodes: List<FreeBookChapter>,
  defaultTitle: String,
  appendTo: BookId?,
  busy: Boolean,
  onReorder: (List<FreeBookChapter>) -> Unit,
  onSave: (RssChoice) -> Unit,
) {
  var title by retain { mutableStateOf(defaultTitle) }
  ReviewList(
    listState = listState,
    actions = {
      OnboardingButton(
        text =
          if (appendTo == null)
            pluralStringResource(StringsR.plurals.folder_review_action_add, 1, 1)
          else pluralStringResource(StringsR.plurals.rss_append, episodes.size, episodes.size),
        enabled = !busy && (appendTo != null || title.isNotBlank()),
        onClick = {
          onSave(RssChoice(episodes, title.trim().takeIf { appendTo == null }, appendTo))
        },
      )
    },
  ) {
    item {
      if (appendTo == null) {
        OutlinedTextField(
          value = title,
          onValueChange = { title = it },
          modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
          label = { Text(stringResource(StringsR.string.book_edit_title_label)) },
          shape = MaterialTheme.shapes.large,
          singleLine = true,
        )
      } else BookHeading(title)
      Detail(summary(episodes, chapters = true))
    }
    itemsIndexed(episodes) { index, episode ->
      ChapterRow(episode, index, episodes.size) {
        if (index > 0) {
          IconButton(
            onClick = {
              val ordered = episodes.toMutableList()
              ordered.add(index - 1, ordered.removeAt(index))
              onReorder(ordered)
            },
          ) {
            Icon(
              painterResource(UiR.drawable.ic_keyboard_arrow_down),
              stringResource(StringsR.string.rss_move_up),
              Modifier.rotate(180F),
            )
          }
        }
      }
    }
  }
}

@Composable
internal fun ChapterRow(
  episode: FreeBookChapter,
  index: Int,
  count: Int,
  owner: String? = null,
  trailing: @Composable () -> Unit,
) {
  Surface(
    shape = segmentedShape(index, count),
    color = MaterialTheme.colorScheme.surfaceContainer,
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text((index + 1).toString(), style = MaterialTheme.typography.titleMediumEmphasized)
      EpisodeText(episode, index, owner, Modifier.weight(1F))
      trailing()
    }
  }
}

@Composable
private fun EpisodeText(
  episode: FreeBookChapter,
  index: Int,
  owner: String?,
  modifier: Modifier = Modifier,
) {
  Column(modifier) {
    Text(
      text =
        episode.name.ifBlank {
          stringResource(StringsR.string.playback_chapter_unnamed, index + 1)
        },
      style = MaterialTheme.typography.bodyLarge.bookText(),
    )
    val details = episode.details()
    if (details.isNotEmpty()) Detail(details)
    if (owner != null) Detail(stringResource(StringsR.string.rss_in_book, owner))
  }
}

internal fun FreeBookChapter.details(): String {
  val time = duration.takeIf { it > Duration.ZERO }?.let { formatTime(it.inWholeMilliseconds) }
  return listOfNotNull(published, time).joinToString(" · ")
}

@Composable
internal fun BookHeading(title: String) {
  Text(
    title,
    Modifier.padding(vertical = 8.dp),
    style = MaterialTheme.typography.headlineSmallEmphasized.bookText(),
  )
}
