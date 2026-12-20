package voice.features.review

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import voice.core.common.FeedbackLinks

@RunWith(AndroidJUnit4::class)
class ReviewFeatureTest {

  @Test
  fun `each feedback option opens its page on GitHub`() {
    val version = "1.2.3"
    val pages =
      mapOf(
        ReviewAnswer.Idea to FeedbackLinks.IDEAS,
        ReviewAnswer.Bug to FeedbackLinks.bugReport(version),
        ReviewAnswer.Question to FeedbackLinks.QUESTIONS,
      )
    for ((answer, url) in pages) {
      val context = mockk<Context>(relaxUnitFun = true)
      context.follow(answer, version)

      val intent = slot<Intent>()
      verify(exactly = 1) { context.startActivity(capture(intent)) }
      assertEquals(Intent.ACTION_VIEW, intent.captured.action)
      assertEquals(url, intent.captured.dataString)
    }
  }
}
