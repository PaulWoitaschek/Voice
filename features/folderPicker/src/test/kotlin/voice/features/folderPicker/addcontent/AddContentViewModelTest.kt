package voice.features.folderPicker.addcontent

import android.net.Uri
import io.mockk.coEvery
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.common.DispatcherProvider
import voice.core.data.folders.AudiobookFolders
import voice.core.data.folders.FolderType
import voice.core.freebooks.FreeBooksExperiment
import voice.features.folderPicker.findBooks.FindBooksExperiment
import voice.features.folderPicker.folderPicker.FileTypeSelection
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

class AddContentViewModelTest {

  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val navigator = mockk<Navigator>(relaxUnitFun = true)
  private val audiobookFolders = mockk<AudiobookFolders>(relaxUnitFun = true)
  private val findBooksExperiment = mockk<FindBooksExperiment>(relaxUnitFun = true)
  private val inTestGroup = MutableStateFlow(false)
  private val freeBooksExperiment =
    mockk<FreeBooksExperiment>(relaxUnitFun = true) {
      every { inTestGroup } returns this@AddContentViewModelTest.inTestGroup
    }
  private val uri = mockk<Uri>()

  @Test
  fun `onboarding, add books, test group, the screen shows find free audio series`() = runTest {
    inTestGroup.value = true

    assertEquals(expected = true, actual = viewModel().showFreeBooks.first())
  }

  @Test
  fun `onboarding, add books, control group, the screen is like today`() = runTest {
    assertEquals(expected = false, actual = viewModel().showFreeBooks.first())
  }

  @Test
  fun `the screen sets the group of the listener before it reads the group`() = runTest {
    val _ = viewModel().showFreeBooks.first()

    coVerifyOrder {
      freeBooksExperiment.settle()
      val _ = freeBooksExperiment.inTestGroup
    }
  }

  @Test
  fun `add books, test group, find free audio series opens the free audio series`() = runTest {
    viewModel().findFreeBooks()

    verify { navigator.goTo(Destination.FreeBooks(Origin.Onboarding)) }
  }

  @Test
  fun `each answer to why no audiobooks were found is logged`() = runTest {
    val viewModel = viewModel()

    FolderHelpAnswer.entries.forEach(viewModel::onHelpAnswer)

    verifyOrder {
      analytics.event("folder_help_answer", mapOf("answer" to "no_files"))
      analytics.event("folder_help_answer", mapOf("answer" to "not_found"))
      analytics.event("folder_help_answer", mapOf("answer" to "other_app"))
    }
  }

  @Test
  fun `the survey opens its website`() = runTest {
    viewModel().openHelpSurvey()

    verify { navigator.goTo(Destination.Website(HELP_SURVEY_URL)) }
  }

  @Test
  fun `LibriVox opens its website`() = runTest {
    viewModel().openLibriVox()

    verify { navigator.goTo(Destination.Website("https://librivox.org")) }
  }

  @Test
  fun `a single file is added as one book, and the group stays from then on`() = runTest {
    viewModel().add(uri, FileTypeSelection.File)
    runCurrent()

    coVerifyOrder {
      findBooksExperiment.settle(findsOtherBooks = null, preview = null)
      audiobookFolders.add(uri, FolderType.SingleFile)
    }
  }

  @Test
  fun `a folder opens what the group of the listener adds folders with`() = runTest {
    val destination = Destination.SelectFolderType(uri, Origin.Onboarding)
    coEvery { findBooksExperiment.destination(uri, Origin.Onboarding) } returns destination

    viewModel().add(uri, FileTypeSelection.Folder)
    runCurrent()

    verify { navigator.goTo(destination) }
  }

  private fun TestScope.viewModel() =
    AddContentViewModel(
      audiobookFolders = audiobookFolders,
      navigator = navigator,
      serverAccount = mockk(),
      analytics = analytics,
      findBooksExperiment = findBooksExperiment,
      freeBooksExperiment = freeBooksExperiment,
      dispatcherProvider = DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
      origin = Origin.Onboarding,
    )
}
