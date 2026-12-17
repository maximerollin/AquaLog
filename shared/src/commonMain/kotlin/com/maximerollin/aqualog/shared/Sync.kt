package com.maximerollin.aqualog.shared

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SyncEntityType(val storageValue: String) {
    AQUARIUM("aquarium"),
    PARAMETER_DEFINITION("parameter_definition"),
    SESSION("session"),
    MEASUREMENT("measurement"),
    MAINTENANCE_ACTION("maintenance_action"),
    EVENT("event"),
    INHABITANT("inhabitant"),
    TASK("task"),
    TASK_OCCURRENCE("task_occurrence");

    companion object {
        fun fromStorageValue(value: String) = entries.first { it.storageValue == value }
    }
}

data class SyncOperation(
    val id: Long,
    val operationKey: String,
    val entityType: SyncEntityType,
    val entityId: String,
    val kind: SyncOperationKind,
    val attemptCount: Int,
    val nextAttemptAtEpochMillis: Long,
    val clientUpdatedAtEpochMillis: Long,
    val baseServerVersion: Long,
)

enum class SyncOperationKind(val storageValue: String) {
    UPSERT("upsert"),
    DELETE("delete");

    companion object {
        fun fromStorageValue(value: String) = entries.first { it.storageValue == value }
    }
}

enum class SyncStatus {
    SYNCED,
    PENDING,
    FAILED,
}

data class SyncState(
    val status: SyncStatus,
    val pendingOperationCount: Int,
    val failure: SyncFailure? = null,
    val nextRetryAtEpochMillis: Long? = null,
)

enum class SyncFailureCategory {
    NETWORK,
    CONFLICT,
    SERVER,
    UNKNOWN,
}

data class SyncFailure(
    val category: SyncFailureCategory,
    val technicalDetail: String?,
)

data class PendingSyncBatch(
    val operations: List<SyncOperation>,
    val aquariums: List<Aquarium>,
    val parameterDefinitions: List<ParameterDefinition>,
    val sessions: List<Session>,
    val measurements: List<Measurement>,
    val maintenanceActions: List<MaintenanceAction>,
    val events: List<SessionEvent>,
    val inhabitants: List<Inhabitant> = emptyList(),
    val tasks: List<AquariumTask> = emptyList(),
    val taskOccurrences: List<TaskOccurrence> = emptyList(),
)

data class RemoteEntityVersion(
    val entityType: SyncEntityType,
    val entityId: String,
    val serverVersion: Long,
    val serverUpdatedAtEpochMillis: Long,
    val deletedAtEpochMillis: Long?,
)

data class RemoteSyncSnapshot(
    val copy: InitialAccountCopy,
    val versions: List<RemoteEntityVersion>,
    /** Everyone in the account's Aquariums, the account included. */
    val participants: List<AquariumParticipant> = emptyList(),
)

interface SyncLocalDataSource {
    fun observeSyncState(): kotlinx.coroutines.flow.Flow<SyncState>
    suspend fun pendingSyncBatch(limit: Int = 100, eligibleAtEpochMillis: Long = Long.MAX_VALUE): PendingSyncBatch
    suspend fun nextRetryAtEpochMillis(): Long?
    suspend fun syncAttemptCount(): Int
    suspend fun syncGeneration(): Long
    suspend fun acknowledgeSyncOperations(operationIds: List<Long>)
    suspend fun recordSyncFailure(
        operationIds: List<Long>,
        failure: SyncFailure,
        nextRetryAtEpochMillis: Long,
        expectedGeneration: Long,
    ): Boolean
    suspend fun retrySyncNow()
    suspend fun commitRemoteCopy(copy: InitialAccountCopy, acknowledgedOperationIds: List<Long>)
    suspend fun commitRemoteSnapshot(snapshot: RemoteSyncSnapshot, acknowledgedOperationIds: List<Long>) {
        commitRemoteCopy(snapshot.copy, acknowledgedOperationIds)
    }
}

data class SyncSession(
    val accountId: String,
    val accessToken: String,
)

interface SyncSessionProvider {
    suspend fun currentSession(): SyncSession?
    /**
     * Null when the refresh token is rejected: the user must sign in again. Throws [SyncNetworkException] when the
     * refresh could not be completed (offline, server error): the stored tokens are still good and must be kept.
     */
    suspend fun refreshSession(expiredSession: SyncSession): SyncSession? = null
    suspend fun requireReauthentication() = Unit
}

