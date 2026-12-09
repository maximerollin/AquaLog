package com.maximerollin.aqualog

import androidx.lifecycle.viewModelScope
import com.maximerollin.aqualog.shared.AquariumCreationAccess
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.BuiltInParameter
import com.maximerollin.aqualog.shared.MaintenanceActionType
import com.maximerollin.aqualog.shared.OnboardingPresets
import com.maximerollin.aqualog.shared.RapidSessionInput
import com.maximerollin.aqualog.shared.RoomAquariumRepository
import com.maximerollin.aqualog.shared.TaskDate
import com.maximerollin.aqualog.shared.TaskInput
import com.maximerollin.aqualog.shared.TaskRecurrence
import com.maximerollin.aqualog.shared.TimelineFilter
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.createAquaLogDatabase
import com.maximerollin.aqualog.shared.createJvmDatabaseBuilder
import java.nio.file.Files
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A test done on Saturday and written down on Monday: the Session is dated by picking the day, never in the future. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionBackdatingTest {
    // Tuesday 8 December 2026, 18:00 UTC.
    private val now = LocalDate.of(2026, 12, 8).atTime(18, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val saturday = LocalDate.of(2026, 12, 5)

    @BeforeTest
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun resetMain() = Dispatchers.resetMain()

    @Test
    fun `picking a past day and time dates the Session then`() = runTest {
        fixture { viewModel, _, _ ->
            viewModel.openRapidSession()
            viewModel.setSessionDateTime(saturday, LocalTime.of(10, 30))

            assertEquals(epoch(saturday, 10, 30), viewModel.uiState.value.rapidSession!!.occurredAtEpochMillis)
        }
    }

    @Test
    fun `a time later today stops at now`() = runTest {
        fixture { viewModel, _, _ ->
            viewModel.openRapidSession()
            viewModel.setSessionDateTime(LocalDate.of(2026, 12, 8), LocalTime.of(21, 0))
            assertEquals(now, viewModel.uiState.value.rapidSession!!.occurredAtEpochMillis)

            viewModel.shiftSessionTimeByMinutes(15)
            assertEquals(now, viewModel.uiState.value.rapidSession!!.occurredAtEpochMillis)
        }
    }

    @Test
    fun `today is the last day offered`() = runTest {
        fixture { viewModel, _, _ ->
            assertEquals(LocalDate.of(2026, 12, 8), viewModel.latestSessionDate())
        }
    }

    @Test
    fun `an older Session saved later does not become the latest`() = runTest {
        fixture { viewModel, repository, aquariumId ->
            // Monday's test is already there.
            val monday = repository.saveRapidSession(
                RapidSessionInput(aquariumId, epoch(LocalDate.of(2026, 12, 7), 9, 0), "monday", observation = "Lundi"),
            )
            await { viewModel.uiState.value.latestSession?.session?.id == monday.session.id }

            viewModel.openRapidSession()
            await { viewModel.uiState.value.rapidSession?.context != null }
            val ph = viewModel.uiState.value.rapidSession!!.context!!.activeParameters.first { it.parameter == BuiltInParameter.PH }
            viewModel.setSessionDateTime(saturday, LocalTime.of(10, 30))
            viewModel.updateMeasurement(ph.id, "9,5")
            viewModel.saveRapidSession(confirmed = true)
            await { viewModel.uiState.value.rapidSession == null }

            val saved = repository.observeTimeline(TimelineFilter()).first()
            assertTrue(saved.any { it.session.occurredAtEpochMillis == epoch(saturday, 10, 30) })
            assertEquals(monday.session.id, viewModel.uiState.value.latestSession?.session?.id)
            // Advice speaks of the water as it is now, so none for Saturday's test.
            assertTrue(viewModel.uiState.value.pistesAfterSave.isEmpty())
        }
    }

    @Test
    fun `a water change dated Saturday ticks the Task due Friday, not the one due today`() = runTest {
        fixture { viewModel, repository, aquariumId ->
            val friday = repository.createTask(
                TaskInput(aquariumId, "Changement d'eau", TaskRecurrence.ONCE, TaskDate(2026, 12, 4), null, "UTC", MaintenanceActionType.WATER_CHANGE),
            ).occurrence
            val today = repository.createTask(
                TaskInput(aquariumId, "Changement d'eau", TaskRecurrence.ONCE, TaskDate(2026, 12, 8), null, "UTC", MaintenanceActionType.WATER_CHANGE),
            ).occurrence

            viewModel.openRapidSession()
            await { viewModel.uiState.value.rapidSession?.context != null }
            viewModel.setSessionDateTime(saturday, LocalTime.of(10, 30))
            viewModel.toggleMaintenanceAction(MaintenanceActionType.WATER_CHANGE)
            viewModel.saveRapidSession(confirmed = true)
            await { viewModel.uiState.value.rapidSession == null }
            await { repository.observePendingTaskOccurrences().first().none { it.id == friday.id } }

            val pending = repository.observePendingTaskOccurrences().first().map { it.id }
            assertTrue(today.id in pending)
            assertNull(pending.firstOrNull { it == friday.id })
        }
    }

    private fun epoch(date: LocalDate, hour: Int, minute: Int) = date.atTime(hour, minute).toInstant(ZoneOffset.UTC).toEpochMilli()

    private suspend fun fixture(block: suspend (HomeViewModel, RoomAquariumRepository, String) -> Unit) {
        val directory = Files.createTempDirectory("aqualog-backdating")
        val database = createAquaLogDatabase(createJvmDatabaseBuilder(directory.resolve("aqualog.db").toString()))
        val repository = RoomAquariumRepository(database, { UUID.randomUUID().toString() }, { now })
        val aquariumId = repository.createConfiguredAquarium(
            "Salon", 120.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
            OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED), AquariumCreationAccess.PRO,
        ).aquarium.id
        val viewModel = HomeViewModel(
            repository,
            currentTimeMillis = { now },
            currentTimeZoneId = { "UTC" },
            decimalSeparator = { ',' },
        )
        try {
            viewModel.uiState.first { it.setup != null && it.aquariums.isNotEmpty() }
            block(viewModel, repository, aquariumId)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            database.close()
        }
    }

    /** Real time: the view model's work runs on Room's own dispatchers. */
    private suspend fun await(condition: suspend () -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { while (!condition()) delay(10) }
    }
}
