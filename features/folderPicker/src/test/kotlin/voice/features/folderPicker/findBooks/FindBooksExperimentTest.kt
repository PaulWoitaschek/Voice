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
import org.junit.runner.RunWith
import voice.core.analytics.api.Analytics
import voice.core.data.folders.AudiobookFolders
import voice.core.featureflag.Assignment
import voice.core.featureflag.ExperimentStore
import voice.core.featureflag.FeatureFlagFactory
import voice.core.featureflag.MemoryFeatureFlag
import voice.features.folderPicker.MemoryDataStore
import voice.navigation.Destination
import voice.navigation.Origin

@RunWith(AndroidJUnit4::class)
class FindBooksExperimentTest {

  private val flag = MemoryFeatureFlag(false, key = "find_books")
  private val store = ExperimentStore(MemoryDataStore<Map<String, Assignment>>(emptyMap()))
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
  private val preview = Destination.FindBooks(uri, Origin.Default)
  private val layouts = Destination.SelectFolderType(uri, Origin.Default)

  private suspend fun group(): Assignment? = store.data.first()["find_books"]

  @Test
  fun `listeners in the test group add a folder through the preview`() = runTest {
    flag.value = true

    assertEquals(
      expected = Destination.FindBooks(uri, Origin.Onboarding),
      actual = experiment.destination(uri, Origin.Onboarding),
    )
  }

  @Test
  fun `listeners in the other group add a folder through the layout sheet`() = runTest {
    flag.value = false

    assertEquals(expected = layouts, actual = experiment.destination(uri, Origin.Default))
    assertEquals(expected = Assignment.Control, actual = group())
  }

  @Test
  fun `listeners with folders keep the layout sheet after an update and count in no group`() =
    runTest {
      hasFolders = true
      flag.value = true

      assertEquals(expected = layouts, actual = experiment.destination(uri, Origin.Default))
      experiment.settle(findsOtherBooks = true)

      assertEquals(expected = Assignment.Excluded, actual = group())
      verify(exactly = 0) { analytics.event(any(), any()) }
    }

  @Test
  fun `the F-Droid build has no remote answer and adds a folder through the layout sheet`() =
    runTest {
      val factory =
        mockk<FeatureFlagFactory> {
          every { boolean("find_books", any(), any()) } answers
            {
              MemoryFeatureFlag(thirdArg<Boolean>())
            }
        }
      val experiment =
        FindBooksExperiment(FindBooksFeatureFlag(factory), store, audiobookFolders, analytics)

      assertEquals(expected = layouts, actual = experiment.destination(uri, Origin.Default))
    }

  @Test
  fun `the group stays from the first folder on`() = runTest {
    flag.value = true
    assertEquals(expected = preview, actual = experiment.destination(uri, Origin.Default))
    experiment.settle(findsOtherBooks = true)
    hasFolders = true
    flag.value = false

    assertEquals(expected = preview, actual = experiment.destination(uri, Origin.Default))
    verify {
      analytics.event(
        "find_books_first_folder",
        mapOf("group" to "test", "differs" to "true"),
      )
    }
  }

  @Test
  fun `only the first folder sends the event`() = runTest {
    flag.value = true
    val _ = experiment.destination(uri, Origin.Default)
    experiment.settle(findsOtherBooks = true)
    hasFolders = true

    experiment.settle(findsOtherBooks = false)

    verify(exactly = 1) { analytics.event("find_books_first_folder", any()) }
  }

  @Test
  fun `the group stays when the first thing added is a single file`() = runTest {
    flag.value = true
    experiment.settle(findsOtherBooks = null)
    hasFolders = true

    assertEquals(expected = preview, actual = experiment.destination(uri, Origin.Default))
    verify(exactly = 0) { analytics.event(any(), any()) }
  }

  @Test
  fun `without an answer before the first folder, listeners get the layouts and count in no group`() =
    runTest {
      assertEquals(expected = layouts, actual = experiment.destination(uri, Origin.Default))
      experiment.settle(findsOtherBooks = true)
      flag.value = true

      assertEquals(expected = layouts, actual = experiment.destination(uri, Origin.Default))
      assertEquals(expected = Assignment.Excluded, actual = group())
      verify(exactly = 0) { analytics.event(any(), any()) }
    }

  @Test
  fun `an answer that comes while the listener looks at the layouts keeps them in no group`() =
    runTest {
      assertEquals(expected = layouts, actual = experiment.destination(uri, Origin.Default))
      flag.value = true
      experiment.settle(findsOtherBooks = true)

      assertEquals(expected = Assignment.Excluded, actual = group())
      verify(exactly = 0) { analytics.event(any(), any()) }
    }

  @Test
  fun `the developer settings put a listener with folders into the test group`() = runTest {
    hasFolders = true
    experiment.settle(findsOtherBooks = false)

    flag.overwrite(true)

    assertEquals(expected = preview, actual = experiment.destination(uri, Origin.Default))
  }
}
