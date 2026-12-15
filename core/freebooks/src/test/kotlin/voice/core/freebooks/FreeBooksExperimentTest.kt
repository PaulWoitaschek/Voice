package voice.core.freebooks

import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.audiobookshelf.ServerAccount
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.data.folders.AudiobookFolders
import voice.core.featureflag.FeatureFlagFactory
import voice.core.featureflag.MemoryFeatureFlag

class FreeBooksExperimentTest {

  private val flag = MemoryFeatureFlag(FreeBooksGroup.None)
  private val store = FreeBooksGroupStore(MemoryDataStore<FreeBooksGroup?>(null))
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
  private val analytics = mockk<Analytics>(relaxUnitFun = true)
  private val experiment = experiment(FreeBooksFeatureFlag(flag))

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
    flag.value = FreeBooksGroup.Test

    experiment.settle()

    assertEquals(expected = true, actual = experiment.inTestGroup.first())
  }

  @Test
  fun `a new listener in the control group sees no free audiobooks`() = runTest {
    flag.value = FreeBooksGroup.Control

    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertEquals(expected = FreeBooksGroup.Control, actual = store.data.first())
  }

  @Test
  fun `the group stays when the flag changes, like after the end of the test`() = runTest {
    flag.value = FreeBooksGroup.Test
    experiment.settle()

    flag.value = FreeBooksGroup.None
    experiment.settle()

    assertEquals(expected = true, actual = experiment.inTestGroup.first())
  }

  @Test
  fun `the group stays once the listener has a folder`() = runTest {
    flag.value = FreeBooksGroup.Control
    experiment.settle()

    hasFolders = true
    flag.value = FreeBooksGroup.Test
    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
  }

  @Test
  fun `a listener with a folder gets no group`() = runTest {
    hasFolders = true
    flag.value = FreeBooksGroup.Test

    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertEquals(expected = FreeBooksGroup.None, actual = store.data.first())
  }

  @Test
  fun `a listener with a server gets no group`() = runTest {
    hasServer = true
    flag.value = FreeBooksGroup.Test

    experiment.settle()

    assertEquals(expected = FreeBooksGroup.None, actual = store.data.first())
  }

  @Test
  fun `a listener with a book gets no group`() = runTest {
    contentRepo.put(content(isActive = true))
    flag.value = FreeBooksGroup.Test

    experiment.settle()

    assertEquals(expected = FreeBooksGroup.None, actual = store.data.first())
  }

  @Test
  fun `a listener whose only book is gone is new`() = runTest {
    contentRepo.put(content(isActive = false))
    flag.value = FreeBooksGroup.Test

    experiment.settle()

    assertEquals(expected = FreeBooksGroup.Test, actual = store.data.first())
  }

  @Test
  fun `nobody has a group before the screen that adds books asks`() = runTest {
    flag.value = FreeBooksGroup.Test

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertNull(store.data.first())
  }

  @Test
  fun `the F-Droid build has no remote answer and shows no free audiobooks`() = runTest {
    val factory =
      mockk<FeatureFlagFactory> {
        every { enum<FreeBooksGroup>("free_audiobooks", any(), any(), any()) } answers
          {
            MemoryFeatureFlag(thirdArg<FreeBooksGroup>())
          }
      }
    val experiment = experiment(FreeBooksFeatureFlag(factory))

    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertNull(store.data.first())
  }

  @Test
  fun `a new listener gets the group when the flag answers after the first try`() = runTest {
    experiment.settle()
    assertNull(store.data.first())

    experiment.inTestGroup.test {
      assertEquals(expected = false, actual = awaitItem())
      flag.value = FreeBooksGroup.Test
      experiment.settle()
      assertEquals(expected = true, actual = awaitItem())
    }
  }

  @Test
  fun `a listener who adds a folder before the flag answers gets no group`() = runTest {
    experiment.settle()

    hasFolders = true
    flag.value = FreeBooksGroup.Test
    experiment.settle()

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
    assertEquals(expected = FreeBooksGroup.None, actual = store.data.first())
  }

  @Test
  fun `the developer settings put a listener with folders into the test group`() = runTest {
    hasFolders = true
    experiment.settle()

    experiment.inTestGroup.test {
      assertEquals(expected = false, actual = awaitItem())
      flag.overwrite(FreeBooksGroup.Test)
      assertEquals(expected = true, actual = awaitItem())
    }
  }

  @Test
  fun `the developer settings take a listener out of the test group`() = runTest {
    flag.value = FreeBooksGroup.Test
    experiment.settle()

    flag.overwrite(FreeBooksGroup.Control)

    assertEquals(expected = false, actual = experiment.inTestGroup.first())
  }

  @Test
  fun `the group is a user property once it is set, so analytics can compare the groups`() =
    runTest {
      flag.value = FreeBooksGroup.Control
      experiment.settle()

      FreeBooksUserProperty(analytics, backgroundScope, store).onAppStart(mockk())
      testScheduler.runCurrent()

      verify { analytics.setUserProperty("free_audiobooks_group", "control") }
    }

  @Test
  fun `a listener with no group has no user property`() = runTest {
    hasFolders = true
    experiment.settle()

    FreeBooksUserProperty(analytics, backgroundScope, store).onAppStart(mockk())
    testScheduler.runCurrent()

    verify(exactly = 0) { analytics.setUserProperty(any(), any()) }
  }

  private fun content(isActive: Boolean): BookContent {
    val chapter = ChapterId("https://archive.org/download/emma/1.mp3")
    return BookContent(
      id = BookId("librivox://item/emma"),
      playbackSpeed = 1F,
      skipSilence = false,
      isActive = isActive,
      lastPlayedAt = Instant.fromEpochMilliseconds(0),
      addedAt = Instant.fromEpochMilliseconds(0),
      chapters = listOf(chapter),
      currentChapter = chapter,
      positionInChapter = 0,
      gain = 0F,
      metadata = mockk(),
    )
  }
}
