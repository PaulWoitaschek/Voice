package voice.core.freebooks

import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import voice.core.audiobookshelf.ServerAccount
import voice.core.data.BookCategory
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.folders.AudiobookFolders
import voice.core.featureflag.FeatureFlagFactory
import voice.core.featureflag.MemoryFeatureFlag
import voice.core.settings.Assignment
import voice.core.settings.ExperimentStore

class FreeBooksExperimentTest {

  private val flag = MemoryFeatureFlag(false, key = "free_audiobooks")
  private val memory = MemoryStore(emptyMap<String, Assignment>())
  private val store = ExperimentStore(memory.data, memory::updateData)
  private var hasFolders = false
  private var hasServer = false
  private val audiobookFolders =
    mockk<AudiobookFolders> {
      coEvery { hasAnyFolders() } answers { hasFolders }
    }
  private val serverAccount =
    mockk<ServerAccount> {
      coEvery { isConnected() } answers { hasServer }
    }
  private val contentRepo = MemoryBookContentRepo()
  private val experiment = experiment(FreeBooksFeatureFlag(flag))

  private suspend fun group(): Assignment? = store.data.first()["free_audiobooks"]

  private fun experiment(flag: FreeBooksFeatureFlag) =
    FreeBooksExperiment(
      flag = flag,
      store = store,
      audiobookFolders = audiobookFolders,
      serverAccount = serverAccount,
      contentRepo = contentRepo,
    )

  @Test
  fun `a new listener gets the group of the flag`() = runTest {
    flag.value = true

    experiment.settle()

    assertEquals(expected = true, actual = experiment.inTestGroup.first())
  }

  @Test
  fun `a new listener in the control group sees no free audio series`() = runTest {
    flag.value = false

    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertEquals(expected = Assignment.Control, actual = group())
  }

  @Test
  fun `the group stays when the flag changes, like after the end of the test`() = runTest {
    flag.value = true
    experiment.settle()

    flag.value = false
    experiment.settle()

    assertEquals(expected = true, actual = experiment.inTestGroup.first())
  }

  @Test
  fun `the group stays once the listener has a folder`() = runTest {
    flag.value = false
    experiment.settle()

    hasFolders = true
    flag.value = true
    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
  }

  @Test
  fun `a listener with a folder gets no group`() = runTest {
    hasFolders = true
    flag.value = true

    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertEquals(expected = Assignment.Excluded, actual = group())
  }

  @Test
  fun `a listener with a server gets no group`() = runTest {
    hasServer = true
    flag.value = true

    experiment.settle()

    assertEquals(expected = Assignment.Excluded, actual = group())
  }

  @Test
  fun `a listener with a book gets no group`() = runTest {
    contentRepo.put(content(isActive = true))
    flag.value = true

    experiment.settle()

    assertEquals(expected = Assignment.Excluded, actual = group())
  }

  @Test
  fun `a listener whose only book is gone is new`() = runTest {
    contentRepo.put(content(isActive = false))
    flag.value = true

    experiment.settle()

    assertEquals(expected = Assignment.Test, actual = group())
  }

  @Test
  fun `nobody has a group before the screen that adds books asks`() = runTest {
    flag.value = true

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertNull(group())
  }

  @Test
  fun `the F-Droid build has no remote answer and shows no free audio series`() = runTest {
    val factory =
      mockk<FeatureFlagFactory> {
        every { boolean("free_audiobooks", any(), any()) } answers
          {
            MemoryFeatureFlag(thirdArg<Boolean>())
          }
      }
    val experiment = experiment(FreeBooksFeatureFlag(factory))

    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertNull(group())
  }

  @Test
  fun `a new listener gets the group when the flag answers after the first try`() = runTest {
    experiment.settle()
    assertNull(group())

    experiment.inTestGroup.test {
      assertEquals(expected = false, actual = awaitItem())
      flag.value = true
      experiment.settle()
      assertEquals(expected = true, actual = awaitItem())
    }
  }

  @Test
  fun `a listener who adds a folder before the flag answers gets no group`() = runTest {
    experiment.settle()

    hasFolders = true
    flag.value = true
    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertEquals(expected = Assignment.Excluded, actual = group())
  }

  @Test
  fun `the developer settings put a listener with folders into the test group`() = runTest {
    hasFolders = true
    experiment.settle()

    experiment.inTestGroup.test {
      assertEquals(expected = false, actual = awaitItem())
      flag.overwrite(true)
      assertEquals(expected = true, actual = awaitItem())
    }
  }

  @Test
  fun `the developer settings take a listener out of the test group`() = runTest {
    flag.value = true
    experiment.settle()

    flag.overwrite(false)

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
  }

  private fun content(isActive: Boolean): BookContent {
    val chapter = ChapterId("https://host.test/emma/1.mp3")
    return BookContent(
      id = BookId("podcast://series/emma"),
      playbackSpeed = 1F,
      skipSilence = false,
      isActive = isActive,
      lastPlayedAt = Instant.fromEpochMilliseconds(0),
      addedAt = Instant.fromEpochMilliseconds(0),
      chapters = listOf(chapter),
      currentChapter = chapter,
      positionInChapter = 0,
      status = BookCategory.NOT_STARTED,
      gain = 0F,
      metadata = mockk(),
    )
  }
}
