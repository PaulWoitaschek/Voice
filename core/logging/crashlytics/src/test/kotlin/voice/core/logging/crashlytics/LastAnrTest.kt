package voice.core.logging.crashlytics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.core.content.getSystemService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

@RunWith(AndroidJUnit4::class)
class LastAnrTest {

  private val activityManager =
    ApplicationProvider.getApplicationContext<Context>().getSystemService<ActivityManager>()!!

  private fun exit(
    reason: Int,
    description: String?,
  ) {
    shadowOf(activityManager)
      .addApplicationExitInfo(
        ApplicationExitInfoBuilder.newBuilder()
          .setReason(reason)
          .setImportance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
          .setTimestamp(1_000)
          .setDescription(description)
          .build(),
      )
  }

  @Test
  fun `a start after an ANR reports why Voice did not answer`() {
    exit(ApplicationExitInfo.REASON_ANR, "executing service de.ph1b.audiobook/.PlaybackService")
    assertEquals(
      expected = "Importance 400 at 1000: executing service de.ph1b.audiobook/.PlaybackService",
      actual = lastAnrMessage(activityManager),
    )
  }

  @Test
  fun `an intent in the reason keeps only its action and component`() {
    exit(
      ApplicationExitInfo.REASON_ANR,
      "Broadcast of Intent { act=voice.WidgetAction " +
        "dat=content://com.android.externalstorage.documents/tree/primary:Audiobooks/My Book " +
        "flg=0x10 cmp=de.ph1b.audiobook/voice.core.playback.receiver.WidgetButtonReceiver " +
        "(has extras) }",
    )
    assertEquals(
      expected =
        "Importance 400 at 1000: Broadcast of Intent { act=voice.WidgetAction " +
          "cmp=de.ph1b.audiobook/voice.core.playback.receiver.WidgetButtonReceiver }",
      actual = lastAnrMessage(activityManager),
    )
  }

  @Test
  fun `an ANR without a reason is reported`() {
    exit(ApplicationExitInfo.REASON_ANR, description = null)
    assertEquals(
      expected = "Importance 400 at 1000: ",
      actual = lastAnrMessage(activityManager),
    )
  }

  @Test
  fun `a start after a crash reports nothing`() {
    exit(ApplicationExitInfo.REASON_CRASH, "crash")
    assertNull(lastAnrMessage(activityManager))
  }

  @Test
  fun `an ANR before the last exit reports nothing`() {
    exit(ApplicationExitInfo.REASON_ANR, "executing service de.ph1b.audiobook/.PlaybackService")
    exit(ApplicationExitInfo.REASON_USER_REQUESTED, description = null)
    assertNull(lastAnrMessage(activityManager))
  }

  @Test
  fun `an intent without an action takes none from its data`() {
    exit(
      ApplicationExitInfo.REASON_ANR,
      "Broadcast of Intent { dat=content://authority/path?contact=Anna flg=0x10 }",
    )
    assertEquals(
      expected = "Importance 400 at 1000: Broadcast of Intent {  }",
      actual = lastAnrMessage(activityManager),
    )
  }

  @Test
  fun `an error of the system reports nothing`() {
    val activityManager =
      mockk<ActivityManager> {
        every { getHistoricalProcessExitReasons(any(), any(), any()) } throws SecurityException()
      }
    assertNull(lastAnrMessage(activityManager))
  }

  @Test
  fun `the first start reports nothing`() {
    assertNull(lastAnrMessage(activityManager))
  }
}
