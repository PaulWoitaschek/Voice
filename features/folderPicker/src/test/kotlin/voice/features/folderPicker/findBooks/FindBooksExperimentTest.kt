package voice.features.folderPicker.findBooks

import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.analytics.api.Analytics
import voice.core.data.folders.AudiobookFolders
import voice.core.featureflag.FeatureFlagFactory
import voice.core.featureflag.MemoryFeatureFlag
import voice.core.settings.FindBooksGroup
import voice.core.settings.FindBooksGroupStore
import voice.features.folderPicker.MemoryStore
import voice.navigation.Destination
import voice.navigation.Origin

@RunWith(AndroidJUnit4::class)
class FindBooksExperimentTest {

  private val flag = MemoryFeatureFlag(FindBooksGroup.None)
  private val savedGroup = MemoryStore<FindBooksGroup?>(null)
  private val store = FindBooksGroupStore(savedGroup.data, savedGroup::updateData)
  private var hasFolders = false
  private val audiobookFolders =
    mockk<AudiobookFolders> {
      coEvery { hasAnyFolders() } answers { hasFolders }
    }
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val experiment =
    FindBooksExperiment(
      flag = FindBooksFeatureFlag(flag),
      store = store,
      audiobookFolders = audiobookFolders,
      analytics = analytics,
    )
  private val uri = "content://folder".toUri()

  @Test
  fun `the saved FindBooks group keeps the preview after an update`() = runTest {
    hasFolders = true
    flag.value = FindBooksGroup.Layouts
    store.assignIfUnset(Json.decodeFromString("\"FindBooks\""))

    assertEquals(
      Destination.FindBooks(uri, Origin.Default),
      experiment.destination(uri, Origin.Default),
    )
    FindBooksUserProperty(analytics, backgroundScope, store).onAppStart(mockk())
    testScheduler.runCurrent()
    verify { analytics.setUserProperty("find_books_group", "find_books") }
  }

  @Test
  fun `the saved Layouts group keeps the layout sheet after an update`() = runTest {
    hasFolders = true
    flag.value = FindBooksGroup.FindBooks
    store.assignIfUnset(Json.decodeFromString("\"Layouts\""))

    assertEquals(
      Destination.SelectFolderType(uri, Origin.Default),
      experiment.destination(uri, Origin.Default),
    )
    FindBooksUserProperty(analytics, backgroundScope, store).onAppStart(mockk())
    testScheduler.runCurrent()
    verify { analytics.setUserProperty("find_books_group", "layouts") }
  }

  @Test
  fun `only the first folder sends the event`() = runTest {
    flag.value = FindBooksGroup.Layouts
    experiment.settle(findsOtherBooks = true, preview = false)
    experiment.settle(findsOtherBooks = true, preview = false)
    verify(exactly = 1) {
      analytics.event("find_books_first_folder", mapOf("group" to "layouts", "differs" to "true"))
    }
  }

  @Test
  fun `listeners in the test group add a folder through the preview`() = runTest {
    flag.value = FindBooksGroup.FindBooks

    assertEquals(
      expected = Destination.FindBooks(uri, Origin.Onboarding),
      actual = experiment.destination(uri, Origin.Onboarding),
    )
  }

  @Test
  fun `listeners in the other group add a folder through the layout sheet`() = runTest {
    flag.value = FindBooksGroup.Layouts

    assertEquals(
      expected = Destination.SelectFolderType(uri, Origin.Default),
      actual = experiment.destination(uri, Origin.Default),
    )
  }

  @Test
  fun `listeners with folders keep the layout sheet after an update and count in no group`() =
    runTest {
      hasFolders = true
      flag.value = FindBooksGroup.FindBooks

      assertEquals(
        expected = Destination.SelectFolderType(uri, Origin.Default),
        actual = experiment.destination(uri, Origin.Default),
      )
      experiment.settle(findsOtherBooks = true, preview = false)

      assertEquals(expected = FindBooksGroup.None, actual = store.data.first())
      verify(exactly = 0) { analytics.event(any(), any()) }
    }

  @Test
  fun `the F-Droid build has no remote answer and adds a folder through the layout sheet`() =
    runTest {
      val factory =
        mockk<FeatureFlagFactory> {
          every { enum<FindBooksGroup>("find_books", any(), any(), any()) } answers
            {
              MemoryFeatureFlag(thirdArg<FindBooksGroup>())
            }
        }
      val experiment =
        FindBooksExperiment(FindBooksFeatureFlag(factory), store, audiobookFolders, analytics)

      assertEquals(
        expected = Destination.SelectFolderType(uri, Origin.Default),
        actual = experiment.destination(uri, Origin.Default),
      )
    }

  @Test
  fun `the group stays from the first folder on`() = runTest {
    flag.value = FindBooksGroup.FindBooks
    experiment.settle(findsOtherBooks = true, preview = true)
    hasFolders = true
    flag.value = FindBooksGroup.Layouts

    assertEquals(expected = FindBooksGroup.FindBooks, actual = experiment.group())
    verify {
      analytics.event(
        "find_books_first_folder",
        mapOf("group" to "find_books", "differs" to "true"),
      )
    }
  }

  @Test
  fun `the group stays when the first thing added is a single file`() = runTest {
    flag.value = FindBooksGroup.FindBooks
    experiment.settle(findsOtherBooks = null, preview = null)
    hasFolders = true

    assertEquals(expected = FindBooksGroup.FindBooks, actual = experiment.group())
    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `without an answer before the first folder, listeners get the layouts and count in no group`() =
    runTest {
      assertEquals(
        expected = Destination.SelectFolderType(uri, Origin.Default),
        actual = experiment.destination(uri, Origin.Default),
      )
      experiment.settle(findsOtherBooks = true, preview = false)
      flag.value = FindBooksGroup.FindBooks

      assertEquals(expected = FindBooksGroup.None, actual = experiment.group())
      verify(exactly = 0) { analytics.event(any(), any()) }
    }

  @Test
  fun `an answer that comes while the listener looks at the layouts keeps them in no group`() =
    runTest {
      assertEquals(
        expected = Destination.SelectFolderType(uri, Origin.Default),
        actual = experiment.destination(uri, Origin.Default),
      )
      flag.value = FindBooksGroup.FindBooks
      experiment.settle(findsOtherBooks = true, preview = false)

      assertEquals(expected = FindBooksGroup.None, actual = experiment.group())
      verify(exactly = 0) { analytics.event(any(), any()) }
    }

  @Test
  fun `the developer settings put a listener with folders into the test group`() = runTest {
    hasFolders = true
    experiment.settle(findsOtherBooks = false, preview = false)

    flag.overwrite(FindBooksGroup.FindBooks)

    assertEquals(expected = FindBooksGroup.FindBooks, actual = experiment.group())
  }

  @Test
  fun `the group is a user property once it is set, so analytics can compare the groups`() =
    runTest {
      FindBooksUserProperty(analytics, backgroundScope, store).onAppStart(mockk())
      testScheduler.runCurrent()

      flag.value = FindBooksGroup.Layouts
      experiment.settle(findsOtherBooks = false, preview = false)
      testScheduler.runCurrent()

      verify { analytics.setUserProperty("find_books_group", "layouts") }
    }
}
