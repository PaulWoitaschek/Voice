@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package voice.features.freeBooks

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.core.ui.bookText

@Composable
internal fun FreeBookSheet(
  viewState: FreeBookSheetViewState,
  onAdd: () -> Unit,
  onRetry: () -> Unit,
  onDismiss: () -> Unit,
) {
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    // a11y: with a large font, half of the sheet hides the button that adds the book
    sheetState =
      rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
      ),
  ) {
    FreeBookSheetContent(viewState = viewState, onAdd = onAdd, onRetry = onRetry)
  }
}

@Composable
internal fun FreeBookSheetContent(
  viewState: FreeBookSheetViewState,
  onAdd: () -> Unit,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val book = viewState.book
  Column(
    modifier =
      modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .navigationBarsPadding()
        .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    FreeBookCover(cover = book.cover, modifier = Modifier.size(160.dp))
    Spacer(Modifier.height(20.dp))
    Text(
      text = book.title,
      style = MaterialTheme.typography.headlineSmallEmphasized.bookText(),
      textAlign = TextAlign.Center,
      maxLines = 3,
      overflow = TextOverflow.Ellipsis,
    )
    if (book.author != null) {
      Spacer(Modifier.height(4.dp))
      Text(
        text = book.author,
        style = MaterialTheme.typography.bodyLarge.bookText(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Spacer(Modifier.height(8.dp))
    when (val detail = viewState.detail) {
      FreeBookSheetViewState.Detail.Loading ->
        // ux: about as high as what loads, so the sheet doesn't jump much
        Box(Modifier.fillMaxWidth().height(144.dp), contentAlignment = Alignment.Center) {
          LoadingIndicator(Modifier.size(48.dp))
        }
      FreeBookSheetViewState.Detail.Error -> {
        Spacer(Modifier.height(16.dp))
        Text(
          text = stringResource(StringsR.string.free_books_error_message),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        RetryButton(onRetry)
      }
      is FreeBookSheetViewState.Detail.Loaded -> {
        Text(
          text = facts(detail),
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        AddButton(inLibrary = book.inLibrary, onAdd = onAdd)
        Spacer(Modifier.height(12.dp))
        Text(
          text = stringResource(StringsR.string.free_books_public_domain),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
      }
    }
  }
}

@Composable
private fun AddButton(
  inLibrary: Boolean,
  onAdd: () -> Unit,
) {
  val height = ButtonDefaults.MediumContainerHeight
  Button(
    onClick = onAdd,
    enabled = !inLibrary,
    shapes = ButtonDefaults.shapes(),
    contentPadding = ButtonDefaults.contentPaddingFor(height, hasStartIcon = inLibrary),
    modifier = Modifier.fillMaxWidth().heightIn(min = height),
  ) {
    if (inLibrary) {
      Icon(
        painter = painterResource(UiR.drawable.ic_check),
        contentDescription = null,
        modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)),
      )
      Spacer(Modifier.size(ButtonDefaults.iconSpacingFor(height)))
    }
    Text(
      text =
        stringResource(
          if (inLibrary) StringsR.string.free_books_in_library else StringsR.string.free_books_add,
        ),
      style = ButtonDefaults.textStyleFor(height),
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
private fun facts(detail: FreeBookSheetViewState.Detail.Loaded): String {
  val chapters =
    pluralStringResource(
      StringsR.plurals.folder_review_chapter_count,
      detail.chapterCount,
      detail.chapterCount,
    )
  val locale = LocalConfiguration.current.locales[0]
  val length = remember(detail.duration, locale) { lengthText(detail.duration, locale) }
  return if (length == null) chapters else "$chapters · $length"
}

// format: some files of the archive have no length, so a book can have none
internal fun lengthText(
  duration: Duration,
  locale: Locale,
): String? {
  val format = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT)
  val hours = duration.inWholeHours
  val minutes = duration.inWholeMinutes % 60
  return when {
    hours > 0 && minutes > 0 ->
      format.formatMeasures(Measure(hours, MeasureUnit.HOUR), Measure(minutes, MeasureUnit.MINUTE))
    hours > 0 -> format.format(Measure(hours, MeasureUnit.HOUR))
    minutes > 0 -> format.format(Measure(minutes, MeasureUnit.MINUTE))
    else -> null
  }
}

private val previewBook =
  FreeBookViewState(
    identifier = "adventures_holmes",
    title = "The Adventures of Sherlock Holmes",
    author = "Arthur Conan Doyle",
    cover = "",
    inLibrary = false,
  )

@Composable
private fun SheetPreview(
  detail: FreeBookSheetViewState.Detail,
  inLibrary: Boolean = false,
) {
  VoiceTheme {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
      FreeBookSheetContent(
        viewState = FreeBookSheetViewState(previewBook.copy(inLibrary = inLibrary), detail),
        onAdd = {},
        onRetry = {},
        modifier = Modifier.padding(top = 24.dp),
      )
    }
  }
}

@Composable
@PreviewLightDark
@Preview(fontScale = 2F, name = "large text")
private fun FreeBookSheetPreview() {
  SheetPreview(FreeBookSheetViewState.Detail.Loaded(chapterCount = 12, duration = 11.hours))
}

@Composable
@Preview
private fun FreeBookSheetInLibraryPreview() {
  SheetPreview(
    detail =
      FreeBookSheetViewState.Detail.Loaded(chapterCount = 12, duration = 11.hours + 4.minutes),
    inLibrary = true,
  )
}

@Composable
@Preview
private fun FreeBookSheetLoadingPreview() {
  SheetPreview(FreeBookSheetViewState.Detail.Loading)
}

@Composable
@Preview
private fun FreeBookSheetErrorPreview() {
  SheetPreview(FreeBookSheetViewState.Detail.Error)
}
