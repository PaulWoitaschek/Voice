package voice.core.settings.impl

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import java.io.File
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.account.SyncedBookmarksStore
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.datastore.Store
import voice.core.datastore.jsonFileStore
import voice.core.settings.Setting

@BindingContainer
@ContributesTo(AppScope::class)
object AudiobookshelfStoresModule {
  @Provides
  @IntoSet
  fun downloads(preferences: PreferencesStore): Setting<*> = preferences.downloadOverMobileData

  @Provides
  @SingleIn(AppScope::class)
  fun account(context: Context): AccountStore {
    val store =
      jsonStore(
        context = context,
        fileName = "account",
        serializer = Account.serializer().nullable,
        defaultValue = null,
      )
    return AccountStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun progress(context: Context): SyncedProgressStore {
    val store =
      jsonStore(
        context = context,
        fileName = "syncedProgress",
        serializer = MapSerializer(String.serializer(), SyncedProgress.serializer()),
        defaultValue = emptyMap(),
      )
    return SyncedProgressStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun bookmarks(context: Context): SyncedBookmarksStore {
    val store =
      jsonStore(
        context = context,
        fileName = "syncedBookmarks",
        serializer = MapSerializer(String.serializer(), String.serializer()),
        defaultValue = emptyMap(),
      )
    return SyncedBookmarksStore(store.data, store::updateData)
  }

  private val format = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
  }

  internal fun <T> jsonStore(
    context: Context,
    fileName: String,
    serializer: KSerializer<T>,
    defaultValue: T,
  ): Store<T> {
    return jsonFileStore(serializer, defaultValue, format) {
      File(context.filesDir, "audiobookshelf/$fileName.json")
    }
  }
}