interface SyncBackend {
    suspend fun push(session: SyncSession, batch: PendingSyncBatch)
    suspend fun pull(session: SyncSession): InitialAccountCopy
    suspend fun pullVersioned(session: SyncSession): RemoteSyncSnapshot = RemoteSyncSnapshot(
        copy = pull(session),
        versions = emptyList(),
    )
}

class SyncNetworkException(message: String? = null) : Exception(message)
class SyncConflictException(message: String? = null) : Exception(message)
class SyncServerException(message: String? = null, val httpStatus: Int? = null) : Exception(message)

/** The server will never accept [operation] from this account: it no longer takes part in that Aquarium. */
class SyncRefusedException(val operation: SyncOperation, message: String? = null) : Exception(message)

sealed interface SyncRunResult {
    data class Synchronized(val downloadedSessionCount: Int) : SyncRunResult
    data class Retry(val afterMillis: Long) : SyncRunResult
    data object SignedOut : SyncRunResult
}

class SyncRetryPolicy(
    private val baseDelayMillis: Long = 1_000L,
    private val maximumDelayMillis: Long = 60_000L,
) {
    fun delayMillis(attempt: Int): Long {
        val multiplier = 1L shl (attempt - 1).coerceIn(0, 20)
        return (baseDelayMillis * multiplier).coerceAtMost(maximumDelayMillis)
    }
}

