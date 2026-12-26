package voice.core.audiobookshelf.account

import voice.core.audiobookshelf.MemoryStore

internal fun AccountStore(store: MemoryStore<Account?>) =
  AccountStore(store.data, store::updateData)

internal fun SyncedProgressStore(store: MemoryStore<Map<String, SyncedProgress>>) =
  SyncedProgressStore(store.data, store::updateData)

internal fun SyncedBookmarksStore(store: MemoryStore<Map<String, String>>) =
  SyncedBookmarksStore(store.data, store::updateData)
