package com.maximerollin.aqualog.shared

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A shared Aquarium's server fields in the local copy: the owner's Pro coverage and each row's author. */
class SharedAquariumRepositoryTest {
    private class Fixture {
        val database = createAquaLogDatabase(
            createJvmDatabaseBuilder(Files.createTempDirectory("aqualog-shared-aquarium").resolve("a.db").toString()),
        )
        private val ids = generateSequence(1) { it + 1 }.map { "id-$it" }.iterator()
        val repository = RoomAquariumRepository(database, ids::next, { 1_700_000_000_000L })
        private var version = 0L

        suspend fun aquarium(): AquariumSetup = repository.createConfiguredAquarium(
            "Salon", 120.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
            OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED), AquariumCreationAccess.FREE,
        ).also { acknowledgeAll() }

        suspend fun acknowledgeAll() =
            repository.acknowledgeSyncOperations(repository.pendingSyncBatch().operations.map(SyncOperation::id))

        /** A pull: every row at a new server version unless [sameVersion], as when only pro_covered changed. */
        suspend fun pull(copy: InitialAccountCopy, sameVersion: Boolean = false) {
            if (!sameVersion) version++
            fun versions(type: SyncEntityType, ids: List<String>) = ids.map { RemoteEntityVersion(type, it, version, version, null) }
            repository.commitRemoteSnapshot(
                RemoteSyncSnapshot(
                    copy,
                    versions(SyncEntityType.AQUARIUM, copy.aquariums.map(Aquarium::id)) +
                        versions(SyncEntityType.SESSION, copy.sessions.map(Session::id)) +
                        versions(SyncEntityType.MEASUREMENT, copy.measurements.map(Measurement::id)) +
                        versions(SyncEntityType.MAINTENANCE_ACTION, copy.maintenanceActions.map(MaintenanceAction::id)) +
                        versions(SyncEntityType.EVENT, copy.events.map(SessionEvent::id)) +
                        versions(SyncEntityType.TASK, copy.tasks.map(AquariumTask::id)) +
                        versions(SyncEntityType.TASK_OCCURRENCE, copy.taskOccurrences.map(TaskOccurrence::id)),
                ),
                emptyList(),
            )
        }

