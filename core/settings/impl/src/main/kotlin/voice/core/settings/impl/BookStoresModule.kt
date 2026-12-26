package voice.core.settings.impl

import android.net.Uri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.nullable
import voice.core.common.serialization.UriSerializer
import voice.core.data.BookId
import voice.core.data.folders.AudiobookFoldersStore
import voice.core.data.folders.FolderContent
import voice.core.data.folders.FolderContentStore
import voice.core.data.folders.FolderType
import voice.core.data.folders.ReportedFoldersStore
import voice.core.data.repo.BookContentRepo
import voice.core.data.store.CurrentBookStore
import voice.core.data.supporter.SupporterStatus
import voice.core.data.supporter.SupporterStatusStore
import voice.core.datastore.Store
import voice.core.datastore.StoreFactory

@BindingContainer
@ContributesTo(AppScope::class)
object BookStoresModule {

  @Provides
  @SingleIn(AppScope::class)
  fun currentBook(factory: StoreFactory, books: BookContentRepo): CurrentBookStore {
    val store =
      factory.create(
        serializer = BookId.serializer().nullable,
        fileName = "currentBook",
        defaultValue = null,
      )
    return CurrentBookStore(store.data, store::updateData) { books.get(it)?.isActive == true }
  }

  @Provides
  @SingleIn(AppScope::class)
  fun supporterStatus(factory: StoreFactory): SupporterStatusStore {
    val store =
      factory.create(
        serializer = SupporterStatus.serializer(),
        defaultValue = SupporterStatus(),
        fileName = "supporterStatus",
      )
    return SupporterStatusStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun folderContents(factory: StoreFactory): FolderContentStore {
    val store =
      factory.create(
        serializer = MapSerializer(UriSerializer, FolderContent.serializer()),
        defaultValue = emptyMap(),
        fileName = "folderContents",
      )
    return FolderContentStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun reportedFolders(factory: StoreFactory): ReportedFoldersStore {
    val store = factory.createUriSet("guessReportedFolders")
    return ReportedFoldersStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun audiobookFolders(factory: StoreFactory): AudiobookFoldersStore {
    val stores =
      FolderType.entries.associateWith { type ->
        val fileName =
          when (type) {
            FolderType.Root -> "audiobookFolders"
            FolderType.SingleFolder -> "SingleFolderAudiobookFolders"
            FolderType.SingleFile -> "SingleFileAudiobookFolders"
            FolderType.Author -> "AuthorAudiobookFolders"
            FolderType.Auto -> "AutoAudiobookFolders"
          }
        factory.createUriSet(fileName)
      }
    return AudiobookFoldersStore(
      data = { stores.getValue(it).data },
      update = { type, transform -> stores.getValue(type).updateData(transform) },
    )
  }

  private fun StoreFactory.createUriSet(name: String): Store<Set<Uri>> =
    create(
      serializer = SetSerializer(UriSerializer),
      fileName = name,
      defaultValue = emptySet(),
    )
}
