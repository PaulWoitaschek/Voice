package voice.core.featureflag

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.analytics.api.Analytics
import voice.core.initializer.AppInitializer
import voice.core.store.Store
import voice.core.store.StoreFactory

@Serializable
enum class Assignment {
  NotAssigned,
  Excluded,
  Control,
  Test,
}

@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<Store<*>>())
class ExperimentStore(store: Store<Map<String, Assignment>>) :
  Store<Map<String, Assignment>> by store {

  @Inject
  constructor(
    factory: StoreFactory,
  ) : this(
    factory.create(
      serializer = MapSerializer(String.serializer(), Assignment.serializer()),
      defaultValue = emptyMap(),
      fileName = "experiments",
    ),
  )
}

class Experiment(
  private val flag: FeatureFlag<Boolean>,
  private val store: ExperimentStore,
) {

  val assignment: Flow<Assignment> =
    combine(flag.flow, store.data) { flagValue, stored ->
      if (flagValue.isOverridden) {
        flagValue.value.toAssignment()
      } else {
        stored[key] ?: Assignment.NotAssigned
      }
    }

  private val key: String
    get() = flag.key

  /**
   * order: Call before the listener sees what the groups differ in, as the group stays from then
   * on. Without an answer from the remote config nothing is stored, and a later call tries again.
   */
  suspend fun settle(isEligible: suspend () -> Boolean): Assignment {
    if (key !in store.data.first()) {
      val flagValue = flag.flow.first()
      val settled =
        when {
          !isEligible() -> Assignment.Excluded
          flagValue.source == FlagSource.Remote -> flagValue.value.toAssignment()
          else -> null
        }
      if (settled != null) {
        val _ = store.updateData { if (key in it) it else it + (key to settled) }
      }
    }
    return assignment.first()
  }

  suspend fun excludeIfNotAssigned(): Assignment {
    val _ = store.updateData { if (key in it) it else it + (key to Assignment.Excluded) }
    return assignment.first()
  }
}

private fun Boolean.toAssignment(): Assignment = if (this) Assignment.Test else Assignment.Control

// platform: at every start, as Firebase drops user properties without analytics consent
@ContributesIntoSet(AppScope::class)
@Inject
class ExperimentUserProperties(
  private val analytics: Analytics,
  private val scope: CoroutineScope,
  private val store: ExperimentStore,
) : AppInitializer {

  override fun onAppStart(application: Application) {
    scope.launch {
      store.data.collect { assignments ->
        assignments.forEach { (key, assignment) ->
          when (assignment) {
            Assignment.Control -> analytics.setUserProperty("${key}_group", "control")
            Assignment.Test -> analytics.setUserProperty("${key}_group", "test")
            Assignment.NotAssigned,
            Assignment.Excluded -> {}
          }
        }
      }
    }
  }
}
