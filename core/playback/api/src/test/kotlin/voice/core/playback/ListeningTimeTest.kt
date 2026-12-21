package voice.core.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import voice.core.data.BookId

class ListeningTimeTest {

  private var now = Duration.ZERO
  private val time = ListeningTime { now.inWholeMilliseconds }
  private val dune = BookId("dune")
  private val hyperion = BookId("hyperion")

  @Test
  fun `a pause freezes the interval and a resume adds to total listening time`() {
    now += 1.minutes
    assertNull(time.playing.value)
    assertEquals(Duration.ZERO, time.elapsed)

    time.start(dune)
    val first = assertNotNull(time.playing.value)
    now += 10.seconds
    time.stop()
    now += 4.minutes
    time.stop()
    assertNull(time.playing.value)
    assertEquals(4.minutes, time.pausedFor)
    assertEquals(10.seconds, time.elapsed)

    time.start(dune)
    now += 20.seconds
    assertEquals(10.seconds, first.elapsed)
    assertEquals(20.seconds, time.playing.value?.elapsed)
    assertEquals(30.seconds, time.elapsed)
  }

  @Test
  fun `a new book closes the previous interval even if the last report runs later`() {
    time.start(dune)
    val first = assertNotNull(time.playing.value)
    now += 10.seconds
    time.start(dune)
    now += 5.seconds
    time.start(hyperion)
    now += 20.seconds

    assertEquals(dune, first.bookId)
    assertEquals(15.seconds, first.elapsed)
    assertEquals(hyperion, time.playing.value?.bookId)
    assertEquals(20.seconds, time.playing.value?.elapsed)
    assertEquals(35.seconds, time.elapsed)
  }
}
