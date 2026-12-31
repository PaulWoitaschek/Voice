package voice.app.navigation

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.core.audiobookshelf.ServerLibrary
import voice.core.data.BookId
import voice.core.data.store.CurrentBookStore
import voice.core.playback.PlayerController
import voice.features.onboarding.OnboardingCompletedStore
import voice.navigation.Destination

@RunWith(AndroidJUnit4::class)
class StartDestinationProviderTest {

  private val scope = TestScope()
  private val playerController = mockk<PlayerController>(relaxUnitFun = true)
  private val serverLibrary = mockk<ServerLibrary>(relaxUnitFun = true)
  private val serverBook = BookId("abs://item/item")
  private val playCurrent = Intent("playCurrent")

  @Test
  fun `a new listener starts with the onboarding`() {
    assertEquals(
      expected = listOf<Destination.Compose>(Destination.OnboardingWelcome),
      actual = newListenerProvider(hasFreeBooks = false)(Intent()),
    )
  }

  @Test
  fun `a listener whose only book is a free book starts in the library`() {
    assertEquals(
      expected = listOf<Destination.Compose>(Destination.BookOverview),
      actual = newListenerProvider(hasFreeBooks = true)(Intent()),
    )
  }

  @Test
  fun `a personal feed alone opens the library without the catalog`() {
    val provider = newListenerProvider(hasFreeBooks = false, sources = mapOf("one" to "Stories"))
    assertEquals(listOf<Destination.Compose>(Destination.BookOverview), provider(Intent()))
  }

  private fun newListenerProvider(
    hasFreeBooks: Boolean,
    sources: Map<String, String> = emptyMap(),
  ) =
    StartDestinationProvider(
      onboardingCompletedStore = mockk { every { data } returns flowOf(false) },
      audiobookFolders = mockk { coEvery { hasAnyFolders() } returns false },
      currentBookStore = mockk(),
      playerController = mockk(),
      serverAccount = mockk { coEvery { isConnected() } returns false },
      freeBookLibrary =
        mockk {
          every { hasBooks } returns flowOf(hasFreeBooks)
          every { rssSources } returns flowOf(sources)
        },
      serverLibrary = serverLibrary,
      scope = scope.backgroundScope,
      json = Json,
    )

  @Test
  fun `play current gets the place of a server book from the server, then plays`() = scope.runTest {
    val destinations = provider(serverBook)(playCurrent)
    runCurrent()

    coVerifyOrder {
      serverLibrary.refreshProgress(serverBook)
      playerController.playSelected(serverBook)
    }
    assertEquals(listOf(Destination.BookOverview, Destination.Playback(serverBook)), destinations)
  }

  @Test
  fun `play current plays a server book when the server doesn't answer`() = scope.runTest {
    coEvery { serverLibrary.refreshProgress(serverBook) } coAnswers { awaitCancellation() }

    val _ = provider(serverBook)(playCurrent)
    advanceTimeBy(2.seconds)
    verify(exactly = 0) { playerController.playSelected(serverBook) }

    advanceTimeBy(2.seconds)
    verify { playerController.playSelected(serverBook) }
  }

  @Test
  fun `play current plays a book on the device right away`() = scope.runTest {
    val bookId = BookId("content://book")

    val _ = provider(bookId)(playCurrent)

    verify { playerController.playSelected(bookId) }
    coVerify(exactly = 0) { serverLibrary.refreshProgress(any()) }
  }

  private fun provider(currentBook: BookId) =
    StartDestinationProvider(
      onboardingCompletedStore =
        mockk<OnboardingCompletedStore> { every { data } returns flowOf(true) },
      audiobookFolders = mockk(),
      currentBookStore = mockk<CurrentBookStore> { every { data } returns flowOf(currentBook) },
      playerController = playerController,
      serverAccount = mockk(),
      freeBookLibrary = mockk(),
      serverLibrary = serverLibrary,
      scope = scope.backgroundScope,
      json = Json,
    )
}
