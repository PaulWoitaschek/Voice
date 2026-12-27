package voice.features.review

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import voice.core.common.FeedbackLinks
import voice.core.common.rootGraphAs
import voice.core.logging.api.Logger

@Composable
fun ReviewFeature(canShow: Boolean) {
  val controller = remember { rootGraphAs<ReviewGraph>().reviewPromptController }
  var prompt by remember { mutableStateOf<ReviewPrompt?>(null) }
  if (canShow) {
    LaunchedEffect(Unit) {
      // ux: the library comes first
      delay(2.seconds)
      prompt = controller.prompt()
    }
  }
  val context = LocalContext.current
  prompt
    ?.takeIf { canShow }
    ?.let { current ->
      ReviewPromptSheet(
        prompt = current,
        onAnswer = { answer ->
          prompt = null
          controller.answer(current, answer)
          context.follow(answer, controller.versionName)
        },
      )
    }
}

internal fun Context.follow(
  answer: ReviewAnswer,
  versionName: String,
) {
  when (answer) {
    ReviewAnswer.Rate -> openStoreListing()
    ReviewAnswer.Idea -> open(Intent(Intent.ACTION_VIEW, FeedbackLinks.IDEAS.toUri()))
    ReviewAnswer.Bug ->
      open(Intent(Intent.ACTION_VIEW, FeedbackLinks.bugReport(versionName).toUri()))
    ReviewAnswer.Question -> open(Intent(Intent.ACTION_VIEW, FeedbackLinks.QUESTIONS.toUri()))
    ReviewAnswer.Later -> Unit
  }
}

private fun Context.openStoreListing() {
  val market =
    Intent(Intent.ACTION_VIEW, "market://details?id=$packageName".toUri())
      .setPackage("com.android.vending")
  try {
    startActivity(market)
  } catch (_: ActivityNotFoundException) {
    open(
      Intent(
        Intent.ACTION_VIEW,
        "https://play.google.com/store/apps/details?id=$packageName".toUri(),
      ),
    )
  }
}

private fun Context.open(intent: Intent) {
  try {
    startActivity(intent)
  } catch (e: ActivityNotFoundException) {
    Logger.w(e, "Nothing can open ${intent.action}")
  } catch (_: SecurityException) {
    Logger.w("Android denied opening a review or feedback link")
  }
}

@ContributesTo(AppScope::class)
interface ReviewGraph {
  val reviewPromptController: ReviewPromptController
}