class SyncCoordinator(
    private val localData: SyncLocalDataSource,
    private val backend: SyncBackend,
    private val sessionProvider: SyncSessionProvider,
    private val retryPolicy: SyncRetryPolicy = SyncRetryPolicy(),
    private val currentTimeMillis: (() -> Long)? = null,
    private val operationGate: AccountOperationGate? = null,
) {
    private val runMutex = Mutex()

    /**
     * One run at a time: the worker and a person sharing an Aquarium can ask together, and an older pull committed last
     * would take back an Aquarium just joined.
     */
    suspend fun runOnce(): SyncRunResult = runMutex.withLock { run() }

    private suspend fun run(): SyncRunResult {
        val lease = operationGate?.acquire()
        if (operationGate != null && lease == null) return SyncRunResult.SignedOut
        var session = when (val acquired = runGuarded(lease) { sessionProvider.currentSession() }) {
            is AccountLeaseResult.Completed -> acquired.value ?: return SyncRunResult.SignedOut
            AccountLeaseResult.Revoked -> return SyncRunResult.SignedOut
        }
        val generation = localData.syncGeneration()
        var refreshed = false
        var hasPulled = false
        var downloadedSessionCount = 0
        repeat(MAX_BATCHES_PER_RUN) {
            val now = currentTimeMillis?.invoke()
            if (now != null) {
                localData.nextRetryAtEpochMillis()?.takeIf { it > now }?.let { retryAt ->
                    return SyncRunResult.Retry(retryAt - now)
                }
            }
            val batch = localData.pendingSyncBatch(eligibleAtEpochMillis = now ?: Long.MAX_VALUE)
            if (batch.operations.isEmpty() && hasPulled) {
                return SyncRunResult.Synchronized(downloadedSessionCount)
            }
            try {
                var refusal: SyncRefusedException? = null
                if (batch.operations.isNotEmpty()) {
                    val pushed = runGuarded(lease) {
                        try {
                            backend.push(session, batch)
                        } catch (refused: SyncRefusedException) {
                            refusal = refused
                        }
                    }
                    if (pushed is AccountLeaseResult.Revoked) return SyncRunResult.SignedOut
                }
                val remoteSnapshot = when (val pulled = runGuarded(lease) { backend.pullVersioned(session) }) {
                    is AccountLeaseResult.Completed -> pulled.value
                    AccountLeaseResult.Revoked -> return SyncRunResult.SignedOut
                }
                if (
                    runGuarded(lease) {
                        localData.commitRemoteSnapshot(remoteSnapshot, batch.acknowledgedAfter(refusal))
                    } is AccountLeaseResult.Revoked
                ) {
                    return SyncRunResult.SignedOut
                }
                downloadedSessionCount = remoteSnapshot.copy.sessions.size
                hasPulled = true
                // The pull removed the Aquariums the account left, with their pending work. An operation refused for
                // any other reason is still there: it waits and is retried like a server failure.
                refusal?.let { refused ->
                    if (localData.pendingSyncBatch(limit = Int.MAX_VALUE).operations.any { it.id == refused.operation.id }) {
                        throw refused
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: CloudAuthenticationExpiredException) {
                if (refreshed) {
                    sessionProvider.requireReauthentication()
                    return SyncRunResult.SignedOut
                }
                val renewed = try {
                    sessionProvider.refreshSession(session)
                } catch (_: SyncNetworkException) {
                    return SyncRunResult.Retry(retryPolicy.delayMillis(1))
                }
                session = renewed ?: run {
                    sessionProvider.requireReauthentication()
                    return SyncRunResult.SignedOut
                }
                refreshed = true
            } catch (error: Exception) {
                val operationIds = batch.operations.map(SyncOperation::id)
                val attempt = maxOf(
                    batch.operations.maxOfOrNull(SyncOperation::attemptCount) ?: 0,
                    localData.syncAttemptCount(),
                ) + 1
                val delay = retryPolicy.delayMillis(attempt)
                val recorded = when (
                    val failure = runGuarded(lease) {
                        localData.recordSyncFailure(
                            operationIds = operationIds,
                            failure = error.toSyncFailure(),
                            nextRetryAtEpochMillis = (currentTimeMillis?.invoke() ?: 0L) + delay,
                            expectedGeneration = generation,
                        )
                    }
                ) {
                    is AccountLeaseResult.Completed -> failure.value
                    AccountLeaseResult.Revoked -> return SyncRunResult.SignedOut
                }
                return SyncRunResult.Retry(if (recorded) delay else 0L)
            }
        }
        return SyncRunResult.Retry(retryPolicy.delayMillis(1))
    }

    private suspend fun <T> runGuarded(
        lease: AccountOperationLease?,
        operation: suspend () -> T,
    ): AccountLeaseResult<T> = operationGate?.runIfCurrent(requireNotNull(lease), operation)
        ?: AccountLeaseResult.Completed(operation())

    private companion object {
        const val MAX_BATCHES_PER_RUN = 20
    }
}

interface SyncWorkScheduler {
    fun appendImmediate()
    fun replaceDeadline(deadlineEpochMillis: Long)
    fun cancelDeadline()
}

class ScheduledSyncExecution(
    private val coordinator: SyncCoordinator,
    private val scheduler: SyncWorkScheduler,
    private val currentTimeMillis: () -> Long,
) {
    suspend fun runOnce(): SyncRunResult = coordinator.runOnce().also { result ->
        when (result) {
            is SyncRunResult.Retry -> if (result.afterMillis > 0L) {
                scheduler.replaceDeadline(currentTimeMillis() + result.afterMillis)
            } else {
                scheduler.cancelDeadline()
                scheduler.appendImmediate()
            }
            SyncRunResult.SignedOut,
            is SyncRunResult.Synchronized,
            -> scheduler.cancelDeadline()
        }
    }

    fun requestImmediate() {
        scheduler.cancelDeadline()
        scheduler.appendImmediate()
    }
}

/**
 * After a refusal nothing is acknowledged (what did go through is recognised by its key when sent again), except a
 * refused deletion: the row is gone here and its Aquarium unknown, so nothing else would ever drop it.
 */
private fun PendingSyncBatch.acknowledgedAfter(refusal: SyncRefusedException?): List<Long> = when {
    refusal == null -> operations
    refusal.operation.kind == SyncOperationKind.DELETE -> operations.filter {
        it.entityType == refusal.operation.entityType && it.entityId == refusal.operation.entityId
    }
    else -> emptyList()
}.map(SyncOperation::id)

private fun Exception.toSyncFailure() = when (this) {
    is SyncNetworkException -> SyncFailure(SyncFailureCategory.NETWORK, message)
    is SyncConflictException -> SyncFailure(SyncFailureCategory.CONFLICT, message)
    is SyncServerException, is SyncRefusedException -> SyncFailure(SyncFailureCategory.SERVER, message)
    else -> SyncFailure(SyncFailureCategory.UNKNOWN, message)
}
