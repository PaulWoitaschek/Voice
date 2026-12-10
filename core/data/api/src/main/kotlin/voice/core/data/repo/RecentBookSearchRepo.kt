package voice.core.data.repo

import kotlinx.coroutines.flow.Flow

public interface RecentBookSearchRepo {

  public fun flow(): Flow<List<String>>

  public suspend fun add(query: String)

  public suspend fun delete(query: String)

  public suspend fun clear()
}
