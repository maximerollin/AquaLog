package com.maximerollin.aqualog.shared

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** « Every N days », and Tasks whose next Occurrence counts from the day the last one was done. */
class TaskIntervalTest {
    @Test
    fun `every N days adds N days`() {
        assertEquals(TaskDate(2027, 3, 2), nextTaskDate(TaskDate(2027, 2, 27), TaskRecurrence.EVERY_N_DAYS, 27, intervalDays = 3))
    }

    @Test
    fun `an every N days Task needs an interval within 2 to 60 days and the others none`() = runTest {
        val fixture = taskFixture()
        val aquariumId = fixture.createAquarium().aquarium.id
        listOf(null, 1, 61).forEach { days ->
            assertFailsWith<IllegalArgumentException> { fixture.repository.createTask(task(aquariumId, TaskRecurrence.EVERY_N_DAYS, days)) }
        }
        assertFailsWith<IllegalArgumentException> { fixture.repository.createTask(task(aquariumId, TaskRecurrence.WEEKLY, 3)) }
        fixture.close()
    }

    @Test
    fun `counted from the done day, an every 3 days Task done late comes back 3 days after`() = runTest {
        val fixture = taskFixture()
        val aquariumId = fixture.createAquarium().aquarium.id
        val created = fixture.repository.createTask(task(aquariumId, TaskRecurrence.EVERY_N_DAYS, 3, TaskCountsFrom.DONE_DAY))

        // Due 1 December, done on the 5th.
        val next = fixture.repository.resolveTaskOccurrence(
            TaskResolutionInput(created.occurrence.id, TaskResolution.COMPLETED, at(2026, 12, 5)),
        ).nextOccurrence

        assertEquals(TaskDate(2026, 12, 8), next?.dueDate)
        fixture.close()
    }

    @Test
    fun `counted from the due date, a weekly Task done late keeps its day`() = runTest {
        val fixture = taskFixture()
        val aquariumId = fixture.createAquarium().aquarium.id
        val created = fixture.repository.createTask(task(aquariumId, TaskRecurrence.WEEKLY, null, TaskCountsFrom.DUE_DATE))

        val next = fixture.repository.resolveTaskOccurrence(
            TaskResolutionInput(created.occurrence.id, TaskResolution.COMPLETED, at(2026, 12, 5)),
        ).nextOccurrence

        assertEquals(TaskDate(2026, 12, 8), next?.dueDate)
        fixture.close()
    }

    @Test
    fun `counted from the done day, a weekly Task done late comes back a week after`() = runTest {
        val fixture = taskFixture()
        val aquariumId = fixture.createAquarium().aquarium.id
        val created = fixture.repository.createTask(task(aquariumId, TaskRecurrence.WEEKLY, null, TaskCountsFrom.DONE_DAY))

        val next = fixture.repository.resolveTaskOccurrence(
            TaskResolutionInput(created.occurrence.id, TaskResolution.COMPLETED, at(2026, 12, 5)),
        ).nextOccurrence

        assertEquals(TaskDate(2026, 12, 12), next?.dueDate)
        fixture.close()
    }

    @Test
    fun `counted from the done day, a monthly Task moves to the day it was done`() = runTest {
        val fixture = taskFixture()
        val aquariumId = fixture.createAquarium().aquarium.id
        val created = fixture.repository.createTask(task(aquariumId, TaskRecurrence.MONTHLY, null, TaskCountsFrom.DONE_DAY))

        val next = fixture.repository.resolveTaskOccurrence(
            TaskResolutionInput(created.occurrence.id, TaskResolution.COMPLETED, at(2026, 12, 5)),
        ).nextOccurrence

        assertEquals(TaskDate(2027, 1, 5), next?.dueDate)
        fixture.close()
    }

    @Test
    fun `a skipped Occurrence counts from its due date since nothing was done`() = runTest {
        val fixture = taskFixture()
        val aquariumId = fixture.createAquarium().aquarium.id
        val created = fixture.repository.createTask(task(aquariumId, TaskRecurrence.EVERY_N_DAYS, 3, TaskCountsFrom.DONE_DAY))

        val next = fixture.repository.resolveTaskOccurrence(
            TaskResolutionInput(created.occurrence.id, TaskResolution.IGNORED, at(2026, 12, 5)),
        ).nextOccurrence

        assertEquals(TaskDate(2026, 12, 4), next?.dueDate)
        fixture.close()
    }

    @Test
    fun `a linked action done on a past day counts from that day`() = runTest {
        val fixture = taskFixture()
        val aquariumId = fixture.createAquarium().aquarium.id
        fixture.repository.createTask(
            task(aquariumId, TaskRecurrence.EVERY_N_DAYS, 10, TaskCountsFrom.DONE_DAY, MaintenanceActionType.WATER_CHANGE),
        )

        val next = fixture.repository.completeLinkedTasks(
            aquariumId, setOf(MaintenanceActionType.WATER_CHANGE), doneOn = TaskDate(2026, 12, 3), resolvedAtEpochMillis = at(2026, 12, 8),
        ).single().nextOccurrence

        assertEquals(TaskDate(2026, 12, 13), next?.dueDate)
        fixture.close()
    }

    @Test
    fun `a Task keeps its interval and where it counts from`() = runTest {
        val fixture = taskFixture()
        val aquariumId = fixture.createAquarium().aquarium.id
        val created = fixture.repository.createTask(task(aquariumId, TaskRecurrence.EVERY_N_DAYS, 4, TaskCountsFrom.DONE_DAY))

        assertEquals(
            TaskRepeat(TaskRecurrence.EVERY_N_DAYS, 4, TaskCountsFrom.DONE_DAY),
            fixture.repository.observeTaskRepeats().first().getValue(created.task.id),
        )
        fixture.close()
    }

    private fun task(
        aquariumId: String,
        recurrence: TaskRecurrence,
        intervalDays: Int?,
        countsFrom: TaskCountsFrom = TaskCountsFrom.DUE_DATE,
        action: MaintenanceActionType? = null,
    ) = TaskInput(
        aquariumId = aquariumId,
        title = "Feed the fry",
        recurrence = recurrence,
        firstDueDate = TaskDate(2026, 12, 1),
        minuteOfDay = null,
        timeZoneId = "UTC",
        maintenanceActionType = action,
        intervalDays = intervalDays,
        countsFrom = countsFrom,
    )

    private fun at(year: Int, month: Int, day: Int) = LocalDate.of(year, month, day).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun taskFixture(): Fixture {
        val database = createAquaLogDatabase(
            createJvmDatabaseBuilder(Files.createTempDirectory("aqualog-task-intervals").resolve("aqualog.db").toString()),
        )
        val ids = generateSequence(1) { it + 1 }.map { "id-$it" }.iterator()
        return Fixture(database, RoomAquariumRepository(database, ids::next, { 1_700_000_000_000L }))
    }

    private class Fixture(private val database: AquaLogDatabase, val repository: RoomAquariumRepository) {
        suspend fun createAquarium() = repository.createConfiguredAquarium(
            name = "Nurserie",
            volume = 60.0,
            volumeUnit = VolumeUnit.LITERS,
            profile = AquariumProfile.ESTABLISHED,
            parameters = OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
        )

        fun close() = database.close()
    }
}
