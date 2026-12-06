package voice.core.logging.crashlytics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.os.Build

internal class LastAnr(message: String) : Exception(message)

private val intent = Regex("""Intent \{.*\}""")
private val action = Regex("""(?<= )act=\S+""")
private val component = Regex("""(?<= )cmp=\S+""")

// An intent can carry the URI of a folder or a file, so only its action and component stay.
internal fun lastAnrMessage(activityManager: ActivityManager): String? {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
  val exit =
    runCatching { activityManager.getHistoricalProcessExitReasons(null, 0, 1) }
      .getOrNull()
      ?.firstOrNull() ?: return null
  if (exit.reason != ApplicationExitInfo.REASON_ANR) return null
  val description =
    exit.description.orEmpty().replace(intent) { match ->
      listOfNotNull(action.find(match.value)?.value, component.find(match.value)?.value)
        .joinToString(separator = " ", prefix = "Intent { ", postfix = " }")
    }
  return "Importance ${exit.importance} at ${exit.timestamp}: $description"
}
