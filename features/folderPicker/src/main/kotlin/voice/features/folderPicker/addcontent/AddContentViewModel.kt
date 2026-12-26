package voice.features.folderPicker.addcontent

import android.net.Uri
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.ServerAccount
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderType
import voice.core.freebooks.FreeBooksExperiment
import voice.core.freebooks.RssFeedsFeatureFlag
import voice.features.folderPicker.findBooks.FindBooksExperiment
import voice.features.folderPicker.folderPicker.FileTypeSelection
import voice.navigation.Destination
import voice.navigation.Destination.OnboardingCompletion
import voice.navigation.Navigator
import voice.navigation.Origin

internal const val HELP_SURVEY_URL = "https://tally.so/r/Ge6Nqj"

@AssistedInject
class AddContentViewModel(
  private val audiobookFolders: AudiobookFolders,
  private val navigator: Navigator,
  private val serverAccount: ServerAccount,
  private val analytics: Analytics,
  private val findBooksExperiment: FindBooksExperiment,
  private val freeBooksExperiment: FreeBooksExperiment,
  rssFeeds: RssFeedsFeatureFlag,
  dispatcherProvider: DispatcherProvider,
  @Assisted private val origin: Origin,
) {

  // order: the group is set before the screen reads it, as this screen is where it starts
  internal val showFreeBooks: Flow<Boolean> = flow {
    freeBooksExperiment.settle()
    emitAll(freeBooksExperiment.inTestGroup)
  }

  internal fun findFreeBooks() {
    navigator.goTo(Destination.FreeBooks(origin))
  }

  internal val showRssFeeds = rssFeeds.flow.map { it.value }

  internal fun addRssFeed() {
    navigator.goTo(Destination.AddRssFeed(origin))
  }

  internal fun add(
    uri: Uri,
    type: FileTypeSelection,
  ) {
    scope.launch {
      when (type) {
        FileTypeSelection.File -> {
          findBooksExperiment.settle(findsOtherBooks = null, preview = null)
          audiobookFolders.add(uri, FolderType.SingleFile)
          when (origin) {
            Origin.Default -> {
              navigator.setRoot(Destination.BookOverview)
            }
            Origin.Onboarding -> {
              navigator.goTo(OnboardingCompletion)
            }
          }
        }
        FileTypeSelection.Folder -> {
          navigator.goTo(findBooksExperiment.destination(uri, origin))
        }
      }
    }
  }

  internal fun onFolderPickerCancel() {
    analytics.event("folder_picker_cancelled")
  }

  internal fun onHelpAnswer(answer: FolderHelpAnswer) {
    analytics.event("folder_help_answer", mapOf("answer" to answer.value()))
  }

  internal fun openLibriVox() {
    navigator.goTo(Destination.Website("https://librivox.org"))
  }

  internal fun openHelpSurvey() {
    navigator.goTo(Destination.Website(HELP_SURVEY_URL))
  }

  private fun FolderHelpAnswer.value(): String {
    return when (this) {
      FolderHelpAnswer.NoFiles -> "no_files"
      FolderHelpAnswer.NotFound -> "not_found"
      FolderHelpAnswer.OtherApp -> "other_app"
    }
  }

  private val scope = MainScope(dispatcherProvider)

  // product: a connected server is managed in its settings, connecting another one there signs it
  // out first
  internal fun connectAudiobookshelf() {
    scope.launch {
      navigator.goTo(
        if (serverAccount.isConnected()) {
          Destination.AudiobookshelfSettings
        } else {
          Destination.AudiobookshelfLogin(origin)
        },
      )
    }
  }

  internal fun back() {
    navigator.goBack()
  }

  @AssistedFactory
  interface Factory {
    fun create(origin: Origin): AddContentViewModel
  }
}
