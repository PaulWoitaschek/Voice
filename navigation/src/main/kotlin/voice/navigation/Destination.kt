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

  @Serializable
  data class Author(val name: String?) : Compose {
    override val trackingName: String
      get() = "Author"
  }

  // platform: an author's entry in the library holds only the books of its section. They can be
  // thousands. That is too many for the saved state, so after a restore the sheet has no books and
  // closes.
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
    val currentType: FolderType? = null,
  ) : Compose {
    override val trackingName: String = "SelectFolderType"
  }

  @Serializable
  data class FindBooks(
    val uri: @Serializable(with = UriSerializer::class) Uri,
    val origin: Origin,
    val added: Boolean = false,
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
  data class AddRssFeed(
    val origin: Origin,
    val sourceId: String? = null,
    val appendTo: BookId? = null,
  ) : Compose {
    override val trackingName: String = "AddRssFeed"
  }

  @Serializable
  data class FreeBooks(val origin: Origin, val entry: Entry = Entry.Catalog) : Compose {
    enum class Entry {
      Catalog,
      Tab,
      Settings;

      val withSources: Boolean
        get() = this != Catalog
    }

    override val trackingName: String
      get() = if (entry.withSources) "AudioSeries" else "FreeBooks"
  }

  @Serializable
  data class AudiobookshelfLogin(
    val origin: Origin,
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
