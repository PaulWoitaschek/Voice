package voice.core.settings.impl

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import voice.core.datastore.StoreFactory
import voice.core.datastore.legacyBooleanMigration
import voice.core.settings.AmountOfBatteryOptimizationRequestedStore
import voice.core.settings.FindBooksGroup
import voice.core.settings.FindBooksGroupStore
import voice.core.settings.HandledSurveysStore
import voice.core.settings.OnboardingCompletedStore
import voice.core.settings.ReviewPromptState
import voice.core.settings.ReviewPromptStateStore
import voice.core.settings.SupportCardAnsweredStore

@BindingContainer
@ContributesTo(AppScope::class)
object FeatureStateModule {

  @Provides
  @SingleIn(AppScope::class)
  fun onboardingCompleted(factory: StoreFactory): OnboardingCompletedStore {
    val store = factory.boolean("onboardingCompleted", defaultValue = false)
    return OnboardingCompletedStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun supportCardAnswered(factory: StoreFactory): SupportCardAnsweredStore {
    val store = factory.boolean("supportCardAnswered", defaultValue = false)
    return SupportCardAnsweredStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun handledSurveys(factory: StoreFactory): HandledSurveysStore {
    val store =
      factory.create(
        serializer = MapSerializer(String.serializer(), Long.serializer()),
        defaultValue = emptyMap(),
        fileName = "handledSurveys",
      )
    return HandledSurveysStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun findBooksGroup(factory: StoreFactory): FindBooksGroupStore {
    val store =
      factory.create(
        serializer = FindBooksGroup.serializer().nullable,
        fileName = "findBooksGroup",
        defaultValue = null,
      )
    return FindBooksGroupStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun batteryOptimizationRequests(
    factory: StoreFactory,
  ): AmountOfBatteryOptimizationRequestedStore {
    val store = factory.int("amountOfBatteryOptimizationsRequestedStore", 0)
    return AmountOfBatteryOptimizationRequestedStore(store.data, store::updateData)
  }

  @Provides
  @SingleIn(AppScope::class)
  fun reviewPromptState(
    factory: StoreFactory,
    application: Application,
  ): ReviewPromptStateStore {
    val store =
      factory.create(
        serializer = ReviewPromptState.serializer(),
        defaultValue = ReviewPromptState(),
        fileName = "reviewPromptState",
        migration =
          legacyBooleanMigration(
            context = application.applicationContext,
            key = "reviewDialogShown",
            sharedPreferences = null,
          ) { current, shown ->
            if (shown) current.copy(done = true) else current
          },
      )
    return ReviewPromptStateStore(store.data, store::updateData)
  }
}
