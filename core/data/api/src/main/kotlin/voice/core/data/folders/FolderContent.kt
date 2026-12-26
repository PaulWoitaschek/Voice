package voice.core.data.folders

import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import voice.core.data.store.Update

@Serializable
public enum class FolderContent {
  Book,
  Books,
}

public class FolderContentStore(
  public val data: Flow<Map<Uri, FolderContent>>,
  private val update: Update<Map<Uri, FolderContent>>,
) {

  // product: Stays as first guessed, so new files never split or join books.
  public suspend fun saveGuesses(guesses: Map<Uri, FolderContent>) {
    if (guesses.isNotEmpty()) {
      val _ = update { guesses + it }
    }
  }

  public suspend fun saveChoices(choices: Map<Uri, FolderContent>) {
    val _ = update { it + choices }
  }
}
