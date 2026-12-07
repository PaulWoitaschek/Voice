package voice.navigation

import android.content.Intent
import android.net.Uri
import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import voice.core.common.serialization.UriSerializer
import voice.core.data.BookId
import voice.core.data.folders.FolderType

sealed interface Destination {

  @Serializable
  data class Playback(val bookId: BookId) : Compose {
    override val trackingName: String
      get() = "Playback"
  }

  @Serializable
  data class Bookmarks(
    val bookId: BookId,
    /** Opens the editor for this bookmark, e.g. to add a note right after saving it. */
    val editBookmarkId: String? = null,
  ) : Compose {
    override val trackingName: String
      get() = "Bookmarks"
  }

  @Serializable
  data class BookActions(val bookId: BookId) : Compose {
    override val trackingName: String
      get() = "BookActions"
  }

  @Serializable
  data class CoverFromInternet(val bookId: BookId) : Compose {
    override val trackingName: String
      get() = "CoverFromInternet"
  }

  data class Website(val url: String) : Destination

  @Serializable
  data class EditCover(
    val bookId: BookId,
    val cover: @Serializable(with = UriSerializer::class) Uri,
  ) : Compose {
    override val trackingName: String
      get() = "EditCover"
  }

  data class Activity(val intent: Intent) : Destination

  @Serializable
  sealed interface Compose : Destination, NavKey {
    val trackingName: String
  }

  @Serializable
  data object Settings : Compose {
    override val trackingName: String
      get() = "Settings"
  }

  @Serializable
  data object SupportVoice : Compose {
    override val trackingName: String
      get() = "SupportVoice"
  }

  @Serializable
  data object ListeningStats : Compose {
    override val trackingName: String
      get() = "ListeningStats"
  }

  @Serializable
  data object DeveloperSettings : Compose {
    override val trackingName: String
      get() = "DeveloperSettings"
  }

  @Serializable
  data object BookOverview : Compose {
    override val trackingName: String
      get() = "BookOverview"
  }

  @Serializable
  data object LibrarySearch : Compose {
    override val trackingName: String
      get() = "LibrarySearch"
  }

  @Serializable
  data class Series(val name: String) : Compose {
    override val trackingName: String
      get() = "Series"
  }

  @Serializable
  data class SeriesActions(val name: String) : Compose {
    override val trackingName: String
      get() = "SeriesActions"
  }

  // null lists the books with no author
  @Serializable
  data class Author(val name: String?) : Compose {
    override val trackingName: String
      get() = "Author"
  }

  // an author's entry in the library holds only the books of its section. They can be thousands.
  // That is too many for the saved state, so after a restore the sheet has no books and closes.
  @Serializable
  data class AuthorActions(
    val name: String?,
    @Transient val bookIds: List<BookId> = emptyList(),
  ) : Compose {
    override val trackingName: String
      get() = "AuthorActions"
  }

  @Serializable
  data object FolderPicker : Compose {
    override val trackingName: String
      get() = "FolderPicker"
  }

  @Serializable
  data class SelectFolderType(
    val uri: @Serializable(with = UriSerializer::class) Uri,
    val origin: Origin,
    // set when changing the type of a folder that was added before
    val currentType: FolderType? = null,
  ) : Compose {
    override val trackingName: String = "SelectFolderType"
  }

  @Serializable
  data class FindBooks(
    val uri: @Serializable(with = UriSerializer::class) Uri,
    val origin: Origin,
    // set for a folder that was added before
    val added: Boolean = false,
    // the book or folder the library opens the folder at
    val focus: @Serializable(with = UriSerializer::class) Uri? = null,
  ) : Compose {
    override val trackingName: String = "FindBooks"
  }

  @Serializable
  data object OnboardingWelcome : Compose {
    override val trackingName: String
      get() = "OnboardingWelcome"
  }

  @Serializable
  data object OnboardingCompletion : Compose {
    override val trackingName: String
      get() = "OnboardingCompletion"
  }

  @Serializable
  data object OnboardingExplanation : Compose {
    override val trackingName: String
      get() = "OnboardingExplanation"
  }

  data object BatteryOptimization : Destination

  @Serializable
  data class AddContent(val origin: Origin) : Compose {
    override val trackingName: String = "AddContent"
  }

  @Serializable
  data class AudiobookshelfLogin(
    val origin: Origin,
    // signs in again after the server declined the stored login
    val renew: Boolean = false,
  ) : Compose {
    override val trackingName: String = "AudiobookshelfLogin"
  }

  @Serializable
  data object AudiobookshelfSettings : Compose {
    override val trackingName: String
      get() = "AudiobookshelfSettings"
  }
}
