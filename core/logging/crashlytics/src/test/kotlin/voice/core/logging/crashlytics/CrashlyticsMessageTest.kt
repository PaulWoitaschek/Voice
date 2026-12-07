package voice.core.logging.crashlytics

import java.io.FileNotFoundException
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

class CrashlyticsMessageTest {

  @Test
  fun `a message is kept as it is`() {
    assertEquals(
      expected = "Scan took 120 ms",
      actual = crashlyticsMessage("Scan took 120 ms", throwable = null),
    )
  }

  @Test
  fun `exceptions show only their types`() {
    val throwable =
      IOException(
        "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks",
        FileNotFoundException("/storage/emulated/0/Audiobooks/My Book/01.mp3"),
      )
    assertEquals(
      expected =
        "Could not open the file: java.io.IOException caused by java.io.FileNotFoundException",
      actual = crashlyticsMessage("Could not open the file", throwable),
    )
  }

  @Test
  fun `an out of memory error shows the size it asked for`() {
    val throwable =
      IllegalStateException(
        "/storage/emulated/0/Audiobooks/My Book/01.mp3",
        OutOfMemoryError(
          "Failed to allocate a 52428816 byte allocation with 25165824 free bytes and 24MB until" +
            " OOM, target footprint 536870912, growth limit 536870912",
        ),
      )
    assertEquals(
      expected =
        "Error retrieving metadata: java.lang.IllegalStateException caused by" +
          " java.lang.OutOfMemoryError (52428816 bytes)",
      actual = crashlyticsMessage("Error retrieving metadata", throwable),
    )
  }

  @Test
  fun `an out of memory error without a size shows only its type`() {
    assertEquals(
      expected = "java.lang.OutOfMemoryError",
      actual =
        crashlyticsMessage(
          message = null,
          OutOfMemoryError("pthread_create (1040KB stack) failed: Try again"),
        ),
    )
  }

  @Test
  fun `a non-fatal logs only its type`() {
    assertEquals(
      expected = "java.lang.IllegalStateException",
      actual =
        crashlyticsMessage(
          message = null,
          IllegalStateException("Skipping a book with 30000 chapters"),
        ),
    )
  }
}