        suspend fun stored(aquariumId: String) = requireNotNull(repository.loadSetup(aquariumId)).aquarium
    }

    private fun AquariumSetup.active() = parameters.filter(ParameterDefinition::isActive)

    private fun copyOf(vararg aquariums: Aquarium) = InitialAccountCopy(
        aquariums = aquariums.toList(),
        parameterDefinitions = emptyList(),
        sessions = emptyList(),
        measurements = emptyList(),
        maintenanceActions = emptyList(),
        events = emptyList(),
    )

    private fun remoteSession(setup: AquariumSetup, author: String?): InitialAccountCopy {
        val aquariumId = setup.aquarium.id
        val session = Session("remote-session", aquariumId, 1_699_000_000_000L, 1_699_000_000_000L, author)
        return InitialAccountCopy(
            aquariums = listOf(setup.aquarium),
            parameterDefinitions = emptyList(),
            sessions = listOf(session),
            measurements = listOf(Measurement("remote-measure", session.id, setup.active().first().id, 7.2, author)),
            maintenanceActions = listOf(
                MaintenanceAction("remote-action", session.id, MaintenanceActionType.WATER_CHANGE, 20.0, "%", null, author),
            ),
            events = listOf(SessionEvent("remote-event", session.id, EventType.OBSERVATION, "Eau claire", author)),
            tasks = listOf(AquariumTask("remote-task", aquariumId, "Filtre", TaskRecurrence.WEEKLY, 14, createdBy = author)),
            taskOccurrences = listOf(
                TaskOccurrence(
                    "remote-occurrence", "remote-task", aquariumId, "Filtre", TaskDate(2026, 12, 14), 600,
                    "Europe/Paris", null, null, createdBy = author,
                ),
            ),
        )
    }

    @Test
    fun `a pulled Aquarium keeps the owner's Pro coverage and each row its author`() = runTest {
        val f = Fixture()
        val setup = f.aquarium()

        f.pull(remoteSession(setup.copy(aquarium = setup.aquarium.copy(proCovered = true)), author = "owner-account"))

        assertTrue(f.stored(setup.aquarium.id).proCovered)
        val session = requireNotNull(f.repository.observeSession("remote-session").first())
        assertEquals("owner-account", session.session.createdBy)
        assertEquals("owner-account", session.measurements.single().createdBy)
        assertEquals("owner-account", session.maintenanceActions.single().createdBy)
        assertEquals("owner-account", session.events.single().createdBy)
        assertEquals("owner-account", f.repository.observePendingTaskOccurrences().first().single().createdBy)
        f.database.close()
    }

    @Test
    fun `coverage follows each pull even without a new row version or with a pending local edit`() = runTest {
        val f = Fixture()
        val aquarium = f.aquarium().aquarium

        f.pull(copyOf(aquarium.copy(proCovered = true)))
        assertTrue(f.stored(aquarium.id).proCovered)

        // The owner's Pro expired: the row is unchanged, only the computed field flips.
        f.pull(copyOf(aquarium.copy(proCovered = false)), sameVersion = true)
        assertFalse(f.stored(aquarium.id).proCovered)

        f.repository.updateAquarium(f.stored(aquarium.id).copy(name = "Renamed"))
        f.pull(copyOf(aquarium.copy(proCovered = true)))
        assertEquals("Renamed", f.stored(aquarium.id).name)
        assertTrue(f.stored(aquarium.id).proCovered)
        f.database.close()
    }

    @Test
    fun `authors set or cleared on the server without a new version reach the local copy`() = runTest {
        val f = Fixture()
        val setup = f.aquarium()
        f.pull(remoteSession(setup, author = null))
        suspend fun authors() = requireNotNull(f.repository.observeSession("remote-session").first()).let { recorded ->
            listOf(recorded.session.createdBy, recorded.measurements.single().createdBy, recorded.events.single().createdBy) +
                f.repository.observePendingTaskOccurrences().first().single().createdBy
        }
        assertEquals(listOf(null, null, null, null), authors())

        // The server backfills existing rows with their owner.
        f.pull(remoteSession(setup, author = "owner-account"), sameVersion = true)
        assertEquals(List(4) { "owner-account" }, authors())

        // The author deleted their account: « former participant ».
        f.pull(remoteSession(setup, author = null), sameVersion = true)
        assertEquals(listOf(null, null, null, null), authors())
        f.database.close()
    }

    @Test
    fun `local edits never wipe the server's coverage or authors`() = runTest {
        val f = Fixture()
        val setup = f.aquarium()
        f.pull(remoteSession(setup.copy(aquarium = setup.aquarium.copy(proCovered = true)), author = "owner-account"))

        // A stale Aquarium without coverage, as a screen could hold it.
        f.repository.updateAquarium(setup.aquarium.copy(name = "Renamed", proCovered = false))
        assertTrue(f.stored(setup.aquarium.id).proCovered)
        f.repository.archiveAquarium(setup.aquarium.id)
        f.repository.unarchiveAquarium(setup.aquarium.id, AquariumCreationAccess.PRO)
        assertTrue(f.stored(setup.aquarium.id).proCovered)

        val second = setup.active()[1]
        val edited = f.repository.updateSession(
            SessionEditInput(
                sessionId = "remote-session",
                aquariumId = setup.aquarium.id,
                occurredAtEpochMillis = 1_699_000_100_000L,
                measurementInputs = mapOf(setup.active().first().id to "7.4", second.id to "3"),
                maintenanceActions = listOf(MaintenanceActionInput(MaintenanceActionType.WATER_CHANGE, "30", "%")),
                observation = "Eau trouble",
            ),
        )
        assertEquals("owner-account", edited.session.createdBy)
        assertEquals("owner-account", edited.measurements.single { it.id == "remote-measure" }.createdBy)
        // Added here: the server names its author once pushed.
        assertNull(edited.measurements.single { it.parameterDefinitionId == second.id }.createdBy)
        assertEquals("owner-account", edited.maintenanceActions.single().createdBy)
        assertEquals("owner-account", edited.events.single().createdBy)

        val updated = f.repository.updateTask(
            TaskEditInput("remote-occurrence", "Filtre et pompe", TaskRecurrence.WEEKLY, TaskDate(2026, 12, 15), 600, "Europe/Paris"),
        )
        assertEquals("owner-account", updated.task.createdBy)
        assertEquals("owner-account", updated.occurrence.createdBy)
        val resolved = f.repository.resolveTaskOccurrence(
            TaskResolutionInput("remote-occurrence", TaskResolution.COMPLETED, 1_700_000_000_000L),
        )
        assertEquals("owner-account", resolved.resolved.createdBy)
        assertNull(resolved.nextOccurrence?.createdBy)
        f.database.close()
    }

    @Test
    fun `a row created here has no author until its server copy comes back`() = runTest {
        val f = Fixture()
        val setup = f.aquarium()
        val recorded = f.repository.saveRapidSession(
            RapidSessionInput(
                aquariumId = setup.aquarium.id,
                occurredAtEpochMillis = 1_699_000_000_000L,
                idempotencyKey = "save-1",
                measurementInputs = mapOf(setup.active().first().id to "7.0"),
            ),
        )
        assertNull(recorded.session.createdBy)
        assertNull(recorded.measurements.single().createdBy)
        f.acknowledgeAll()

        f.pull(
            InitialAccountCopy(
                aquariums = listOf(setup.aquarium),
                parameterDefinitions = emptyList(),
                sessions = listOf(recorded.session.copy(createdBy = "member-account")),
                measurements = recorded.measurements.map { it.copy(createdBy = "member-account") },
                maintenanceActions = emptyList(),
                events = emptyList(),
            ),
        )

        val synced = requireNotNull(f.repository.observeSession(recorded.session.id).first())
        assertEquals("member-account", synced.session.createdBy)
        assertEquals("member-account", synced.measurements.single().createdBy)
        f.database.close()
    }

    @Test
    fun `a copy detached from its account loses the coverage it learned from the server`() = runTest {
        val f = Fixture()
        val aquarium = f.aquarium().aquarium
        f.pull(copyOf(aquarium.copy(proCovered = true)))

        f.repository.detachAccountKeepingLocalCopy()

        assertFalse(f.stored(aquarium.id).proCovered)
        f.database.close()
    }
}
