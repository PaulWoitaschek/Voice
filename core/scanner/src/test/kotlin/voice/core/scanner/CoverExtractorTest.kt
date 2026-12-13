package voice.core.scanner

import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import voice.core.scanner.matroska.MatroskaCoverExtractor

@RunWith(AndroidJUnit4::class)
class CoverExtractorTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private val coverExtractor =
    CoverExtractor(
      context = ApplicationProvider.getApplicationContext(),
      matroskaCoverExtractor = MatroskaCoverExtractor(ApplicationProvider.getApplicationContext()),
    )

  @Test
  fun `a file that never opens is given up on`() = runTest {
    val file = temporaryFolder.newStalledFile("stalled.mp3")

    assertNull(coverExtractor.extractCover(file.toUri(), temporaryFolder.newFile("cover.jpg")))
  }

  @Test
  fun `an embedded cover that can't be saved gives no answer instead of crashing`() = runTest {
    val cover = File(javaClass.classLoader!!.getResource("mka_with_cover.mka")!!.file)
    // platform: a folder fails to open for writing, the same as a file on a full disk
    val unwritable = temporaryFolder.newFolder("cover.jpg")

    assertNull(coverExtractor.extractCover(cover.toUri(), unwritable))
  }
}
