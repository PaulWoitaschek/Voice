package voice.features.playbackScreen

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavEntry
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import voice.core.common.rootGraphAs
import voice.core.data.BookId
import voice.core.playback.PlaybackError
import voice.core.strings.R as StringsR
import voice.core.ui.CoverTheme
import voice.core.ui.HoldSplashScreenWhile
import voice.features.playbackScreen.view.BookPlayView
import voice.navigation.Destination
import voice.navigation.NavEntryProvider

@Composable
fun BookPlayScreen(bookId: BookId) {
  val viewModel =
    retain(bookId.value) {
      rootGraphAs<BookPlayGraph>().bookPlayViewModelFactory.create(bookId)
    }
  val snackbarHostState = remember { SnackbarHostState() }
  val dialogState = viewModel.dialogState.value
  val viewState = viewModel.viewState()
  HoldSplashScreenWhile(loading = viewState == null)
  if (viewState == null) return
  viewState.playbackFailure?.let { failure ->
    val message =
      stringResource(
        when (failure.error) {
          PlaybackError.Network -> StringsR.string.playback_error_network
          PlaybackError.FileAccess -> StringsR.string.playback_error_local_file
          PlaybackError.UnsupportedFormat -> StringsR.string.playback_error_format
          PlaybackError.Other -> StringsR.string.playback_error_generic
        },
      )
    LaunchedEffect(viewModel, failure) {
      val _ = snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Long)
    }
  }
  val bookmarkAddedMessage = stringResource(StringsR.string.bookmark_added_snackbar)
  val addNoteAction = stringResource(StringsR.string.bookmark_action_add_note)
  val batteryOptimizationMessage =
    stringResource(StringsR.string.playback_battery_optimization_rationale)
  val batteryOptimizationAction =
    stringResource(StringsR.string.playback_battery_optimization_action)
  LaunchedEffect(viewModel) {
    viewModel.viewEffects.collect { viewEffect ->
      when (viewEffect) {
        is BookPlayViewEffect.BookmarkAdded -> {
          val result =
            snackbarHostState.showSnackbar(
              message = bookmarkAddedMessage,
              actionLabel = addNoteAction,
              duration = SnackbarDuration.Short,
            )
          if (result == SnackbarResult.ActionPerformed) {
            viewModel.onAddBookmarkNote(viewEffect.id)
          }
        }
        BookPlayViewEffect.RequestIgnoreBatteryOptimization -> {
          val result =
            snackbarHostState.showSnackbar(
              message = batteryOptimizationMessage,
              duration = SnackbarDuration.Long,
              actionLabel = batteryOptimizationAction,
            )
          if (result == SnackbarResult.ActionPerformed) {
            viewModel.onBatteryOptimizationRequested()
          }
        }
      }
    }
  }
  CoverTheme(cover = viewState.cover) {
    BookPlayView(
      viewState,
      bookId = bookId,
      onPlayClick = viewModel::playPause,
      onFastForwardClick = viewModel::fastForward,
      onRewindClick = viewModel::rewind,
      onSeek = viewModel::seekTo,
      onBookmarkClick = viewModel::onBookmarkClick,
      onBookmarkLongClick = viewModel::onBookmarkLongClick,
      onSkipSilenceClick = { viewModel.skipSilence(!viewState.skipSilence) },
      onSleepTimerClick = viewModel::toggleSleepTimer,
      onVolumeBoostClick = viewModel::onVolumeGainIconClick,
      onSpeedChangeClick = viewModel::onPlaybackSpeedIconClick,
      onCloseClick = viewModel::onCloseClick,
      onBookActionsClick = viewModel::onBookActionsClick,
      onAuthorClick = viewModel::onAuthorClick,
      onSkipToNext = viewModel::next,
      onSkipToPrevious = viewModel::previous,
      onCurrentChapterClick = viewModel::onCurrentChapterClick,
      onJumpBack = viewModel::onJumpBackClick,
      onJumpBackExpire = viewModel::onJumpBackExpire,
      onUpNextClick = viewModel::onUpNextClick,
      onMoreFromFeedClick = viewModel::onMoreFromFeedClick,
      onTimesChange = viewModel::onTimesChange,
      snackbarHostState = snackbarHostState,
    )
    when (dialogState) {
      null -> {}
      is BookPlayDialogViewState.SpeedDialog -> {
        SpeedSheet(
          dialogState = dialogState,
          onSpeedChange = viewModel::onPlaybackSpeedChanged,
          onDismiss = viewModel::dismissDialog,
        )
      }
      is BookPlayDialogViewState.VolumeGainDialog -> {
        VolumeGainSheet(
          dialogState = dialogState,
          onGainChange = viewModel::onVolumeGainChanged,
          onDismiss = viewModel::dismissDialog,
        )
      }
      is BookPlayDialogViewState.SelectChapterDialog -> {
        ChapterSheet(
          items = dialogState.items,
          title = stringResource(StringsR.string.playback_chapters_title),
          currentChapterNumber = viewState.chapterNumber,
          playing = viewState.playing,
          onChapterClick = viewModel::onChapterClick,
          onDismiss = viewModel::dismissDialog,
        )
      }
      is BookPlayDialogViewState.SleepChapterDialog -> {
        ChapterSheet(
          items = dialogState.items,
          title = stringResource(StringsR.string.playback_chapters_title),
          currentChapterNumber = viewState.chapterNumber,
          playing = viewState.playing,
          onChapterClick = viewModel::onSleepChapterClick,
          onDismiss = viewModel::dismissSleepChapterDialog,
        )
      }
      is BookPlayDialogViewState.SleepTimer -> {
        SleepTimerDialog(
          viewState = dialogState.viewState,
          onDismiss = viewModel::dismissDialog,
          onIncrementSleepTime = viewModel::incrementSleepTime,
          onDecrementSleepTime = viewModel::decrementSleepTime,
          onAcceptSleepTime = viewModel::onAcceptSleepTime,
          onAcceptSleepAtEndOfChapter = viewModel::onAcceptSleepAtEndOfChapter,
          onPickSleepChapter = viewModel::onPickSleepChapter,
        )
      }
    }
  }
}

@ContributesTo(AppScope::class)
interface BookPlayGraph {
  val bookPlayViewModelFactory: BookPlayViewModel.Factory
}

@BindingContainer
@ContributesTo(AppScope::class)
object BookPlayProvider {

  @Provides
  @IntoSet
  fun bookPlayNavEntryProvider(): NavEntryProvider<*> =
    NavEntryProvider<Destination.Playback> { key ->
      NavEntry(key) {
        BookPlayScreen(bookId = key.bookId)
      }
    }
}
