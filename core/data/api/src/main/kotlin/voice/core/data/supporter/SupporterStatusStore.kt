package voice.core.data.supporter

import kotlinx.coroutines.flow.Flow
import voice.core.data.store.Update

public class SupporterStatusStore(
  public val data: Flow<SupporterStatus>,
  private val update: Update<SupporterStatus>,
) {

  public suspend fun updateStatus(transform: (SupporterStatus) -> SupporterStatus) {
    val _ = update { transform(it) }
  }
}
