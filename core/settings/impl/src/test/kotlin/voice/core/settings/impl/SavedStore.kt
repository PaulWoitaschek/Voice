package voice.core.settings.impl

import android.app.Application
import java.io.File

@IgnorableReturnValue
internal fun Application.saved(name: String, content: String): File {
  val file = File(filesDir, "datastore/$name")
  val _ = file.parentFile!!.mkdirs()
  file.writeText(content)
  return file
}
