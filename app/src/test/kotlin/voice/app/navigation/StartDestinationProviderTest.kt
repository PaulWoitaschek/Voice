package voice.app.navigation

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import voice.navigation.Destination

@RunWith(AndroidJUnit4::class)
class StartDestinationProviderTest {

  @Test
  fun `a new listener starts with the onboarding`() {
    assertEquals(
      expected = listOf<Destination.Compose>(Destination.OnboardingWelcome),
      actual = provider(hasFreeBooks = false)(Intent()),
    )
  }

  @Test
  fun `a listener whose only book is a free book starts in the library`() {
    assertEquals(
      expected = listOf<Destination.Compose>(Destination.BookOverview),
      actual = provider(hasFreeBooks = true)(Intent()),
    )
  }

  private fun provider(hasFreeBooks: Boolean) =
    StartDestinationProvider(
      onboardingCompletedStore = mockk { every { data } returns flowOf(false) },
      audiobookFolders = mockk { coEvery { hasAnyFolders() } returns false },
      currentBookStore = mockk(),
      playerController = mockk(),
      serverAccount = mockk { coEvery { isConnected() } returns false },
      freeBookLibrary = mockk { every { hasBooks } returns flowOf(hasFreeBooks) },
      json = Json,
    )
}
