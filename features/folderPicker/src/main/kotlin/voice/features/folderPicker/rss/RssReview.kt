@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.folderPicker.rss

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import voice.core.freebooks.FreeBookChapter
import voice.core.freebooks.RssFeed
import voice.core.freebooks.RssGroup
import voice.core.freebooks.RssLayout
import voice.core.strings.R as StringsR
import voice.core.ui.VoiceTheme
import voice.core.ui.bookText
import voice.core.ui.segmentedShape
import voice.features.folderPicker.findBooks.BookChange
import voice.features.folderPicker.findBooks.SplitOrJoinSheet
import voice.features.folderPicker.selectType.BookInitial
import voice.features.folderPicker.selectType.ReviewActions
import voice.features.folderPicker.selectType.ReviewHeader
import voice.features.folderPicker.selectType.ReviewItemModifier
import voice.features.folderPicker.selectType.formatDuration

@Composable
internal fun RssReview(
  feed: RssFeed,
  replacing: Boolean,
  busy: Boolean,
  onSave: (RssLayout) -> Unit,
  onBack: () -> Unit,
) {
  var layout by retain(feed) { mutableStateOf(feed.initialLayout()) }
  var fixing by retain(feed) { mutableStateOf(false) }
  var sheet by remember { mutableStateOf<BookChange<RssLayout>?>(null) }
  val groups = remember(feed, layout) { feed.groups(layout) }
  val bookCount = groups.sumOf { if (it.split) it.episodes.size else 1 }
  fun back() {
    if (fixing) fixing = false else onBack()
  }
  BackHandler(onBack = ::back)
  Scaffold(
    topBar = { RssTopBar(replacing, ::back) },
    bottomBar = {
      ReviewActions(
        loading = busy,
        bookCount = bookCount,
        editing = false,
        onAddClick = { if (fixing) fixing = false else onSave(layout) },
        onChangeClick = null,
        onChooseAnotherFolder = onBack,
        primaryText =
          when {
            replacing -> stringResource(StringsR.string.rss_replace_link)
            fixing -> stringResource(StringsR.string.common_action_done)
            else -> null
          },
        onFixClick =
          if (!replacing && !fixing && feed.episodes.size > 1) {
            { fixing = true }
          } else null,
      )
    },
  ) { padding ->
    LazyColumn(
      modifier = Modifier.fillMaxSize().padding(padding),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      item { FeedHeader(feed) }
      if (!replacing) {
        item {
          ReviewHeader(
            loading = false,
            folderName = feed.title,
            bookCount = bookCount,
            subtitle =
              if (fixing && groups.size > 1) stringResource(StringsR.string.rss_hint) else null,
            modifier = ReviewItemModifier,
          )
        }
        groups.forEachIndexed { index, group ->
          item {
            GroupRow(
              group = group,
              index = index,
              showTitles = group.title == feed.title,
              allowChanges = fixing && group.episodes.size > 1,
              onClick = { sheet = feed.change(layout, group) },
            )
          }
          if (group.split) {
            itemsIndexed(group.episodes) { position, _ ->
              Surface(
                modifier = ReviewItemModifier.padding(bottom = 2.dp),
                shape = segmentedShape(position + 1, group.episodes.size + 1),
                color = MaterialTheme.colorScheme.surfaceContainer,
              ) {
                Text(
                  text = "${position + 1}   ${group.episodeName(position)}",
                  style = MaterialTheme.typography.bodyMedium.bookText(),
                  modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
              }
            }
          }
        }
        if (fixing && groups.size > 1) {
          item {
            TextButton(
              onClick = { layout = layout.joinAll() },
              modifier = ReviewItemModifier.padding(top = 8.dp),
            ) {
              Text(stringResource(StringsR.string.folder_review_join_all))
            }
          }
        }
      }
    }
  }
  sheet?.let { change ->
    SplitOrJoinSheet(
      sheet = change,
      onConfirm = {
        layout = change.target
        sheet = null
      },
      onDismiss = { sheet = null },
    )
  }
}

private fun RssFeed.change(layout: RssLayout, group: RssGroup): BookChange<RssLayout> {
  val next = if (layout.joined) layout.restore() else layout.toggle(group.season)
  if (group.split) {
    return BookChange.Join(next, group.title, group.episodes.size, group.episodes.size)
  }
  val names =
    if (layout.joined) {
      groups(next).flatMap {
        if (it.split) it.episodes.indices.map(it::episodeName) else listOf(it.title)
      }
    } else group.episodes.indices.map(group::episodeName)
  return BookChange.Split(next, group.title, names)
}

@Composable
private fun FeedHeader(feed: RssFeed) {
  Row(
    modifier = ReviewItemModifier.padding(vertical = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    if (feed.coverUrl != null) {
      AsyncImage(
        model = "rss+${feed.coverUrl}",
        contentDescription = null,
        modifier = Modifier.size(80.dp).clip(RoundedCornerShape(percent = 12)),
      )
    }
    Column {
      Text(
        text = feed.title,
        style = MaterialTheme.typography.titleLargeEmphasized.bookText(),
        modifier = Modifier.semantics { heading() },
      )
      feed.author?.let { Text(it, style = MaterialTheme.typography.bodyLarge.bookText()) }
      val count = feed.episodes.size
      val duration =
        remember(feed) {
          if (feed.episodes.any { it.duration <= Duration.ZERO }) null
          else feed.episodes.fold(Duration.ZERO) { sum, chapter -> sum + chapter.duration }
        }
      Text(
        text =
          listOfNotNull(
              pluralStringResource(StringsR.plurals.free_books_series_episodes, count, count),
              duration?.let { formatDuration(it) },
            )
            .joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun GroupRow(
  group: RssGroup,
  index: Int,
  showTitles: Boolean,
  allowChanges: Boolean,
  onClick: () -> Unit,
) {
  val count = group.episodes.size
  val stacked = LocalDensity.current.fontScale >= 1.5F
  Surface(
    modifier = ReviewItemModifier.padding(top = 4.dp, bottom = 2.dp),
    shape = segmentedShape(0, if (group.split) count + 1 else 1),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
  ) {
    Row(
      modifier =
        Modifier.then(if (allowChanges) Modifier.clickable(onClick = onClick) else Modifier)
          .padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (!group.split && !stacked) BookInitial(name = group.title, index = index, vivid = true)
      Column(Modifier.weight(1F)) {
        Text(
          text = group.title,
          style = MaterialTheme.typography.titleMedium.bookText(),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        val season = group.season?.let { stringResource(StringsR.string.rss_season, it) }
        val quantity =
          if (group.split) StringsR.plurals.folder_mode_book_count
          else StringsR.plurals.folder_review_chapter_count
        Text(
          text =
            listOfNotNull(season, pluralStringResource(quantity, count, count)).joinToString(" · "),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showTitles && !group.split) {
          Text(
            text =
              group.episodes.indices.take(3).joinToString(" · ", transform = group::episodeName),
            style = MaterialTheme.typography.bodyMedium.bookText(),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (allowChanges && stacked) GroupAction(group.split)
      }
      if (allowChanges && !stacked) GroupAction(group.split)
    }
  }
}

@Composable
private fun GroupAction(split: Boolean) {
  Text(
    text =
      stringResource(
        if (split) StringsR.string.series_join_confirm_action
        else StringsR.string.book_split_confirm_action,
      ),
    style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.primary,
  )
}

@Composable
@PreviewLightDark
@Preview(fontScale = 2F, name = "large text")
@Preview(device = "spec:width=891dp,height=411dp", name = "landscape")
private fun RssReviewPreview() {
  val feed = remember {
    RssFeed(
      "",
      "Babylon Berlin",
      "WDR",
      null,
      listOf("Der nasse Fisch" to 8, "Der stumme Tod" to 6, "Goldstein" to 4).flatMapIndexed {
        index,
        (title, count) ->
        (1..count).map { number ->
          FreeBookChapter("", "$title ($number/$count)", 20.minutes, 0, season = index + 1)
        }
      },
    )
  }
  VoiceTheme { RssReview(feed, replacing = false, busy = false, onSave = {}, onBack = {}) }
}
