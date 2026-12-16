package com.maximerollin.aqualog.shared

import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SyncRecoveryTest {
    @Test
    fun `pull failure without pending writes persists across restart`() = runTest {
        val path = Files.createTempDirectory("aqualog-sync-pull-recovery")
            .resolve("aqualog.db")
            .toAbsolutePath()
            .toString()
        var now = 5_000L
        val first = fixture(path) { now }
        val coordinator = SyncCoordinator(
            first.repository,
            PullFailingBackend(),
            FixedSessionProvider(),
            currentTimeMillis = { now },
        )

        assertEquals(SyncRunResult.Retry(1_000L), coordinator.runOnce())
        assertEquals(SyncStatus.FAILED, first.repository.observeSyncState().first().status)
        first.database.close()

        now = 5_500L
        val reopened = fixture(path) { now }
        assertEquals(SyncStatus.FAILED, reopened.repository.observeSyncState().first().status)
        assertEquals(6_000L, reopened.repository.nextRetryAtEpochMillis())
        reopened.database.close()
    }

    @Test
    fun `network retry schedule survives restart while local data stays available`() = runTest {
        val path = Files.createTempDirectory("aqualog-sync-recovery")
            .resolve("aqualog.db")
            .toAbsolutePath()
            .toString()
        var now = 10_000L
        val first = fixture(path) { now }
        val aquarium = first.repository.createAquarium("Offline Aquarium", 120.0, VolumeUnit.LITERS)
        val backend = FailingNetworkBackend()
        val session = FixedSessionProvider()

        assertEquals(
            SyncRunResult.Retry(afterMillis = 1_000L),
            SyncCoordinator(first.repository, backend, session, currentTimeMillis = { now }).runOnce(),
        )
        val failed = first.repository.observeSyncState().first()
        assertEquals(SyncStatus.FAILED, failed.status)
        assertEquals(SyncFailureCategory.NETWORK, failed.failure?.category)
        assertEquals(11_000L, failed.nextRetryAtEpochMillis)
        assertEquals(aquarium, first.repository.observeCurrentAquarium().first())
        first.database.close()

        now = 10_500L
        val reopened = fixture(path) { now }
        val coordinator = SyncCoordinator(reopened.repository, backend, session, currentTimeMillis = { now })
        assertEquals(SyncRunResult.Retry(afterMillis = 500L), coordinator.runOnce())
        assertEquals(1, backend.attempts)
        assertEquals(aquarium, reopened.repository.observeCurrentAquarium().first())

        now = 11_000L
        assertEquals(SyncRunResult.Retry(afterMillis = 2_000L), coordinator.runOnce())
        assertEquals(2, backend.attempts)
        assertEquals(13_000L, reopened.repository.observeSyncState().first().nextRetryAtEpochMillis)
        reopened.database.close()
    }

    @Test
    fun `manual retry clears the persisted failure and can synchronize immediately`() = runTest {
        var now = 20_000L
        val path = Files.createTempDirectory("aqualog-sync-manual-retry")
            .resolve("aqualog.db")
            .toAbsolutePath()
            .toString()
        val local = fixture(path) { now }
        local.repository.createAquarium("Retry Aquarium", 80.0, VolumeUnit.LITERS)
        val backend = FailingNetworkBackend()
        val coordinator = SyncCoordinator(
            local.repository,
            backend,
            FixedSessionProvider(),
            currentTimeMillis = { now },
        )
        assertIs<SyncRunResult.Retry>(coordinator.runOnce())

        backend.shouldFail = false
        local.repository.retrySyncNow()

        assertEquals(SyncStatus.PENDING, local.repository.observeSyncState().first().status)
        assertIs<SyncRunResult.Synchronized>(coordinator.runOnce())
        assertEquals(SyncStatus.SYNCED, local.repository.observeSyncState().first().status)
        local.database.close()
    }

    @Test
    fun `server acceptance order wins across devices regardless of client clocks`() = runTest {
        var firstClock = 100L
        var secondClock = 100L
        val first = fixture(
            Files.createTempDirectory("aqualog-sync-lww-first").resolve("aqualog.db").toString(),
        ) { firstClock }
        val second = fixture(
            Files.createTempDirectory("aqualog-sync-lww-second").resolve("aqualog.db").toString(),
        ) { secondClock }
        val aquarium = first.repository.createAquarium("Original", 80.0, VolumeUnit.LITERS)
        val backend = VersionedAquariumBackend()
        val firstCoordinator = SyncCoordinator(
            first.repository,
            backend,
            FixedSessionProvider(),
            currentTimeMillis = { firstClock },
        )
        val secondCoordinator = SyncCoordinator(
            second.repository,
            backend,
            FixedSessionProvider(),
            currentTimeMillis = { secondClock },
        )
        assertIs<SyncRunResult.Synchronized>(firstCoordinator.runOnce())
        assertIs<SyncRunResult.Synchronized>(secondCoordinator.runOnce())

        firstClock = 9_999_999_999_999L
        first.repository.updateAquarium(aquarium.copy(name = "Future clock accepted first"))
        second.repository.updateAquarium(aquarium.copy(name = "Normal clock accepted second"))
        assertEquals(1L, first.repository.pendingSyncBatch().operations.single().baseServerVersion)
        assertEquals(1L, second.repository.pendingSyncBatch().operations.single().baseServerVersion)

        assertIs<SyncRunResult.Synchronized>(firstCoordinator.runOnce())
        assertIs<SyncRunResult.Synchronized>(secondCoordinator.runOnce())
        assertIs<SyncRunResult.Synchronized>(firstCoordinator.runOnce())

        assertEquals("Normal clock accepted second", first.repository.observeCurrentAquarium().first()?.name)
        assertEquals("Normal clock accepted second", second.repository.observeCurrentAquarium().first()?.name)
        first.database.close()
        second.database.close()
    }

    @Test
    fun `an offline edit carries the last downloaded server version as its conflict base`() = runTest {
        var now = 100L
        val local = fixture(
            Files.createTempDirectory("aqualog-sync-base-version").resolve("aqualog.db").toString(),
        ) { now }
        val aquarium = local.repository.createAquarium("Original", 80.0, VolumeUnit.LITERS)
        val backend = VersionedAquariumBackend()
        val coordinator = SyncCoordinator(
            local.repository,
            backend,
            FixedSessionProvider(),
            currentTimeMillis = { now },
        )
        assertIs<SyncRunResult.Synchronized>(coordinator.runOnce())

        now = 200L
        local.repository.updateAquarium(aquarium.copy(name = "Offline edit"))

        assertEquals(1L, local.repository.pendingSyncBatch().operations.single().baseServerVersion)
        local.database.close()
    }

    @Test
    fun `a newer server tombstone wins over an older concurrent local edit`() = runTest {
        var now = 100L
        val local = fixture(
            Files.createTempDirectory("aqualog-sync-delete-conflict").resolve("aqualog.db").toString(),
        ) { now }
        val aquarium = local.repository.createAquarium("Original", 80.0, VolumeUnit.LITERS)
        val backend = VersionedAquariumBackend()
        val coordinator = SyncCoordinator(
            local.repository,
            backend,
            FixedSessionProvider(),
            currentTimeMillis = { now },
        )
        assertIs<SyncRunResult.Synchronized>(coordinator.runOnce())

        now = 9_999_999_999_999L
        local.repository.updateAquarium(aquarium.copy(name = "Older offline edit"))
        assertIs<SyncRunResult.Synchronized>(coordinator.runOnce())
        backend.forceServerDeletion(aquarium.id)

        assertIs<SyncRunResult.Synchronized>(coordinator.runOnce())
        assertEquals(null, local.repository.observeCurrentAquarium().first())
        assertEquals(SyncStatus.SYNCED, local.repository.observeSyncState().first().status)
        local.database.close()
    }

    @Test
    fun `a remote inhabitant is added locally and its tombstone deletes it`() = runTest {
        val local = fixture(Files.createTempDirectory("aqualog-sync-inhabitant").resolve("aqualog.db").toString()) { 100L }
        val aquarium = local.repository.createAquarium("Salon", 80.0, VolumeUnit.LITERS)
        val neons = Inhabitant("remote-neons", aquarium.id, "neon", null, DrawingFamily.TETRA, 6, 50L)
        fun copy(inhabitants: List<Inhabitant>) = InitialAccountCopy(
            listOf(aquarium), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), inhabitants,
        )

        local.repository.commitRemoteSnapshot(
            RemoteSyncSnapshot(
                copy(listOf(neons)),
                listOf(
                    RemoteEntityVersion(SyncEntityType.AQUARIUM, aquarium.id, 1L, 1L, null),
                    RemoteEntityVersion(SyncEntityType.INHABITANT, neons.id, 1L, 1L, null),
                ),
            ),
            local.repository.pendingSyncBatch().operations.map(SyncOperation::id),
        )
        assertEquals(listOf(neons), local.repository.observeInhabitants(aquarium.id).first())

        local.repository.commitRemoteSnapshot(
            RemoteSyncSnapshot(
                copy(emptyList()),
                listOf(RemoteEntityVersion(SyncEntityType.INHABITANT, neons.id, 2L, 2L, 2L)),
            ),
            emptyList(),
        )
        assertEquals(emptyList(), local.repository.observeInhabitantHistory(aquarium.id).first())
        local.database.close()
    }

    @Test
    fun `a remote copy without versions adds its inhabitants`() = runTest {
        val local = fixture(Files.createTempDirectory("aqualog-sync-inhabitant-copy").resolve("aqualog.db").toString()) { 100L }
        val aquarium = local.repository.createAquarium("Salon", 80.0, VolumeUnit.LITERS)
        val shrimps = Inhabitant("remote-shrimps", aquarium.id, null, "Red cherry", DrawingFamily.SHRIMP, 3, 50L, 70L)

        local.repository.commitRemoteCopy(
            InitialAccountCopy(
                listOf(aquarium), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), listOf(shrimps),
            ),
            local.repository.pendingSyncBatch().operations.map(SyncOperation::id),
        )

        assertEquals(listOf(shrimps), local.repository.observeInhabitantHistory(aquarium.id).first())
        local.database.close()
    }

    @Test
    fun `an Aquarium tombstone deletes its inhabitants`() = runTest {
        val local = fixture(Files.createTempDirectory("aqualog-sync-inhabitant-aquarium").resolve("aqualog.db").toString()) { 100L }
        val aquarium = local.repository.createAquarium("Salon", 80.0, VolumeUnit.LITERS)
        val kept = local.repository.createAquarium("Cuisine", 40.0, VolumeUnit.LITERS, access = AquariumCreationAccess.PRO)
        local.repository.addInhabitant(aquarium.id, "neon", null, DrawingFamily.TETRA, 6)
        val other = local.repository.addInhabitant(kept.id, "neon", null, DrawingFamily.TETRA, 2)

        local.repository.commitRemoteSnapshot(
            RemoteSyncSnapshot(
                InitialAccountCopy(listOf(kept), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
                listOf(RemoteEntityVersion(SyncEntityType.AQUARIUM, aquarium.id, 5L, 5L, 5L)),
            ),
            local.repository.pendingSyncBatch().operations.map(SyncOperation::id),
        )

        assertEquals(listOf(other), local.repository.observeInhabitantHistory(null).first())
        local.database.close()
    }

    @Test
    fun `completing an account migration enqueues an upsert for every local inhabitant`() = runTest {
        val local = fixture(Files.createTempDirectory("aqualog-sync-inhabitant-migration").resolve("aqualog.db").toString()) { 100L }
        val aquarium = local.repository.createAquarium("Salon", 80.0, VolumeUnit.LITERS)
        val group = local.repository.addInhabitant(aquarium.id, "neon", null, DrawingFamily.TETRA, 10)
        local.repository.removeInhabitants(group.id, 3)
        local.repository.acknowledgeSyncOperations(local.repository.pendingSyncBatch().operations.map(SyncOperation::id))

        local.repository.beginAccountMigration("account-2", null)
        local.repository.completeAccountMigration("account-2")

        val batch = local.repository.pendingSyncBatch()
        assertEquals(
            local.repository.observeInhabitantHistory(null).first().map { it.id to SyncOperationKind.UPSERT }.toSet(),
            batch.operations.filter { it.entityType == SyncEntityType.INHABITANT }.map { it.entityId to it.kind }.toSet(),
        )
        assertEquals(2, batch.inhabitants.size)
        local.database.close()
    }

    private fun fixture(path: String, now: () -> Long): Fixture {
        val database = createAquaLogDatabase(createJvmDatabaseBuilder(path))
        val ids = generateSequence(1) { it + 1 }.map { "recovery-id-$it" }.iterator()
        return Fixture(database, RoomAquariumRepository(database, ids::next, now))
    }

    private data class Fixture(
        val database: AquaLogDatabase,
        val repository: RoomAquariumRepository,
    )

    private class FixedSessionProvider : SyncSessionProvider {
        override suspend fun currentSession() = SyncSession("account-1", "access-token")
    }

    private class FailingNetworkBackend : SyncBackend {
        var attempts = 0
        var shouldFail = true
        private var copy = InitialAccountCopy(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

        override suspend fun push(session: SyncSession, batch: PendingSyncBatch) {
            attempts++
            if (shouldFail) throw SyncNetworkException("Network is unreachable")
            copy = InitialAccountCopy(
                batch.aquariums,
                batch.parameterDefinitions,
                batch.sessions,
                batch.measurements,
                batch.maintenanceActions,
                batch.events,
            )
        }

        override suspend fun pull(session: SyncSession): InitialAccountCopy = copy
    }

    private class PullFailingBackend : SyncBackend {
        override suspend fun push(session: SyncSession, batch: PendingSyncBatch) = Unit

        override suspend fun pull(session: SyncSession): InitialAccountCopy {
            throw SyncNetworkException("Network is unreachable")
        }
    }

    private class VersionedAquariumBackend : SyncBackend {
        private var aquarium: Aquarium? = null
        private var serverUpdatedAtEpochMillis = 0L
        private var version = 0L
        private val acceptedOperations = mutableSetOf<String>()

        fun forceServerDeletion(entityId: String) {
            aquarium = null
            this.entityId = entityId
            serverUpdatedAtEpochMillis++
            deletedAtEpochMillis = serverUpdatedAtEpochMillis
            version++
        }

        override suspend fun push(session: SyncSession, batch: PendingSyncBatch) {
            batch.operations.forEach { operation ->
                if (!acceptedOperations.add(operation.operationKey)) return@forEach
                aquarium = batch.aquariums.firstOrNull { it.id == operation.entityId }
                entityId = operation.entityId
                serverUpdatedAtEpochMillis++
                deletedAtEpochMillis = serverUpdatedAtEpochMillis
                    .takeIf { operation.kind == SyncOperationKind.DELETE }
                version++
            }
        }

        override suspend fun pull(session: SyncSession): InitialAccountCopy = pullVersioned(session).copy

        override suspend fun pullVersioned(session: SyncSession) = RemoteSyncSnapshot(
            copy = InitialAccountCopy(
                aquariums = listOfNotNull(aquarium),
                parameterDefinitions = emptyList(),
                sessions = emptyList(),
                measurements = emptyList(),
                maintenanceActions = emptyList(),
                events = emptyList(),
            ),
            versions = entityId?.let { remoteEntityId ->
                listOf(
                    RemoteEntityVersion(
                        entityType = SyncEntityType.AQUARIUM,
                        entityId = remoteEntityId,
                        serverVersion = version,
                        serverUpdatedAtEpochMillis = serverUpdatedAtEpochMillis,
                        deletedAtEpochMillis = deletedAtEpochMillis,
                    ),
                )
            }.orEmpty(),
        )

        private var entityId: String? = null
        private var deletedAtEpochMillis: Long? = null
    }
}
