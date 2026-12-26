package voice.core.featureflag

import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import voice.core.analytics.api.Analytics
import voice.core.settings.Assignment
import voice.core.settings.ExperimentStore

class ExperimentTest {

  private val flag = MemoryFeatureFlag(false, key = "new_thing")
  private val memory = MemoryStore(emptyMap<String, Assignment>())
  private val store = ExperimentStore(memory.data, memory::updateData)
  private val experiment = Experiment(flag, store)

  @Test
  fun `a remote true puts an eligible listener into the test group`() = runTest {
    flag.value = true

    assertEquals(Assignment.Test, experiment.settle { true })
  }

  @Test
  fun `a remote false puts an eligible listener into the control group`() = runTest {
    flag.value = false

    assertEquals(Assignment.Control, experiment.settle { true })
  }

  @Test
  fun `without a remote answer the listener has no group, and a later call tries again`() =
    runTest {
      assertEquals(Assignment.NotAssigned, experiment.settle { true })

      flag.value = true

      assertEquals(Assignment.Test, experiment.settle { true })
    }

  @Test
  fun `a listener who is not eligible stays out of the test`() = runTest {
    flag.value = true
    assertEquals(Assignment.Excluded, experiment.settle { false })

    assertEquals(Assignment.Excluded, experiment.settle { true })
  }

  @Test
  fun `the group stays when the remote answer changes`() = runTest {
    flag.value = true
    val _ = experiment.settle { true }

    flag.value = false

    assertEquals(Assignment.Test, experiment.settle { true })
    assertEquals(Assignment.Test, experiment.assignment.first())
  }

  @Test
  fun `a listener without a group can be kept out for good`() = runTest {
    assertEquals(Assignment.Excluded, experiment.excludeIfNotAssigned())

    flag.value = true

    assertEquals(Assignment.Excluded, experiment.settle { true })
  }

  @Test
  fun `a listener with a group keeps it when the others are kept out`() = runTest {
    flag.value = true
    val _ = experiment.settle { true }

    assertEquals(Assignment.Test, experiment.excludeIfNotAssigned())
  }

  @Test
  fun `an exclusion while eligibility is checked keeps the listener out`() = runTest {
    flag.value = true

    val assignment = experiment.settle {
      val _ = experiment.excludeIfNotAssigned()
      true
    }

    assertEquals(Assignment.Excluded, assignment)
  }

  @Test
  fun `the developer settings win over the stored group`() = runTest {
    val _ = experiment.settle { false }

    flag.overwrite(true)

    assertEquals(Assignment.Test, experiment.assignment.first())
    assertEquals(mapOf("new_thing" to Assignment.Excluded), store.data.first())
  }

  @Test
  fun `the group of each experiment is a user property at the start`() = runTest {
    val analytics = mockk<Analytics>(relaxUnitFun = true)
    store.assignIfUnset("a", Assignment.Test)
    store.assignIfUnset("b", Assignment.Control)
    store.assignIfUnset("c", Assignment.Excluded)

    ExperimentUserProperties(analytics, backgroundScope, store).onAppStart(mockk())
    testScheduler.runCurrent()

    verify { analytics.setUserProperty("a_group", "test") }
    verify { analytics.setUserProperty("b_group", "control") }
    verify(exactly = 2) { analytics.setUserProperty(any(), any()) }
  }
}
