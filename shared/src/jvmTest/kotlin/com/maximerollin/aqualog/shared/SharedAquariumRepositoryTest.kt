package com.maximerollin.aqualog.shared

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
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
    fun `who resolved an Occurrence comes from the server, and is cleared with a deleted account`() = runTest {
        val f = Fixture()
        val setup = f.aquarium()
        val resolved = remoteSession(setup, author = "owner-account").let { copy ->
            copy.copy(
                taskOccurrences = copy.taskOccurrences.map {
                    it.copy(resolution = TaskResolution.COMPLETED, resolvedAtEpochMillis = 1_699_500_000_000L, resolvedBy = "member-account")
                },
            )
        }

        f.pull(resolved)
        val occurrence = f.repository.observeResolvedTaskOccurrences().first().single()
        assertEquals("member-account", occurrence.resolvedBy)
        assertEquals("owner-account", occurrence.createdBy)

        f.pull(resolved.copy(taskOccurrences = resolved.taskOccurrences.map { it.copy(resolvedBy = null) }), sameVersion = true)
        assertNull(f.repository.observeResolvedTaskOccurrences().first().single().resolvedBy)
        f.database.close()
    }

    @Test
    fun `a row changed here is this account's until the server accepts it`() = runTest {
        val f = Fixture()
        val setup = f.aquarium()
        f.pull(remoteSession(setup, author = "owner-account"))
        assertEquals(emptySet(), f.repository.observeChangedHereIds().first())

        val pending = f.repository.observePendingTaskOccurrences().first().single()
        val result = f.repository.resolveTaskOccurrence(
            TaskResolutionInput(pending.id, TaskResolution.COMPLETED, 1_700_000_000_000L),
        )

        assertNull(result.resolved.resolvedBy)
        val next = requireNotNull(result.nextOccurrence)
        assertNull(next.createdBy)
        assertEquals(setOf(pending.id, next.id), f.repository.observeChangedHereIds().first())
        f.acknowledgeAll()
        assertEquals(emptySet(), f.repository.observeChangedHereIds().first())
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

    private val lentAquarium = Aquarium("lent", "Salon de Max", 120.0, VolumeUnit.LITERS, 1_600_000_000_000L, isMember = true)
    private val lentParticipants = listOf(
        AquariumParticipant("lent", "max", isOwner = true, "Max"),
        AquariumParticipant("lent", "lea", isOwner = false, "Léa"),
    )

    /** A pull holding every row of [copy] at version 1, as the account « lea » receives it. */
    private fun snapshotOf(copy: InitialAccountCopy, participants: List<AquariumParticipant> = emptyList()) = RemoteSyncSnapshot(
        copy,
        versions = (
            copy.aquariums.map { SyncEntityType.AQUARIUM to it.id } +
                copy.parameterDefinitions.map { SyncEntityType.PARAMETER_DEFINITION to it.id } +
                copy.sessions.map { SyncEntityType.SESSION to it.id } +
                copy.tasks.map { SyncEntityType.TASK to it.id } +
                copy.taskOccurrences.map { SyncEntityType.TASK_OCCURRENCE to it.id }
            ).map { (type, id) -> RemoteEntityVersion(type, id, 1, 1, null) },
        participants = participants,
    )

    /** Max's Aquarium with a Session and a Task, next to whatever this device holds. */
    private fun lentCopy() = InitialAccountCopy(
        aquariums = listOf(lentAquarium),
        parameterDefinitions = listOf(
            ParameterDefinition("lent-ph", "lent", BuiltInParameter.PH, true, 0, "pH", 1, 6.0, 8.0),
        ),
        sessions = listOf(Session("lent-session", "lent", 1_690_000_000_000L, 1_690_000_000_000L, "max")),
        measurements = emptyList(),
        maintenanceActions = emptyList(),
        events = emptyList(),
        tasks = listOf(AquariumTask("lent-task", "lent", "Filtre", TaskRecurrence.WEEKLY, 14)),
        taskOccurrences = listOf(
            TaskOccurrence("lent-occurrence", "lent-task", "lent", "Filtre", TaskDate(2026, 12, 14), 600, "Europe/Paris", null, null),
        ),
    )

    private suspend fun Fixture.joinLent() {
        repository.commitRemoteSnapshot(snapshotOf(lentCopy(), lentParticipants), emptyList())
    }

    private fun lentSession(key: String) =
        RapidSessionInput("lent", 1_695_000_000_000L, key, mapOf("lent-ph" to "7.1"), observation = "Eau claire")

    @Test
    fun `a shared Aquarium says whose it is and who shares it`() = runTest {
        val f = Fixture()
        val own = f.aquarium().aquarium

        f.joinLent()

        assertTrue(f.stored("lent").isMember)
        assertFalse(f.stored(own.id).isMember)
        assertEquals(mapOf("lent" to lentParticipants), f.repository.observeParticipants().first())
        // A Member may rename it, and stays a Member; archiving is the owner's.
        f.repository.updateAquarium(f.stored("lent").copy(name = "Salon", isMember = false))
        assertTrue(f.stored("lent").isMember)
        assertTrue(runCatching { f.repository.archiveAquarium("lent") }.isFailure)
        f.database.close()
    }

    @Test
    fun `an Aquarium waits for recovery as long as the server says so, whatever is edited here`() = runTest {
        val f = Fixture()
        f.aquarium()
        val waiting = lentCopy().let { it.copy(aquariums = listOf(lentAquarium.copy(awaitingRecovery = true))) }
        f.repository.commitRemoteSnapshot(snapshotOf(waiting, lentParticipants.drop(1)), emptyList())

        assertTrue(f.stored("lent").awaitingRecovery)
        // A Member keeps using it meanwhile; a local edit does not end the wait.
        f.repository.updateAquarium(f.stored("lent").copy(name = "Salon", awaitingRecovery = false))
        assertTrue(f.stored("lent").awaitingRecovery)

        // Recovered by someone: the next pull says so, even without a new version.
        f.repository.commitRemoteSnapshot(snapshotOf(lentCopy(), lentParticipants), emptyList())
        assertFalse(f.stored("lent").awaitingRecovery)
        f.database.close()
    }

    @Test
    fun `an Aquarium missing from a pull leaves with its pending work, and comes back whole when joined again`() = runTest {
        val f = Fixture()
        val own = f.aquarium().aquarium
        f.joinLent()
        f.repository.selectAquarium("lent")
        f.repository.saveRapidSession(lentSession("offline"))
        f.repository.updateAquarium(f.stored(own.id).copy(name = "Bureau"))

        // Removed by the owner: the pull no longer has it, and the account owns nothing on the server yet.
        f.repository.commitRemoteSnapshot(snapshotOf(copyOf()), emptyList())

        assertNull(f.repository.loadSetup("lent"))
        assertEquals(listOf(own.id), f.repository.pendingSyncBatch().operations.map(SyncOperation::entityId))
        assertEquals(own.id, f.repository.observeCurrentAquarium().first()?.id)
        assertEquals(emptyList(), f.repository.observePendingTaskOccurrences().first())
        assertEquals(emptyMap(), f.repository.observeParticipants().first())
        assertEquals(0, f.repository.sessionCount("lent"))

        // The rows still have the version this device already knew.
        f.joinLent()
        assertEquals("Salon de Max", f.stored("lent").name)
        assertEquals(1, f.repository.sessionCount("lent"))
        assertEquals("lent-occurrence", f.repository.observePendingTaskOccurrences().first().single().id)
        f.database.close()
    }

    @Test
    fun `an own Aquarium missing from a pull stays`() = runTest {
        val f = Fixture()
        val own = f.aquarium().aquarium

        f.repository.commitRemoteSnapshot(snapshotOf(lentCopy()), emptyList())
        f.repository.forgetSharedAquarium(own.id)

        assertEquals(own.name, f.stored(own.id).name)
        f.repository.forgetSharedAquarium("lent")
        assertNull(f.repository.loadSetup("lent"))
        f.database.close()
    }

    @Test
    fun `signing out keeps own Aquariums and gives back the shared one`() = runTest {
        val f = Fixture()
        val own = f.aquarium().aquarium
        f.joinLent()

        f.repository.detachAccountKeepingLocalCopy()

        assertEquals(listOf(own.id), f.repository.observeAquariums(includeArchived = true).first().map(Aquarium::id))
        assertEquals(emptyMap(), f.repository.observeParticipants().first())
        f.database.close()
    }

    @Test
    fun `signing in again sends own Aquariums only`() = runTest {
        val f = Fixture()
        val own = f.aquarium().aquarium
        f.joinLent()

        val copy = f.repository.initialAccountCopy()
        assertEquals(listOf(own.id), copy.aquariums.map(Aquarium::id))
        assertEquals(setOf(own.id), copy.parameterDefinitions.map(ParameterDefinition::aquariumId).toSet())
        assertEquals(emptyList(), copy.sessions)
        f.repository.beginAccountMigration("lea")
        f.repository.completeAccountMigration("lea")
        assertEquals(emptyList(), f.repository.pendingSyncBatch().operations)
        f.database.close()
    }

    /** The server once « lea » was removed from « lent »: it refuses what touches it and no longer sends it. */
    private class RemovedMemberBackend(private val refused: (SyncOperation) -> Boolean) : SyncBackend {
        val accepted = mutableListOf<String>()
        var pulls = 0
        override suspend fun push(session: SyncSession, batch: PendingSyncBatch) = batch.operations.forEach {
            if (refused(it)) throw SyncRefusedException(it, "HTTP 403")
            accepted += it.entityId
        }
        override suspend fun pull(session: SyncSession): InitialAccountCopy {
            pulls++
            return InitialAccountCopy(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    private object LeaSession : SyncSessionProvider {
        override suspend fun currentSession() = SyncSession("lea", "token")
    }

    @Test
    fun `a Member removed while offline loses the pending work on that Aquarium and keeps synchronizing`() = runTest {
        val f = Fixture()
        val own = f.aquarium().aquarium
        f.joinLent()
        // One edit, one deletion whose row is already gone here, then work on an own Aquarium behind them.
        f.repository.saveRapidSession(lentSession("offline"))
        f.repository.deleteSession("lent-session")
        f.repository.updateAquarium(f.stored(own.id).copy(name = "Bureau"))
        val backend = RemovedMemberBackend { it.entityId != own.id }

        val result = SyncCoordinator(f.repository, backend, LeaSession).runOnce()

        assertIs<SyncRunResult.Synchronized>(result)
        assertEquals(emptyList(), f.repository.pendingSyncBatch().operations)
        assertEquals(own.id, backend.accepted.last())
        assertNull(f.repository.loadSetup("lent"))
        f.database.close()
    }

    @Test
    fun `an own change the server refuses is kept and retried later`() = runTest {
        val f = Fixture()
        val own = f.aquarium().aquarium
        f.repository.updateAquarium(own.copy(name = "Bureau"))
        val backend = RemovedMemberBackend { true }

        val result = SyncCoordinator(f.repository, backend, LeaSession).runOnce()

        assertIs<SyncRunResult.Retry>(result)
        assertEquals(1, backend.pulls)
        assertEquals("Bureau", f.repository.pendingSyncBatch().aquariums.single().name)
        assertEquals(SyncFailureCategory.SERVER, f.repository.observeSyncState().first().failure?.category)
        f.database.close()
    }
}
