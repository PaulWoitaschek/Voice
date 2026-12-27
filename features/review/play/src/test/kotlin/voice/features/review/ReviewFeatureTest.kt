package voice.features.review

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import voice.core.common.FeedbackLinks

@RunWith(AndroidJUnit4::class)
class ReviewFeatureTest {

  @Test
  fun `rating keeps Voice open when Android denies the browser link`() {
    val context = mockk<Context>(relaxUnitFun = true)
    val packageName = "de.ph1b.audiobook"
    every { context.packageName } returns packageName
    every { context.startActivity(match { it.`package` == "com.android.vending" }) } throws
      ActivityNotFoundException()
    val browserUrl = "https://play.google.com/store/apps/details?id=$packageName"
    every { context.startActivity(match { it.dataString == browserUrl }) } throws
      SecurityException()

    context.follow(ReviewAnswer.Rate, "1.2.3")

    verifyOrder {
      context.startActivity(match { it.`package` == "com.android.vending" })
      context.startActivity(match { it.dataString == browserUrl })
    }
  }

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
