package com.maximerollin.aqualog.shared

import androidx.room3.ConstructedBy
import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Relation
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.room3.Transaction
import androidx.room3.Update
import androidx.room3.Upsert
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.room3.migration.Migration
import androidx.sqlite.execSQL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "aquariums")
data class AquariumEntity(
    @PrimaryKey val id: String,
    val name: String,
    val volume: Double,
    val volumeUnit: String,
    val createdAtEpochMillis: Long,
    @ColumnInfo(defaultValue = "'established'") val profile: String,
    @ColumnInfo(defaultValue = "0") val isArchived: Boolean = false,
    /** Server-computed (the owner is Pro); only a pull writes it, local edits keep it. */
    @ColumnInfo(defaultValue = "0") val proCovered: Boolean = false,
    /** Server-owned like [proCovered]: the account is a Member, the Aquarium is someone else's. */
    @ColumnInfo(defaultValue = "0") val isMember: Boolean = false,
    /** Server-owned like [proCovered]: the owner deleted their account, and a Member may recover the Aquarium. */
    @ColumnInfo(defaultValue = "0") val awaitingRecovery: Boolean = false,
)

/** Who shares each Aquarium, replaced by each pull. */
@Entity(tableName = "aquarium_participants", primaryKeys = ["aquariumId", "accountId"])
data class AquariumParticipantEntity(
    val aquariumId: String,
    val accountId: String,
    val isOwner: Boolean,
    val displayName: String?,
)

/**
 * Removes Aquariums with everything that belongs to them, pending work and known versions included: one joined again
 * later comes back whole. Deleted explicitly, as the tables do not all cascade.
 */
abstract class AquariumRemovalDao {
    @Query("DELETE FROM sync_operations WHERE entityId IN (" + ROWS_OF_AQUARIUMS + ")")
    protected abstract suspend fun deleteOperationsOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM sync_entity_versions WHERE entityId IN (" + ROWS_OF_AQUARIUMS + ")")
    protected abstract suspend fun deleteVersionsOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM measurements WHERE sessionId IN (SELECT id FROM sessions WHERE aquariumId IN (:aquariumIds))")
    protected abstract suspend fun deleteMeasurementsOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM maintenance_actions WHERE sessionId IN (SELECT id FROM sessions WHERE aquariumId IN (:aquariumIds))")
    protected abstract suspend fun deleteActionsOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM session_events WHERE sessionId IN (SELECT id FROM sessions WHERE aquariumId IN (:aquariumIds))")
    protected abstract suspend fun deleteEventsOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM sessions WHERE aquariumId IN (:aquariumIds)")
    protected abstract suspend fun deleteSessionsOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM task_occurrences WHERE aquariumId IN (:aquariumIds)")
    protected abstract suspend fun deleteTaskOccurrencesOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM tasks WHERE aquariumId IN (:aquariumIds)")
    protected abstract suspend fun deleteTasksOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM parameter_definitions WHERE aquariumId IN (:aquariumIds)")
    protected abstract suspend fun deleteParametersOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM inhabitants WHERE aquariumId IN (:aquariumIds)")
    protected abstract suspend fun deleteInhabitantsOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM assistant_dismissals WHERE aquariumId IN (:aquariumIds)")
    protected abstract suspend fun deleteDismissalsOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM aquarium_participants WHERE aquariumId IN (:aquariumIds)")
    protected abstract suspend fun deleteParticipantsOfAquariums(aquariumIds: List<String>)

    @Query("DELETE FROM aquariums WHERE id IN (:aquariumIds)")
    protected abstract suspend fun deleteAquariumRows(aquariumIds: List<String>)

    @Query("SELECT id FROM aquariums WHERE isMember = 1")
    protected abstract suspend fun memberAquariumIds(): List<String>

    @Transaction
    open suspend fun removeAquariums(aquariumIds: List<String>) {
        if (aquariumIds.isEmpty()) return
        deleteOperationsOfAquariums(aquariumIds)
        deleteVersionsOfAquariums(aquariumIds)
        deleteMeasurementsOfAquariums(aquariumIds)
        deleteActionsOfAquariums(aquariumIds)
        deleteEventsOfAquariums(aquariumIds)
        deleteSessionsOfAquariums(aquariumIds)
        deleteTaskOccurrencesOfAquariums(aquariumIds)
        deleteTasksOfAquariums(aquariumIds)
        deleteParametersOfAquariums(aquariumIds)
        deleteInhabitantsOfAquariums(aquariumIds)
        deleteDismissalsOfAquariums(aquariumIds)
        deleteParticipantsOfAquariums(aquariumIds)
        deleteAquariumRows(aquariumIds)
    }
}

private const val ROWS_OF_AQUARIUMS =
    "SELECT id FROM aquariums WHERE id IN (:aquariumIds) " +
        "UNION SELECT id FROM parameter_definitions WHERE aquariumId IN (:aquariumIds) " +
        "UNION SELECT id FROM sessions WHERE aquariumId IN (:aquariumIds) " +
        "UNION SELECT m.id FROM measurements m JOIN sessions s ON s.id = m.sessionId WHERE s.aquariumId IN (:aquariumIds) " +
        "UNION SELECT a.id FROM maintenance_actions a JOIN sessions s ON s.id = a.sessionId WHERE s.aquariumId IN (:aquariumIds) " +
        "UNION SELECT e.id FROM session_events e JOIN sessions s ON s.id = e.sessionId WHERE s.aquariumId IN (:aquariumIds) " +
        "UNION SELECT id FROM inhabitants WHERE aquariumId IN (:aquariumIds) " +
        "UNION SELECT id FROM tasks WHERE aquariumId IN (:aquariumIds) " +
        "UNION SELECT id FROM task_occurrences WHERE aquariumId IN (:aquariumIds)"

/** Like the other child tables, no foreign key: an Aquarium's rows are removed explicitly. */
@Entity(tableName = "inhabitants", indices = [Index(value = ["aquariumId"])])
data class InhabitantEntity(
    @PrimaryKey val id: String,
    val aquariumId: String,
    val speciesId: String?,
    val customName: String?,
    /** DrawingFamily enum name. */
    val family: String,
    val count: Int,
    val addedAtEpochMillis: Long,
    val removedAtEpochMillis: Long?,
)

@Entity(tableName = "selected_aquarium")
data class SelectedAquariumEntity(
    @PrimaryKey val singletonId: Int = 1,
    val aquariumId: String,
)

@Entity(tableName = "parameter_definitions")
data class ParameterDefinitionEntity(
    @PrimaryKey val id: String,
    val aquariumId: String,
    val parameter: String,
    val isActive: Boolean,
    val position: Int,
    val unit: String,
    val precision: Int,
    val indicativeMinimum: Double?,
    val indicativeMaximum: Double?,
    val analysisIntervalDays: Int? = null,
)

data class AquariumSetupEntity(
    @Embedded val aquarium: AquariumEntity,
    @Relation(
        parentColumns = ["id"],
        entityColumns = ["aquariumId"],
    )
    val parameters: List<ParameterDefinitionEntity>,
)

@Entity(
    tableName = "sessions",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["aquariumId", "occurredAtEpochMillis"]),
    ],
)
data class SessionEntity(
    @PrimaryKey val id: String,
    val aquariumId: String,
    val occurredAtEpochMillis: Long,
    val createdAtEpochMillis: Long,
    val idempotencyKey: String,
    /** Account that created the row, from the server copy; null for a row not synced yet. Same on the child tables. */
    val createdBy: String? = null,
)

@Entity(tableName = "measurements")
data class MeasurementEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val parameterDefinitionId: String,
    val value: Double,
    val createdBy: String? = null,
)

@Entity(tableName = "maintenance_actions")
data class MaintenanceActionEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val type: String,
    val quantity: Double?,
    val unit: String?,
    val product: String?,
    val createdBy: String? = null,
)

@Entity(tableName = "session_events")
data class SessionEventEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val type: String,
    val note: String,
    val createdBy: String? = null,
)

/** One Measurement with its Session date, as read for the latest values; not a table. */
data class ReadingRow(val parameterDefinitionId: String, val value: Double, val occurredAtEpochMillis: Long)

data class RecordedSessionEntity(
    @Embedded val session: SessionEntity,
    @Relation(parentColumns = ["id"], entityColumns = ["sessionId"])
    val measurements: List<MeasurementEntity>,
    @Relation(parentColumns = ["id"], entityColumns = ["sessionId"])
    val maintenanceActions: List<MaintenanceActionEntity>,
    @Relation(parentColumns = ["id"], entityColumns = ["sessionId"])
    val events: List<SessionEventEntity>,
)

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey val id: String,
    val aquariumId: String,
    val title: String,
    val recurrence: String,
    val monthlyAnchorDay: Int,
    val maintenanceActionType: String? = null,
    /** Days between two Occurrences of an « every N days » Task; null for the other recurrences. */
    val intervalDays: Int? = null,
    /** [TaskCountsFrom.storageValue]. */
    @ColumnInfo(defaultValue = "'due'") val countsFrom: String = TaskCountsFrom.DUE_DATE.storageValue,
    val createdBy: String? = null,
)

@Entity(
    tableName = "task_occurrences",
    indices = [
        Index(value = ["taskId", "dueYear", "dueMonth", "dueDay", "dueMinuteOfDay", "timeZoneId"], unique = true),
    ],
)
data class TaskOccurrenceEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val aquariumId: String,
    val title: String,
    val dueYear: Int,
    val dueMonth: Int,
    val dueDay: Int,
    val dueMinuteOfDay: Int,
    val timeZoneId: String,
    val resolution: String?,
    val resolvedAtEpochMillis: Long?,
    val maintenanceActionType: String? = null,
    val createdBy: String? = null,
    /** Server-owned like [createdBy]: who resolved it; cleared here when resolved here, until the server says. */
    val resolvedBy: String? = null,
)

/** Local-only: which Session last dismissed an assistant card of [kind] for an Aquarium. */
@Entity(tableName = "assistant_dismissals", primaryKeys = ["aquariumId", "kind"])
data class AssistantDismissalEntity(
    val aquariumId: String,
    val kind: String,
    val sessionId: String,
)

@Dao
abstract class AssistantDao {
    @Upsert
    protected abstract suspend fun upsert(dismissal: AssistantDismissalEntity)

    @Query("SELECT * FROM assistant_dismissals WHERE aquariumId = :aquariumId")
    protected abstract fun observeRows(aquariumId: String): Flow<List<AssistantDismissalEntity>>

    suspend fun dismiss(aquariumId: String, kind: String, sessionId: String) =
        upsert(AssistantDismissalEntity(aquariumId, kind, sessionId))

    fun observeDismissals(aquariumId: String): Flow<Map<String, String>> =
        observeRows(aquariumId).map { rows -> rows.associate { it.kind to it.sessionId } }
}

@Dao
abstract class InhabitantDao {
    @Query(
        "SELECT * FROM inhabitants WHERE aquariumId = :aquariumId AND removedAtEpochMillis IS NULL " +
            "ORDER BY addedAtEpochMillis, id",
    )
    abstract fun observePresent(aquariumId: String): Flow<List<InhabitantEntity>>

    @Query("SELECT * FROM inhabitants WHERE removedAtEpochMillis IS NULL ORDER BY addedAtEpochMillis, id")
    abstract fun observeAllPresent(): Flow<List<InhabitantEntity>>

    @Query(
        "SELECT * FROM inhabitants WHERE (:aquariumId IS NULL OR aquariumId = :aquariumId) " +
            "ORDER BY addedAtEpochMillis, id",
    )
    abstract fun observeHistory(aquariumId: String?): Flow<List<InhabitantEntity>>

    @Query("SELECT * FROM inhabitants WHERE id = :id")
    protected abstract suspend fun get(id: String): InhabitantEntity?

    @Insert
    protected abstract suspend fun insert(inhabitant: InhabitantEntity)

    @Insert
    abstract suspend fun insertSyncOperations(operations: List<SyncOperationEntity>)

    @Query("SELECT * FROM inhabitants")
    abstract suspend fun all(): List<InhabitantEntity>

    @Transaction
    open suspend fun add(inhabitant: InhabitantEntity, syncOperation: SyncOperationEntity) {
        insert(inhabitant)
        insertSyncOperations(listOf(syncOperation))
    }

    @Query("UPDATE inhabitants SET count = :count WHERE id = :id")
    protected abstract suspend fun setCount(id: String, count: Int)

    @Query("UPDATE inhabitants SET removedAtEpochMillis = :removedAt WHERE id = :id")
    protected abstract suspend fun markRemoved(id: String, removedAt: Long)

    /**
     * Removes [count] from a present group: the whole group is dated, a part is split into a new dated row.
     * [groupOperation] is enqueued for the group, [splitOperation] only when a split row is inserted.
     */
    // shortcut: concurrent removals of one group on two devices can leave a wrong present count (a full removal resurrected by the other device's split upsert) and inflate the Chronologie's add line, upgrade to a removal-event model if multi-device editing of one group becomes common.
    @Transaction
    open suspend fun remove(
        id: String,
        count: Int,
        removedAt: Long,
        splitId: String,
        groupOperation: SyncOperationEntity,
        splitOperation: SyncOperationEntity,
    ) {
        val row = requireNotNull(get(id)?.takeIf { it.removedAtEpochMillis == null }) { "Inhabitant is not present" }
        require(count in 1..row.count) { "Cannot remove $count of ${row.count}" }
        if (count == row.count) {
            markRemoved(id, removedAt)
            insertSyncOperations(listOf(groupOperation))
        } else {
            setCount(id, row.count - count)
            insert(row.copy(id = splitId, count = count, removedAtEpochMillis = removedAt))
            insertSyncOperations(listOf(groupOperation, splitOperation))
        }
    }
}

@Entity(tableName = "account_state")
data class AccountStateEntity(
    @PrimaryKey val singletonId: Int = 1,
    val accountId: String,
    val migrationStatus: String,
    val email: String? = null,
)

@Entity(tableName = "account_invitation")
data class AccountInvitationEntity(
    @PrimaryKey val singletonId: Int = 1,
    val wasOffered: Boolean,
)

@Entity(tableName = "account_deletion_state")
data class AccountDeletionStateEntity(
    @PrimaryKey val singletonId: Int = 1,
    val operationKey: String,
    val phase: String,
)

@Entity(tableName = "account_access_state")
data class AccountAccessStateEntity(
    @PrimaryKey val singletonId: Int = 1,
    val revoked: Boolean = true,
)

@Entity(tableName = "sync_operations")
data class SyncOperationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val operationKey: String = "",
    val entityType: String,
    val entityId: String,
    @ColumnInfo(defaultValue = "'upsert'") val kind: String = "upsert",
    val attemptCount: Int = 0,
    val nextAttemptAtEpochMillis: Long = 0L,
    val failureCategory: String? = null,
    val failureDetail: String? = null,
    val clientUpdatedAtEpochMillis: Long = 0L,
    val baseServerVersion: Long = 0L,
)

@Entity(
    tableName = "sync_entity_versions",
    primaryKeys = ["entityType", "entityId"],
)
data class SyncEntityVersionEntity(
    val entityType: String,
    val entityId: String,
    val serverVersion: Long,
    val serverUpdatedAtEpochMillis: Long,
    val deletedAtEpochMillis: Long?,
)

@Entity(tableName = "sync_runtime_state")
data class SyncRuntimeStateEntity(
    @PrimaryKey val singletonId: Int = 1,
    val attemptCount: Int,
    val nextAttemptAtEpochMillis: Long,
    val failureCategory: String,
    val failureDetail: String?,
)

@Entity(tableName = "sync_schedule_state")
data class SyncScheduleStateEntity(
    @PrimaryKey val singletonId: Int = 1,
    val generation: Long = 0L,
)

@Dao
abstract class AquariumDao {
    @Query(
        "SELECT a.* FROM aquariums a LEFT JOIN selected_aquarium s ON s.singletonId = 1 " +
            "WHERE a.isArchived = 0 ORDER BY CASE WHEN a.id = s.aquariumId THEN 0 ELSE 1 END, " +
            "a.createdAtEpochMillis ASC LIMIT 1",
    )
    abstract fun observeCurrent(): Flow<AquariumEntity?>

    @Transaction
    @Query(
        "SELECT a.* FROM aquariums a LEFT JOIN selected_aquarium s ON s.singletonId = 1 " +
            "WHERE a.isArchived = 0 ORDER BY CASE WHEN a.id = s.aquariumId THEN 0 ELSE 1 END, " +
            "a.createdAtEpochMillis ASC LIMIT 1",
    )
    abstract fun observeCurrentSetup(): Flow<AquariumSetupEntity?>

    @Query(
        "SELECT * FROM aquariums WHERE (:includeArchived = 1 OR isArchived = 0) " +
            "ORDER BY createdAtEpochMillis ASC",
    )
    abstract fun observeAquariums(includeArchived: Boolean): Flow<List<AquariumEntity>>

    @Query("SELECT * FROM aquarium_participants ORDER BY aquariumId, isOwner DESC, displayName, accountId")
    abstract fun observeParticipants(): Flow<List<AquariumParticipantEntity>>

    @Transaction
    @Query("SELECT * FROM aquariums ORDER BY createdAtEpochMillis ASC")
    abstract fun observeAllSetups(): Flow<List<AquariumSetupEntity>>

    @Transaction
    @Query("SELECT * FROM aquariums WHERE id = :aquariumId")
    abstract suspend fun getSetup(aquariumId: String): AquariumSetupEntity?

    @Query("SELECT * FROM aquariums ORDER BY createdAtEpochMillis ASC")
    abstract suspend fun allAquariums(): List<AquariumEntity>

    @Query("SELECT * FROM parameter_definitions ORDER BY aquariumId, position ASC")
    abstract suspend fun allParameterDefinitions(): List<ParameterDefinitionEntity>

    @Query("SELECT * FROM parameter_definitions WHERE id = :id")
    abstract suspend fun getParameter(id: String): ParameterDefinitionEntity?

    @Insert
    protected abstract suspend fun insert(aquarium: AquariumEntity)

    @Insert
    protected abstract suspend fun insertParameters(parameters: List<ParameterDefinitionEntity>)

    @Insert
    protected abstract suspend fun insertSyncOperations(operations: List<SyncOperationEntity>)

    @Upsert
    protected abstract suspend fun upsertAquarium(aquarium: AquariumEntity)

    @Upsert
    protected abstract suspend fun upsertParameter(parameter: ParameterDefinitionEntity)

    @Upsert
    protected abstract suspend fun upsertSelection(selection: SelectedAquariumEntity)

    @Query("SELECT COUNT(*) FROM aquariums WHERE isArchived = 0")
    abstract suspend fun activeAquariumCount(): Int

    @Transaction
    open suspend fun create(
        aquarium: AquariumEntity,
        syncOperation: SyncOperationEntity,
        allowMultiple: Boolean,
    ) {
        if (!allowMultiple && activeAquariumCount() >= FREE_AQUARIUM_LIMIT) throw FreeAquariumLimitReached()
        insert(aquarium)
        insertSyncOperations(listOf(syncOperation))
    }

    @Transaction
    open suspend fun createConfigured(
        aquarium: AquariumEntity,
        parameters: List<ParameterDefinitionEntity>,
        syncOperations: List<SyncOperationEntity>,
        allowMultiple: Boolean,
    ) {
        if (!allowMultiple && activeAquariumCount() >= FREE_AQUARIUM_LIMIT) throw FreeAquariumLimitReached()
        insert(aquarium)
        insertParameters(parameters)
        insertSyncOperations(syncOperations)
    }

    @Transaction
    open suspend fun selectAquarium(aquariumId: String) {
        val aquarium = requireNotNull(getSetup(aquariumId)) { "Aquarium does not exist" }.aquarium
        require(!aquarium.isArchived) { "Archived Aquarium cannot be selected" }
        upsertSelection(SelectedAquariumEntity(aquariumId = aquariumId))
    }

    @Transaction
    open suspend fun updateAquarium(aquarium: AquariumEntity, syncOperation: SyncOperationEntity): AquariumEntity {
        val existing = requireNotNull(getSetup(aquarium.id)) { "Aquarium does not exist" }.aquarium
        // Pro coverage and whose Aquarium it is only come from the server.
        val stored = aquarium.copy(
            proCovered = existing.proCovered,
            isMember = existing.isMember,
            awaitingRecovery = existing.awaitingRecovery,
        )
        upsertAquarium(stored)
        insertSyncOperations(listOf(syncOperation))
        return stored
    }

    @Transaction
    open suspend fun updateParameter(parameter: ParameterDefinitionEntity, syncOperation: SyncOperationEntity) {
        requireNotNull(getSetup(parameter.aquariumId)) { "Aquarium does not exist" }
        upsertParameter(parameter)
        insertSyncOperations(listOf(syncOperation))
    }
}

@Dao
abstract class SessionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertSession(session: SessionEntity): Long

    @Insert
    protected abstract suspend fun insertMeasurements(measurements: List<MeasurementEntity>)

    @Insert
    protected abstract suspend fun insertMaintenanceActions(actions: List<MaintenanceActionEntity>)

    @Insert
    protected abstract suspend fun insertEvents(events: List<SessionEventEntity>)

    @Insert
    protected abstract suspend fun insertSyncOperations(operations: List<SyncOperationEntity>)

    @Transaction
    @Query("SELECT * FROM sessions WHERE idempotencyKey = :idempotencyKey LIMIT 1")
    protected abstract suspend fun getByIdempotencyKey(idempotencyKey: String): RecordedSessionEntity?

    @Transaction
    @Query("SELECT * FROM sessions WHERE id = :sessionId LIMIT 1")
    abstract suspend fun getById(sessionId: String): RecordedSessionEntity?

    @Transaction
    @Query("SELECT * FROM sessions WHERE id = :sessionId LIMIT 1")
    abstract fun observeById(sessionId: String): Flow<RecordedSessionEntity?>

    @Transaction
    @Query("SELECT * FROM sessions WHERE aquariumId = :aquariumId ORDER BY occurredAtEpochMillis DESC, createdAtEpochMillis DESC LIMIT 1")
    abstract fun observeLatest(aquariumId: String): Flow<RecordedSessionEntity?>

    @Transaction
    @Query("SELECT * FROM sessions ORDER BY occurredAtEpochMillis DESC, createdAtEpochMillis DESC")
    abstract fun observeAll(): Flow<List<RecordedSessionEntity>>

    @Transaction
    @Query(
        "SELECT * FROM sessions WHERE aquariumId = :aquariumId " +
            "AND occurredAtEpochMillis BETWEEN :sinceEpochMillisInclusive AND :untilEpochMillisInclusive " +
            "ORDER BY occurredAtEpochMillis ASC, createdAtEpochMillis ASC",
    )
    abstract fun observeForAquariumBetween(
        aquariumId: String,
        sinceEpochMillisInclusive: Long,
        untilEpochMillisInclusive: Long,
    ): Flow<List<RecordedSessionEntity>>

    @Query("SELECT COUNT(*) FROM sessions WHERE aquariumId = :aquariumId")
    abstract suspend fun count(aquariumId: String): Int

    @Query("SELECT COUNT(*) FROM sessions")
    abstract suspend fun countAll(): Int

    @Query("SELECT * FROM sessions ORDER BY createdAtEpochMillis ASC")
    abstract suspend fun allSessions(): List<SessionEntity>

    @Query("SELECT * FROM measurements ORDER BY sessionId, id")
    abstract suspend fun allMeasurements(): List<MeasurementEntity>

    @Query("SELECT * FROM maintenance_actions ORDER BY sessionId, id")
    abstract suspend fun allMaintenanceActions(): List<MaintenanceActionEntity>

    @Query("SELECT * FROM session_events ORDER BY sessionId, id")
    abstract suspend fun allEvents(): List<SessionEventEntity>

    @Query("SELECT m.* FROM measurements m INNER JOIN sessions s ON s.id = m.sessionId WHERE s.aquariumId = :aquariumId ORDER BY s.occurredAtEpochMillis DESC, s.createdAtEpochMillis DESC")
    abstract suspend fun measurementsForAquarium(aquariumId: String): List<MeasurementEntity>

    @Query("SELECT m.parameterDefinitionId AS parameterDefinitionId, m.value AS value, s.occurredAtEpochMillis AS occurredAtEpochMillis FROM measurements m INNER JOIN sessions s ON s.id = m.sessionId WHERE s.aquariumId = :aquariumId ORDER BY s.occurredAtEpochMillis DESC, s.createdAtEpochMillis DESC")
    abstract suspend fun readingsForAquarium(aquariumId: String): List<ReadingRow>

    @Query("SELECT m.parameterDefinitionId AS parameterDefinitionId, m.value AS value, s.occurredAtEpochMillis AS occurredAtEpochMillis FROM measurements m INNER JOIN sessions s ON s.id = m.sessionId WHERE s.aquariumId = :aquariumId ORDER BY s.occurredAtEpochMillis DESC, s.createdAtEpochMillis DESC")
    abstract fun observeReadingsForAquarium(aquariumId: String): Flow<List<ReadingRow>>

    @Query("SELECT a.* FROM maintenance_actions a INNER JOIN sessions s ON s.id = a.sessionId WHERE s.aquariumId = :aquariumId ORDER BY s.occurredAtEpochMillis DESC, s.createdAtEpochMillis DESC")
    abstract suspend fun maintenanceActionsForAquarium(aquariumId: String): List<MaintenanceActionEntity>

    @Query("UPDATE sessions SET occurredAtEpochMillis = :occurredAtEpochMillis WHERE id = :sessionId AND aquariumId = :aquariumId")
    protected abstract suspend fun updateOccurredAt(
        sessionId: String,
        aquariumId: String,
        occurredAtEpochMillis: Long,
    ): Int

    @Query("DELETE FROM measurements WHERE sessionId = :sessionId")
    protected abstract suspend fun deleteMeasurements(sessionId: String)

    @Query("DELETE FROM maintenance_actions WHERE sessionId = :sessionId")
    protected abstract suspend fun deleteMaintenanceActions(sessionId: String)

    @Query("DELETE FROM session_events WHERE sessionId = :sessionId")
    protected abstract suspend fun deleteEvents(sessionId: String)

    @Query("DELETE FROM sessions WHERE id = :sessionId")
    protected abstract suspend fun deleteSessionRow(sessionId: String): Int

    @Transaction
    open suspend fun create(
        session: SessionEntity,
        measurements: List<MeasurementEntity>,
        actions: List<MaintenanceActionEntity>,
        events: List<SessionEventEntity>,
        syncOperations: List<SyncOperationEntity>,
    ): RecordedSessionEntity {
        val inserted = insertSession(session) != -1L
        if (inserted) {
            if (measurements.isNotEmpty()) insertMeasurements(measurements)
            if (actions.isNotEmpty()) insertMaintenanceActions(actions)
            if (events.isNotEmpty()) insertEvents(events)
            insertSyncOperations(syncOperations)
        }
        return requireNotNull(getByIdempotencyKey(session.idempotencyKey))
    }

    @Transaction
    open suspend fun update(
        sessionId: String,
        aquariumId: String,
        occurredAtEpochMillis: Long,
        measurements: List<MeasurementEntity>,
        actions: List<MaintenanceActionEntity>,
        events: List<SessionEventEntity>,
        syncOperations: List<SyncOperationEntity>,
    ): RecordedSessionEntity {
        require(updateOccurredAt(sessionId, aquariumId, occurredAtEpochMillis) == 1) {
            "Session does not exist in this Aquarium"
        }
        deleteMeasurements(sessionId)
        deleteMaintenanceActions(sessionId)
        deleteEvents(sessionId)
        if (measurements.isNotEmpty()) insertMeasurements(measurements)
        if (actions.isNotEmpty()) insertMaintenanceActions(actions)
        if (events.isNotEmpty()) insertEvents(events)
        insertSyncOperations(syncOperations)
        return requireNotNull(getById(sessionId))
    }

    @Transaction
    open suspend fun delete(sessionId: String, syncOperations: List<SyncOperationEntity>) {
        requireNotNull(getById(sessionId)) { "Session does not exist" }
        deleteMeasurements(sessionId)
        deleteMaintenanceActions(sessionId)
        deleteEvents(sessionId)
        check(deleteSessionRow(sessionId) == 1)
        insertSyncOperations(syncOperations)
    }
}

@Dao
abstract class TaskDao {
    @Insert
    protected abstract suspend fun insertTask(task: TaskEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertOccurrence(occurrence: TaskOccurrenceEntity): Long

    @Query("SELECT * FROM tasks WHERE id = :taskId")
    protected abstract suspend fun getTask(taskId: String): TaskEntity?

    @Query("SELECT * FROM task_occurrences WHERE id = :occurrenceId")
    protected abstract suspend fun getOccurrence(occurrenceId: String): TaskOccurrenceEntity?

    @Query("SELECT * FROM task_occurrences WHERE taskId = :taskId AND dueYear = :year AND dueMonth = :month AND dueDay = :day AND dueMinuteOfDay = :minute AND timeZoneId = :timeZoneId LIMIT 1")
    protected abstract suspend fun getOccurrenceByDue(
        taskId: String,
        year: Int,
        month: Int,
        day: Int,
        minute: Int,
        timeZoneId: String,
    ): TaskOccurrenceEntity?

    @Query("UPDATE task_occurrences SET resolution = :resolution, resolvedAtEpochMillis = :resolvedAt, resolvedBy = NULL WHERE id = :occurrenceId AND resolution IS NULL")
    protected abstract suspend fun markResolved(occurrenceId: String, resolution: String, resolvedAt: Long): Int

    // An archived Aquarium is out of reach: its Occurrences must neither be listed nor remind.
    @Query(
        "SELECT o.* FROM task_occurrences o JOIN aquariums a ON a.id = o.aquariumId " +
            "WHERE o.resolution IS NULL AND a.isArchived = 0 ORDER BY o.dueYear, o.dueMonth, o.dueDay, o.dueMinuteOfDay",
    )
    abstract fun observePending(): Flow<List<TaskOccurrenceEntity>>

    @Query("DELETE FROM task_occurrences WHERE taskId = :taskId AND resolution IS NULL")
    protected abstract suspend fun deletePendingOccurrences(taskId: String)

    @Query("DELETE FROM tasks WHERE id = :taskId AND NOT EXISTS (SELECT 1 FROM task_occurrences WHERE taskId = :taskId)")
    protected abstract suspend fun deleteTaskWithoutHistory(taskId: String)

    /** Stops the Task: nothing is left to do or to recur. Its resolved Occurrences stay in the Chronology. */
    @Update
    protected abstract suspend fun updateTaskRow(task: TaskEntity)

    @Update
    protected abstract suspend fun updateOccurrenceRow(occurrence: TaskOccurrenceEntity)

    /** Fails, leaving both rows as they were, when the Occurrence is resolved or its new due date is already taken. */
    @Transaction
    open suspend fun update(task: TaskEntity, occurrence: TaskOccurrenceEntity, syncOperations: List<SyncOperationEntity>) {
        require(requireNotNull(getOccurrence(occurrence.id)) { "Occurrence does not exist" }.resolution == null) {
            "Occurrence is already resolved"
        }
        updateTaskRow(task)
        updateOccurrenceRow(occurrence)
        insertSyncOperations(syncOperations)
    }

    @Transaction
    open suspend fun delete(taskId: String, syncOperations: List<SyncOperationEntity>) {
        deletePendingOccurrences(taskId)
        deleteTaskWithoutHistory(taskId)
        insertSyncOperations(syncOperations)
    }

    @Query("SELECT * FROM task_occurrences WHERE resolution IS NOT NULL ORDER BY resolvedAtEpochMillis DESC")
    abstract fun observeResolved(): Flow<List<TaskOccurrenceEntity>>

    @Query("SELECT * FROM tasks")
    abstract fun observeTasks(): Flow<List<TaskEntity>>

    @Insert
    abstract suspend fun insertSyncOperations(operations: List<SyncOperationEntity>)

    @Query("SELECT * FROM tasks")
    abstract suspend fun allTasks(): List<TaskEntity>

    @Query("SELECT * FROM task_occurrences")
    abstract suspend fun allOccurrences(): List<TaskOccurrenceEntity>

    @Query("SELECT id FROM task_occurrences WHERE taskId = :taskId AND resolution IS NULL")
    abstract suspend fun pendingOccurrenceIds(taskId: String): List<String>

    @Query("SELECT COUNT(*) FROM task_occurrences WHERE taskId = :taskId AND resolution IS NOT NULL")
    abstract suspend fun resolvedOccurrenceCount(taskId: String): Int

    @Transaction
    open suspend fun create(task: TaskEntity, occurrence: TaskOccurrenceEntity, syncOperations: List<SyncOperationEntity>) {
        insertTask(task)
        check(insertOccurrence(occurrence) != -1L)
        insertSyncOperations(syncOperations)
    }

    @Transaction
    open suspend fun resolve(
        occurrenceId: String,
        resolution: String,
        resolvedAt: Long,
        nextOccurrence: TaskOccurrenceEntity?,
        syncOperation: suspend (occurrenceId: String) -> SyncOperationEntity,
    ): Pair<TaskOccurrenceEntity, TaskOccurrenceEntity?> {
        val current = requireNotNull(getOccurrence(occurrenceId)) { "Occurrence does not exist" }
        require(current.resolution == null) { "Occurrence is already resolved" }
        check(markResolved(occurrenceId, resolution, resolvedAt) == 1)
        val resolved = requireNotNull(getOccurrence(occurrenceId))
        val next = nextOccurrence?.let { candidate ->
            insertOccurrence(candidate)
            requireNotNull(
                getOccurrenceByDue(
                    candidate.taskId,
                    candidate.dueYear,
                    candidate.dueMonth,
                    candidate.dueDay,
                    candidate.dueMinuteOfDay,
                    candidate.timeZoneId,
                ),
            )
        }
        // The next Occurrence may be one that already existed for that due date: its own id is the one synchronized.
        insertSyncOperations(listOfNotNull(syncOperation(resolved.id), next?.let { syncOperation(it.id) }))
        return resolved to next
    }

    suspend fun taskForOccurrence(occurrenceId: String): TaskEntity =
        requireNotNull(getTask(requireNotNull(getOccurrence(occurrenceId)).taskId))
}

@Dao
abstract class AccountDao {
    @Query("SELECT * FROM account_state WHERE singletonId = 1")
    abstract suspend fun get(): AccountStateEntity?

    @Upsert
    abstract suspend fun upsert(state: AccountStateEntity)

    @Query("SELECT wasOffered FROM account_invitation WHERE singletonId = 1")
    abstract suspend fun wasInvitationOffered(): Boolean?

    @Upsert
    abstract suspend fun upsertInvitation(invitation: AccountInvitationEntity)
}

@Dao
abstract class AccountControlDao : AquariumRemovalDao() {
    @Query("SELECT accountId, email FROM account_state WHERE singletonId = 1")
    abstract suspend fun accountIdentity(): AccountIdentity?

    @Query("SELECT * FROM account_deletion_state WHERE singletonId = 1")
    abstract suspend fun pendingDeletion(): AccountDeletionStateEntity?

    @Upsert
    abstract suspend fun upsertDeletion(state: AccountDeletionStateEntity)

    @Query("SELECT EXISTS(SELECT 1 FROM account_access_state WHERE singletonId = 1 AND revoked = 1)")
    abstract suspend fun isAccountAccessRevoked(): Boolean

    @Upsert
    abstract suspend fun upsertAccountAccessState(state: AccountAccessStateEntity)

    @Query("DELETE FROM account_access_state")
    protected abstract suspend fun deleteAccountAccessState()

    @Query("UPDATE account_deletion_state SET phase = :phase WHERE singletonId = 1")
    protected abstract suspend fun updateDeletionPhase(phase: String): Int

    @Query("DELETE FROM account_deletion_state")
    protected abstract suspend fun deleteDeletionState()

    @Query("DELETE FROM account_state")
    protected abstract suspend fun deleteAccountState()

    @Query("DELETE FROM account_invitation")
    protected abstract suspend fun deleteAccountInvitation()

    @Query("DELETE FROM sync_operations")
    protected abstract suspend fun deleteSyncOperations()

    @Query("DELETE FROM sync_entity_versions")
    protected abstract suspend fun deleteSyncEntityVersions()

    @Query("DELETE FROM sync_runtime_state")
    protected abstract suspend fun deleteSyncRuntimeState()

    @Query("DELETE FROM sync_schedule_state")
    protected abstract suspend fun deleteSyncScheduleState()

    @Query("DELETE FROM measurements")
    protected abstract suspend fun deleteMeasurements()

    @Query("DELETE FROM maintenance_actions")
    protected abstract suspend fun deleteMaintenanceActions()

    @Query("DELETE FROM session_events")
    protected abstract suspend fun deleteEvents()

    @Query("DELETE FROM sessions")
    protected abstract suspend fun deleteSessions()

    @Query("DELETE FROM task_occurrences")
    protected abstract suspend fun deleteTaskOccurrences()

    @Query("DELETE FROM tasks")
    protected abstract suspend fun deleteTasks()

    @Query("DELETE FROM parameter_definitions")
    protected abstract suspend fun deleteParameterDefinitions()

    @Query("DELETE FROM aquariums")
    protected abstract suspend fun deleteAquariums()

    @Query("UPDATE aquariums SET proCovered = 0")
    protected abstract suspend fun clearProCoverage()

    @Query("DELETE FROM aquarium_participants")
    protected abstract suspend fun deleteParticipants()

    @Query("DELETE FROM assistant_dismissals")
    protected abstract suspend fun deleteAssistantDismissals()

    @Query("DELETE FROM inhabitants")
    protected abstract suspend fun deleteInhabitants()

    suspend fun markCloudDeletionComplete() {
        check(updateDeletionPhase(AccountDeletionPhase.CLOUD_DELETED.name) == 1) {
            "No account deletion is pending"
        }
    }

    @Transaction
    open suspend fun detachAccountKeepingLocalCopy() {
        // Someone else's Aquarium was only lent to this account: kept, its ids would also block the next sign-in.
        removeAquariums(memberAquariumIds())
        deleteParticipants()
        // Coverage comes from the account's pulls: a copy no longer synced no longer knows the owner is Pro.
        clearProCoverage()
        deleteAccountState()
        deleteAccountInvitation()
        deleteSyncOperations()
        deleteSyncEntityVersions()
        deleteSyncRuntimeState()
        deleteSyncScheduleState()
        deleteDeletionState()
        deleteAccountAccessState()
    }

    @Transaction
    open suspend fun removeAccountAndLocalCopy() {
        deleteMeasurements()
        deleteMaintenanceActions()
        deleteEvents()
        deleteSessions()
        deleteTaskOccurrences()
        deleteTasks()
        deleteParameterDefinitions()
        deleteAquariums()
        deleteAssistantDismissals()
        deleteInhabitants()
        detachAccountKeepingLocalCopy()
    }
}

data class PortableDatabaseSnapshot(
    val aquariums: List<AquariumEntity>,
    val parameterDefinitions: List<ParameterDefinitionEntity>,
    val sessions: List<SessionEntity>,
    val measurements: List<MeasurementEntity>,
    val maintenanceActions: List<MaintenanceActionEntity>,
    val events: List<SessionEventEntity>,
    val tasks: List<TaskEntity>,
    val taskOccurrences: List<TaskOccurrenceEntity>,
    val inhabitants: List<InhabitantEntity> = emptyList(),
)

@Dao
abstract class PortableDataDao {
    @Query("SELECT * FROM aquariums")
    protected abstract suspend fun allAquariums(): List<AquariumEntity>

    @Query("SELECT * FROM parameter_definitions")
    protected abstract suspend fun allParameterDefinitions(): List<ParameterDefinitionEntity>

    @Query("SELECT * FROM sessions")
    protected abstract suspend fun allSessions(): List<SessionEntity>

    @Query("SELECT * FROM measurements")
    protected abstract suspend fun allMeasurements(): List<MeasurementEntity>

    @Query("SELECT * FROM maintenance_actions")
    protected abstract suspend fun allMaintenanceActions(): List<MaintenanceActionEntity>

    @Query("SELECT * FROM session_events")
    protected abstract suspend fun allEvents(): List<SessionEventEntity>

    @Query("SELECT * FROM tasks")
    protected abstract suspend fun allTasks(): List<TaskEntity>

    @Query("SELECT * FROM task_occurrences")
    protected abstract suspend fun allTaskOccurrences(): List<TaskOccurrenceEntity>

    @Query("SELECT * FROM inhabitants")
    protected abstract suspend fun allInhabitants(): List<InhabitantEntity>

    @Insert
    protected abstract suspend fun insertInhabitants(values: List<InhabitantEntity>)

    @Query("DELETE FROM inhabitants")
    protected abstract suspend fun deleteInhabitants()

    @Insert
    protected abstract suspend fun insertAquariums(values: List<AquariumEntity>)

    @Insert
    protected abstract suspend fun insertParameterDefinitions(values: List<ParameterDefinitionEntity>)

    @Insert
    protected abstract suspend fun insertSessions(values: List<SessionEntity>)

    @Insert
    protected abstract suspend fun insertMeasurements(values: List<MeasurementEntity>)

    @Insert
    protected abstract suspend fun insertMaintenanceActions(values: List<MaintenanceActionEntity>)

    @Insert
    protected abstract suspend fun insertEvents(values: List<SessionEventEntity>)

    @Insert
    protected abstract suspend fun insertTasks(values: List<TaskEntity>)

    @Insert
    protected abstract suspend fun insertTaskOccurrences(values: List<TaskOccurrenceEntity>)

    @Query("DELETE FROM measurements")
    protected abstract suspend fun deleteMeasurements()

    @Query("DELETE FROM maintenance_actions")
    protected abstract suspend fun deleteMaintenanceActions()

    @Query("DELETE FROM session_events")
    protected abstract suspend fun deleteEvents()

    @Query("DELETE FROM sessions")
    protected abstract suspend fun deleteSessions()

    @Query("DELETE FROM task_occurrences")
    protected abstract suspend fun deleteTaskOccurrences()

    @Query("DELETE FROM tasks")
    protected abstract suspend fun deleteTasks()

    @Query("DELETE FROM parameter_definitions")
    protected abstract suspend fun deleteParameterDefinitions()

    @Query("DELETE FROM aquariums")
    protected abstract suspend fun deleteAquariums()

    @Query("DELETE FROM sync_operations")
    protected abstract suspend fun deleteSyncOperations()

    @Query("DELETE FROM assistant_dismissals")
    protected abstract suspend fun deleteAssistantDismissals()

    @Query("SELECT COUNT(*) FROM account_state")
    protected abstract suspend fun accountStateCount(): Int

    @Transaction
    open suspend fun snapshot() = PortableDatabaseSnapshot(
        aquariums = allAquariums(),
        parameterDefinitions = allParameterDefinitions(),
        sessions = allSessions(),
        measurements = allMeasurements(),
        maintenanceActions = allMaintenanceActions(),
        events = allEvents(),
        tasks = allTasks(),
        taskOccurrences = allTaskOccurrences(),
        inhabitants = allInhabitants(),
    )

    @Transaction
    open suspend fun replaceAll(snapshot: PortableDatabaseSnapshot): Boolean {
        if (accountStateCount() != 0) return false
        deleteSyncOperations()
        deleteMeasurements()
        deleteMaintenanceActions()
        deleteEvents()
        deleteSessions()
        deleteTaskOccurrences()
        deleteTasks()
        deleteParameterDefinitions()
        deleteAquariums()
        deleteAssistantDismissals()
        deleteInhabitants()

        if (snapshot.aquariums.isNotEmpty()) insertAquariums(snapshot.aquariums)
        if (snapshot.parameterDefinitions.isNotEmpty()) insertParameterDefinitions(snapshot.parameterDefinitions)
        if (snapshot.sessions.isNotEmpty()) insertSessions(snapshot.sessions)
        if (snapshot.measurements.isNotEmpty()) insertMeasurements(snapshot.measurements)
        if (snapshot.maintenanceActions.isNotEmpty()) insertMaintenanceActions(snapshot.maintenanceActions)
        if (snapshot.events.isNotEmpty()) insertEvents(snapshot.events)
        if (snapshot.tasks.isNotEmpty()) insertTasks(snapshot.tasks)
        if (snapshot.taskOccurrences.isNotEmpty()) insertTaskOccurrences(snapshot.taskOccurrences)
        if (snapshot.inhabitants.isNotEmpty()) insertInhabitants(snapshot.inhabitants)
        return true
    }
}

@Dao
abstract class SyncDao : AquariumRemovalDao() {
    @Query("SELECT * FROM sync_operations ORDER BY id ASC")
    abstract fun observePending(): Flow<List<SyncOperationEntity>>

    @Query("SELECT * FROM sync_operations ORDER BY id ASC LIMIT :limit")
    abstract suspend fun pending(limit: Int): List<SyncOperationEntity>

    @Query(
        "SELECT * FROM sync_operations WHERE nextAttemptAtEpochMillis <= :eligibleAtEpochMillis " +
            "ORDER BY id ASC LIMIT :limit",
    )
    abstract suspend fun pendingEligible(limit: Int, eligibleAtEpochMillis: Long): List<SyncOperationEntity>

    @Query("SELECT MIN(nextAttemptAtEpochMillis) FROM sync_operations WHERE nextAttemptAtEpochMillis > 0")
    abstract suspend fun nextOperationRetryAtEpochMillis(): Long?

    @Query("SELECT DISTINCT entityId FROM sync_operations")
    abstract fun observePendingEntityIds(): Flow<List<String>>

    @Query("SELECT * FROM sync_runtime_state WHERE singletonId = 1")
    abstract fun observeRuntimeState(): Flow<SyncRuntimeStateEntity?>

    @Query("SELECT * FROM sync_runtime_state WHERE singletonId = 1")
    abstract suspend fun runtimeState(): SyncRuntimeStateEntity?

    @Query("SELECT generation FROM sync_schedule_state WHERE singletonId = 1")
    abstract suspend fun syncGeneration(): Long?

    @Upsert
    protected abstract suspend fun upsertRuntimeState(state: SyncRuntimeStateEntity)

    @Query("DELETE FROM sync_runtime_state")
    protected abstract suspend fun clearRuntimeState()

    @Query(
        "INSERT INTO sync_schedule_state(singletonId, generation) VALUES(1, 1) " +
            "ON CONFLICT(singletonId) DO UPDATE SET generation = generation + 1",
    )
    protected abstract suspend fun advanceSyncGeneration()

    @Query("DELETE FROM sync_operations WHERE id IN (:operationIds)")
    abstract suspend fun acknowledge(operationIds: List<Long>)

    @Query(
        "UPDATE sync_operations SET attemptCount = attemptCount + 1, " +
            "nextAttemptAtEpochMillis = :nextRetryAtEpochMillis, failureCategory = :category, " +
            "failureDetail = :detail WHERE id IN (:operationIds)",
    )
    protected abstract suspend fun updateOperationFailures(
        operationIds: List<Long>,
        category: String,
        detail: String?,
        nextRetryAtEpochMillis: Long,
    )

    @Query(
        "UPDATE sync_operations SET nextAttemptAtEpochMillis = 0, " +
            "failureCategory = NULL, failureDetail = NULL",
    )
    protected abstract suspend fun resetOperationRetries()

    @Transaction
    open suspend fun recordFailure(
        operationIds: List<Long>,
        category: String,
        detail: String?,
        nextRetryAtEpochMillis: Long,
        expectedGeneration: Long,
    ): Boolean {
        if ((syncGeneration() ?: 0L) != expectedGeneration) return false
        if (operationIds.isNotEmpty()) {
            updateOperationFailures(operationIds, category, detail, nextRetryAtEpochMillis)
        }
        upsertRuntimeState(
            SyncRuntimeStateEntity(
                attemptCount = (runtimeState()?.attemptCount ?: 0) + 1,
                nextAttemptAtEpochMillis = nextRetryAtEpochMillis,
                failureCategory = category,
                failureDetail = detail,
            ),
        )
        return true
    }

    @Transaction
    open suspend fun retryNow() {
        resetOperationRetries()
        clearRuntimeState()
        advanceSyncGeneration()
    }

    @Upsert
    protected abstract suspend fun upsertAquariums(aquariums: List<AquariumEntity>)

    @Upsert
    protected abstract suspend fun upsertParameterDefinitions(parameters: List<ParameterDefinitionEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertRemoteSessions(sessions: List<SessionEntity>)

    @Query(
        "UPDATE sessions SET aquariumId = :aquariumId, occurredAtEpochMillis = :occurredAtEpochMillis, " +
            "createdAtEpochMillis = :createdAtEpochMillis, createdBy = :createdBy WHERE id = :id",
    )
    protected abstract suspend fun updateRemoteSession(
        id: String,
        aquariumId: String,
        occurredAtEpochMillis: Long,
        createdAtEpochMillis: Long,
        createdBy: String?,
    )

    // The server-owned fields below change without a new row version, so they are written apart from the rows.
    // Each write is a no-op when the value is already stored: it neither costs a row change nor wakes observers.

    @Query("UPDATE aquariums SET proCovered = :covered WHERE id = :id AND proCovered != :covered")
    protected abstract suspend fun updateProCoverage(id: String, covered: Boolean)

    @Query("UPDATE aquariums SET isMember = :isMember WHERE id = :id AND isMember != :isMember")
    protected abstract suspend fun updateIsMember(id: String, isMember: Boolean)

    @Query("UPDATE aquariums SET awaitingRecovery = :awaiting WHERE id = :id AND awaitingRecovery != :awaiting")
    protected abstract suspend fun updateAwaitingRecovery(id: String, awaiting: Boolean)

    @Query("SELECT * FROM aquarium_participants")
    protected abstract suspend fun allParticipants(): List<AquariumParticipantEntity>

    @Query("DELETE FROM aquarium_participants")
    protected abstract suspend fun deleteParticipants()

    @Insert
    protected abstract suspend fun insertParticipants(participants: List<AquariumParticipantEntity>)

    private suspend fun replaceParticipants(participants: List<AquariumParticipantEntity>) {
        if (allParticipants().toSet() == participants.toSet()) return
        deleteParticipants()
        insertParticipants(participants)
    }

    /** A Member's Aquarium missing from a full pull was left, taken back or deleted by its owner. */
    private suspend fun removeAquariumsNoLongerShared(pulled: List<AquariumEntity>) =
        removeAquariums(memberAquariumIds() - pulled.mapTo(mutableSetOf(), AquariumEntity::id))

    @Query("UPDATE sessions SET createdBy = :createdBy WHERE id = :id AND createdBy IS NOT :createdBy")
    protected abstract suspend fun updateSessionAuthor(id: String, createdBy: String?)

    @Query("UPDATE measurements SET createdBy = :createdBy WHERE id = :id AND createdBy IS NOT :createdBy")
    protected abstract suspend fun updateMeasurementAuthor(id: String, createdBy: String?)

    @Query("UPDATE maintenance_actions SET createdBy = :createdBy WHERE id = :id AND createdBy IS NOT :createdBy")
    protected abstract suspend fun updateActionAuthor(id: String, createdBy: String?)

    @Query("UPDATE session_events SET createdBy = :createdBy WHERE id = :id AND createdBy IS NOT :createdBy")
    protected abstract suspend fun updateEventAuthor(id: String, createdBy: String?)

    @Query("UPDATE tasks SET createdBy = :createdBy WHERE id = :id AND createdBy IS NOT :createdBy")
    protected abstract suspend fun updateTaskAuthor(id: String, createdBy: String?)

    @Query("UPDATE task_occurrences SET createdBy = :createdBy WHERE id = :id AND createdBy IS NOT :createdBy")
    protected abstract suspend fun updateTaskOccurrenceAuthor(id: String, createdBy: String?)

    @Query("UPDATE task_occurrences SET resolvedBy = :resolvedBy WHERE id = :id AND resolvedBy IS NOT :resolvedBy")
    protected abstract suspend fun updateTaskOccurrenceResolver(id: String, resolvedBy: String?)

    /**
     * Applies what only the server knows to every pulled row, whatever its version or a pending local edit: the
     * owner's Pro coverage (computed from their entitlement), whose Aquarium it is, whether it waits for a Member to recover it, and each row's author and each
     * Occurrence's resolver (backfilled on existing rows, cleared when a participant deletes their account, both without a new version).
     */
    private suspend fun applyServerFields(
        aquariums: List<AquariumEntity>,
        sessions: List<SessionEntity>,
        measurements: List<MeasurementEntity>,
        actions: List<MaintenanceActionEntity>,
        events: List<SessionEventEntity>,
        tasks: List<TaskEntity>,
        taskOccurrences: List<TaskOccurrenceEntity>,
    ) {
        aquariums.forEach {
            updateProCoverage(it.id, it.proCovered)
            updateIsMember(it.id, it.isMember)
            updateAwaitingRecovery(it.id, it.awaitingRecovery)
        }
        sessions.forEach { updateSessionAuthor(it.id, it.createdBy) }
        measurements.forEach { updateMeasurementAuthor(it.id, it.createdBy) }
        actions.forEach { updateActionAuthor(it.id, it.createdBy) }
        events.forEach { updateEventAuthor(it.id, it.createdBy) }
        tasks.forEach { updateTaskAuthor(it.id, it.createdBy) }
        taskOccurrences.forEach {
            updateTaskOccurrenceAuthor(it.id, it.createdBy)
            updateTaskOccurrenceResolver(it.id, it.resolvedBy)
        }
    }

    @Upsert
    protected abstract suspend fun upsertMeasurements(measurements: List<MeasurementEntity>)

    @Upsert
    protected abstract suspend fun upsertMaintenanceActions(actions: List<MaintenanceActionEntity>)

    @Upsert
    protected abstract suspend fun upsertEvents(events: List<SessionEventEntity>)

    @Upsert
    protected abstract suspend fun upsertInhabitants(inhabitants: List<InhabitantEntity>)

    @Upsert
    protected abstract suspend fun upsertTasks(tasks: List<TaskEntity>)

    @Upsert
    protected abstract suspend fun upsertTaskOccurrence(occurrence: TaskOccurrenceEntity)

    @Query(
        "DELETE FROM task_occurrences WHERE id != :id AND taskId = :taskId AND dueYear = :year AND dueMonth = :month " +
            "AND dueDay = :day AND dueMinuteOfDay = :minute AND timeZoneId = :timeZoneId",
    )
    protected abstract suspend fun deleteOtherOccurrenceWithSameDue(
        id: String,
        taskId: String,
        year: Int,
        month: Int,
        day: Int,
        minute: Int,
        timeZoneId: String,
    )

    /** A Task has one Occurrence per due date: the remote one replaces a local twin created under another id. */
    private suspend fun upsertTaskOccurrences(occurrences: List<TaskOccurrenceEntity>) = occurrences.forEach {
        deleteOtherOccurrenceWithSameDue(it.id, it.taskId, it.dueYear, it.dueMonth, it.dueDay, it.dueMinuteOfDay, it.timeZoneId)
        upsertTaskOccurrence(it)
    }

    @Query("DELETE FROM tasks WHERE id IN (:ids)")
    protected abstract suspend fun deleteTasks(ids: List<String>)

    @Query("DELETE FROM task_occurrences WHERE id IN (:ids)")
    protected abstract suspend fun deleteTaskOccurrences(ids: List<String>)

    @Query("SELECT * FROM sync_entity_versions")
    protected abstract suspend fun allVersions(): List<SyncEntityVersionEntity>

    @Query(
        "SELECT serverVersion FROM sync_entity_versions " +
            "WHERE entityType = :entityType AND entityId = :entityId",
    )
    abstract suspend fun serverVersion(entityType: String, entityId: String): Long?

    @Upsert
    protected abstract suspend fun upsertVersions(versions: List<SyncEntityVersionEntity>)

    @Query("SELECT * FROM measurements")
    protected abstract suspend fun allMeasurements(): List<MeasurementEntity>

    @Query("SELECT * FROM maintenance_actions")
    protected abstract suspend fun allActions(): List<MaintenanceActionEntity>

    @Query("SELECT * FROM session_events")
    protected abstract suspend fun allEvents(): List<SessionEventEntity>

    @Query("DELETE FROM measurements WHERE id IN (:ids)")
    protected abstract suspend fun deleteMeasurements(ids: List<String>)

    @Query("DELETE FROM maintenance_actions WHERE id IN (:ids)")
    protected abstract suspend fun deleteActions(ids: List<String>)

    @Query("DELETE FROM session_events WHERE id IN (:ids)")
    protected abstract suspend fun deleteEvents(ids: List<String>)

    @Query("DELETE FROM inhabitants WHERE id IN (:ids)")
    protected abstract suspend fun deleteInhabitants(ids: List<String>)

    @Query("DELETE FROM sessions WHERE id IN (:ids)")
    protected abstract suspend fun deleteSessions(ids: List<String>)

    @Query("DELETE FROM parameter_definitions WHERE id IN (:ids)")
    protected abstract suspend fun deleteParameters(ids: List<String>)

    @Transaction
    open suspend fun applyRemoteCopy(
        aquariums: List<AquariumEntity>,
        parameters: List<ParameterDefinitionEntity>,
        sessions: List<SessionEntity>,
        measurements: List<MeasurementEntity>,
        actions: List<MaintenanceActionEntity>,
        events: List<SessionEventEntity>,
        inhabitants: List<InhabitantEntity>,
        tasks: List<TaskEntity>,
        taskOccurrences: List<TaskOccurrenceEntity>,
        acknowledgedOperationIds: List<Long>,
    ) {
        if (acknowledgedOperationIds.isNotEmpty()) acknowledge(acknowledgedOperationIds)
        clearRuntimeState()
        removeAquariumsNoLongerShared(aquariums)
        val dirty = pending(Int.MAX_VALUE).map { it.entityType to it.entityId }.toSet()
        val cleanAquariums = aquariums.filterNot { SyncEntityType.AQUARIUM.storageValue to it.id in dirty }
        val cleanParameters = parameters.filterNot { SyncEntityType.PARAMETER_DEFINITION.storageValue to it.id in dirty }
        val cleanSessions = sessions.filterNot { SyncEntityType.SESSION.storageValue to it.id in dirty }
        val cleanMeasurements = measurements.filterNot { SyncEntityType.MEASUREMENT.storageValue to it.id in dirty }
        val cleanActions = actions.filterNot { SyncEntityType.MAINTENANCE_ACTION.storageValue to it.id in dirty }
        val cleanEvents = events.filterNot { SyncEntityType.EVENT.storageValue to it.id in dirty }
        val cleanInhabitants = inhabitants.filterNot { SyncEntityType.INHABITANT.storageValue to it.id in dirty }
        if (cleanAquariums.isNotEmpty()) upsertAquariums(cleanAquariums)
        if (cleanParameters.isNotEmpty()) upsertParameterDefinitions(cleanParameters)
        if (cleanSessions.isNotEmpty()) {
            insertRemoteSessions(cleanSessions)
            cleanSessions.forEach { session ->
                updateRemoteSession(
                    session.id,
                    session.aquariumId,
                    session.occurredAtEpochMillis,
                    session.createdAtEpochMillis,
                    session.createdBy,
                )
            }
        }
        if (cleanMeasurements.isNotEmpty()) upsertMeasurements(cleanMeasurements)
        if (cleanActions.isNotEmpty()) upsertMaintenanceActions(cleanActions)
        if (cleanEvents.isNotEmpty()) upsertEvents(cleanEvents)
        if (cleanInhabitants.isNotEmpty()) upsertInhabitants(cleanInhabitants)
        tasks.filterNot { SyncEntityType.TASK.storageValue to it.id in dirty }
            .takeIf(List<TaskEntity>::isNotEmpty)?.let { upsertTasks(it) }
        upsertTaskOccurrences(taskOccurrences.filterNot { SyncEntityType.TASK_OCCURRENCE.storageValue to it.id in dirty })
        applyServerFields(aquariums, sessions, measurements, actions, events, tasks, taskOccurrences)
    }

    @Transaction
    open suspend fun applyRemoteSnapshot(
        aquariums: List<AquariumEntity>,
        parameters: List<ParameterDefinitionEntity>,
        sessions: List<SessionEntity>,
        measurements: List<MeasurementEntity>,
        actions: List<MaintenanceActionEntity>,
        events: List<SessionEventEntity>,
        inhabitants: List<InhabitantEntity>,
        tasks: List<TaskEntity>,
        taskOccurrences: List<TaskOccurrenceEntity>,
        versions: List<SyncEntityVersionEntity>,
        participants: List<AquariumParticipantEntity>,
        acknowledgedOperationIds: List<Long>,
    ) {
        if (acknowledgedOperationIds.isNotEmpty()) acknowledge(acknowledgedOperationIds)
        clearRuntimeState()
        removeAquariumsNoLongerShared(aquariums)
        val dirty = pending(Int.MAX_VALUE).map { it.entityType to it.entityId }.toSet()
        val storedVersions = allVersions().associateBy { it.entityType to it.entityId }
        val acceptedVersions = versions.filter { incoming ->
            val key = incoming.entityType to incoming.entityId
            key !in dirty && incoming.serverVersion > (storedVersions[key]?.serverVersion ?: Long.MIN_VALUE)
        }
        val acceptedLive = acceptedVersions.filter { it.deletedAtEpochMillis == null }
            .mapTo(mutableSetOf()) { it.entityType to it.entityId }
        fun accepted(type: SyncEntityType, id: String) = type.storageValue to id in acceptedLive

        aquariums.filter { accepted(SyncEntityType.AQUARIUM, it.id) }
            .takeIf(List<AquariumEntity>::isNotEmpty)?.let { upsertAquariums(it) }
        parameters.filter { accepted(SyncEntityType.PARAMETER_DEFINITION, it.id) }
            .takeIf(List<ParameterDefinitionEntity>::isNotEmpty)?.let { upsertParameterDefinitions(it) }
        sessions.filter { accepted(SyncEntityType.SESSION, it.id) }.forEach { session ->
            insertRemoteSessions(listOf(session))
            updateRemoteSession(
                session.id,
                session.aquariumId,
                session.occurredAtEpochMillis,
                session.createdAtEpochMillis,
                session.createdBy,
            )
        }
        measurements.filter { accepted(SyncEntityType.MEASUREMENT, it.id) }
            .takeIf(List<MeasurementEntity>::isNotEmpty)?.let { upsertMeasurements(it) }
        actions.filter { accepted(SyncEntityType.MAINTENANCE_ACTION, it.id) }
            .takeIf(List<MaintenanceActionEntity>::isNotEmpty)?.let { upsertMaintenanceActions(it) }
        events.filter { accepted(SyncEntityType.EVENT, it.id) }
            .takeIf(List<SessionEventEntity>::isNotEmpty)?.let { upsertEvents(it) }
        inhabitants.filter { accepted(SyncEntityType.INHABITANT, it.id) }
            .takeIf(List<InhabitantEntity>::isNotEmpty)?.let { upsertInhabitants(it) }
        tasks.filter { accepted(SyncEntityType.TASK, it.id) }
            .takeIf(List<TaskEntity>::isNotEmpty)?.let { upsertTasks(it) }
        upsertTaskOccurrences(taskOccurrences.filter { accepted(SyncEntityType.TASK_OCCURRENCE, it.id) })
        applyServerFields(aquariums, sessions, measurements, actions, events, tasks, taskOccurrences)

        val tombstones = acceptedVersions.filter { it.deletedAtEpochMillis != null }.groupBy { it.entityType }
        tombstones[SyncEntityType.MEASUREMENT.storageValue]?.map(SyncEntityVersionEntity::entityId)
            ?.takeIf(List<String>::isNotEmpty)?.let { deleteMeasurements(it) }
        tombstones[SyncEntityType.MAINTENANCE_ACTION.storageValue]?.map(SyncEntityVersionEntity::entityId)
            ?.takeIf(List<String>::isNotEmpty)?.let { deleteActions(it) }
        tombstones[SyncEntityType.EVENT.storageValue]?.map(SyncEntityVersionEntity::entityId)
            ?.takeIf(List<String>::isNotEmpty)?.let { deleteEvents(it) }
        tombstones[SyncEntityType.SESSION.storageValue]?.map(SyncEntityVersionEntity::entityId)
            ?.takeIf(List<String>::isNotEmpty)?.let { deleteSessions(it) }
        tombstones[SyncEntityType.PARAMETER_DEFINITION.storageValue]?.map(SyncEntityVersionEntity::entityId)
            ?.takeIf(List<String>::isNotEmpty)?.let { deleteParameters(it) }
        tombstones[SyncEntityType.INHABITANT.storageValue]?.map(SyncEntityVersionEntity::entityId)
            ?.takeIf(List<String>::isNotEmpty)?.let { deleteInhabitants(it) }
        tombstones[SyncEntityType.TASK_OCCURRENCE.storageValue]?.map(SyncEntityVersionEntity::entityId)
            ?.takeIf(List<String>::isNotEmpty)?.let { deleteTaskOccurrences(it) }
        tombstones[SyncEntityType.TASK.storageValue]?.map(SyncEntityVersionEntity::entityId)
            ?.takeIf(List<String>::isNotEmpty)?.let { deleteTasks(it) }
        tombstones[SyncEntityType.AQUARIUM.storageValue]?.map(SyncEntityVersionEntity::entityId)?.let { removeAquariums(it) }
        if (acceptedVersions.isNotEmpty()) upsertVersions(acceptedVersions)
        replaceParticipants(participants)
    }
}

@Database(
    entities = [
        AquariumEntity::class,
        AquariumParticipantEntity::class,
        SelectedAquariumEntity::class,
        ParameterDefinitionEntity::class,
        SessionEntity::class,
        MeasurementEntity::class,
        MaintenanceActionEntity::class,
        SessionEventEntity::class,
        TaskEntity::class,
        TaskOccurrenceEntity::class,
        AccountStateEntity::class,
        AccountInvitationEntity::class,
        AccountDeletionStateEntity::class,
        AccountAccessStateEntity::class,
        SyncOperationEntity::class,
        SyncEntityVersionEntity::class,
        SyncRuntimeStateEntity::class,
        SyncScheduleStateEntity::class,
        AssistantDismissalEntity::class,
        InhabitantEntity::class,
    ],
    version = 23,
    exportSchema = true,
)
@ConstructedBy(AquaLogDatabaseConstructor::class)
abstract class AquaLogDatabase : RoomDatabase() {
    abstract fun aquariumDao(): AquariumDao
    abstract fun sessionDao(): SessionDao
    abstract fun taskDao(): TaskDao
    abstract fun accountDao(): AccountDao
    abstract fun accountControlDao(): AccountControlDao
    abstract fun syncDao(): SyncDao
    abstract fun portableDataDao(): PortableDataDao
    abstract fun assistantDao(): AssistantDao
    abstract fun inhabitantDao(): InhabitantDao
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object AquaLogDatabaseConstructor : RoomDatabaseConstructor<AquaLogDatabase> {
    override fun initialize(): AquaLogDatabase
}

fun createAquaLogDatabase(
    builder: RoomDatabase.Builder<AquaLogDatabase>,
): AquaLogDatabase = builder
    .setDriver(BundledSQLiteDriver())
    .setQueryCoroutineContext(Dispatchers.IO)
    .addMigrations(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_7,
        MIGRATION_7_8,
        MIGRATION_8_9,
        MIGRATION_9_10,
        MIGRATION_10_11,
        MIGRATION_11_12,
        MIGRATION_12_13,
        MIGRATION_13_14,
        MIGRATION_14_15,
        MIGRATION_15_16,
        MIGRATION_16_17,
        MIGRATION_17_18,
        MIGRATION_18_19,
        MIGRATION_19_20,
        MIGRATION_20_21,
        MIGRATION_21_22,
        MIGRATION_22_23,
    )
    .build()

private val MIGRATION_1_2 = Migration(1, 2) { connection ->
    connection.execSQL(
        "ALTER TABLE aquariums ADD COLUMN profile TEXT NOT NULL DEFAULT 'established'",
    )
    connection.execSQL(
        """
        CREATE TABLE IF NOT EXISTS parameter_definitions (
            id TEXT NOT NULL PRIMARY KEY,
            aquariumId TEXT NOT NULL,
            parameter TEXT NOT NULL,
            isActive INTEGER NOT NULL,
            position INTEGER NOT NULL,
            unit TEXT NOT NULL,
            precision INTEGER NOT NULL,
            indicativeMinimum REAL,
            indicativeMaximum REAL
        )
        """.trimIndent(),
    )
}

private val MIGRATION_2_3 = Migration(2, 3) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS sessions (id TEXT NOT NULL PRIMARY KEY, aquariumId TEXT NOT NULL, occurredAtEpochMillis INTEGER NOT NULL, createdAtEpochMillis INTEGER NOT NULL, idempotencyKey TEXT NOT NULL)",
    )
    connection.execSQL(
        "CREATE UNIQUE INDEX IF NOT EXISTS index_sessions_idempotencyKey ON sessions (idempotencyKey)",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS measurements (id TEXT NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, parameterDefinitionId TEXT NOT NULL, value REAL NOT NULL)",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS maintenance_actions (id TEXT NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, type TEXT NOT NULL, quantity REAL, unit TEXT, product TEXT)",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS session_events (id TEXT NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, type TEXT NOT NULL, note TEXT NOT NULL)",
    )
}

private val MIGRATION_3_4 = Migration(3, 4) { connection ->
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS index_sessions_aquariumId_occurredAtEpochMillis " +
            "ON sessions (aquariumId, occurredAtEpochMillis)",
    )
}

private val MIGRATION_4_5 = Migration(4, 5) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS account_state (singletonId INTEGER NOT NULL PRIMARY KEY, accountId TEXT NOT NULL, migrationStatus TEXT NOT NULL)",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS account_invitation (singletonId INTEGER NOT NULL PRIMARY KEY, wasOffered INTEGER NOT NULL)",
    )
}

private val MIGRATION_5_6 = Migration(5, 6) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS tasks (id TEXT NOT NULL PRIMARY KEY, aquariumId TEXT NOT NULL, title TEXT NOT NULL, recurrence TEXT NOT NULL, monthlyAnchorDay INTEGER NOT NULL)",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS task_occurrences (id TEXT NOT NULL PRIMARY KEY, taskId TEXT NOT NULL, aquariumId TEXT NOT NULL, title TEXT NOT NULL, dueYear INTEGER NOT NULL, dueMonth INTEGER NOT NULL, dueDay INTEGER NOT NULL, dueMinuteOfDay INTEGER NOT NULL, timeZoneId TEXT NOT NULL, resolution TEXT, resolvedAtEpochMillis INTEGER)",
    )
    connection.execSQL(
        "CREATE UNIQUE INDEX IF NOT EXISTS index_task_occurrences_taskId_dueYear_dueMonth_dueDay_dueMinuteOfDay_timeZoneId ON task_occurrences (taskId, dueYear, dueMonth, dueDay, dueMinuteOfDay, timeZoneId)",
    )
}

private val MIGRATION_6_7 = Migration(6, 7) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS sync_operations (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, entityType TEXT NOT NULL, entityId TEXT NOT NULL, attemptCount INTEGER NOT NULL)",
    )
}

private val MIGRATION_7_8 = Migration(7, 8) { connection ->
    connection.execSQL(
        "ALTER TABLE sync_operations ADD COLUMN kind TEXT NOT NULL DEFAULT 'upsert'",
    )
}

private val MIGRATION_8_9 = Migration(8, 9) { connection ->
    connection.execSQL(
        "ALTER TABLE sync_operations ADD COLUMN operationKey TEXT NOT NULL DEFAULT ''",
    )
    connection.execSQL(
        "UPDATE sync_operations SET operationKey = 'legacy-' || entityType || '-' || entityId || '-' || id",
    )
    connection.execSQL(
        "ALTER TABLE sync_operations ADD COLUMN nextAttemptAtEpochMillis INTEGER NOT NULL DEFAULT 0",
    )
    connection.execSQL("ALTER TABLE sync_operations ADD COLUMN failureCategory TEXT")
    connection.execSQL("ALTER TABLE sync_operations ADD COLUMN failureDetail TEXT")
    connection.execSQL(
        "ALTER TABLE sync_operations ADD COLUMN clientUpdatedAtEpochMillis INTEGER NOT NULL DEFAULT 0",
    )
    connection.execSQL(
        """
        CREATE TABLE IF NOT EXISTS sync_entity_versions (
            entityType TEXT NOT NULL,
            entityId TEXT NOT NULL,
            serverVersion INTEGER NOT NULL,
            serverUpdatedAtEpochMillis INTEGER NOT NULL,
            deletedAtEpochMillis INTEGER,
            PRIMARY KEY(entityType, entityId)
        )
        """.trimIndent(),
    )
    connection.execSQL(
        """
        CREATE TABLE IF NOT EXISTS sync_runtime_state (
            singletonId INTEGER NOT NULL PRIMARY KEY,
            attemptCount INTEGER NOT NULL,
            nextAttemptAtEpochMillis INTEGER NOT NULL,
            failureCategory TEXT NOT NULL,
            failureDetail TEXT
        )
        """.trimIndent(),
    )
}

private val MIGRATION_9_10 = Migration(9, 10) { connection ->
    connection.execSQL(
        "ALTER TABLE sync_operations ADD COLUMN baseServerVersion INTEGER NOT NULL DEFAULT 0",
    )
}

private val MIGRATION_10_11 = Migration(10, 11) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS sync_schedule_state (singletonId INTEGER NOT NULL PRIMARY KEY, generation INTEGER NOT NULL)",
    )
}

private val MIGRATION_11_12 = Migration(11, 12) { connection ->
    connection.execSQL("ALTER TABLE account_state ADD COLUMN email TEXT")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS account_deletion_state (singletonId INTEGER NOT NULL PRIMARY KEY, operationKey TEXT NOT NULL, phase TEXT NOT NULL)",
    )
}

private val MIGRATION_12_13 = Migration(12, 13) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS account_access_state (singletonId INTEGER NOT NULL PRIMARY KEY, revoked INTEGER NOT NULL)",
    )
}

private val MIGRATION_13_14 = Migration(13, 14) { connection ->
    connection.execSQL("ALTER TABLE aquariums ADD COLUMN isArchived INTEGER NOT NULL DEFAULT 0")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS selected_aquarium (singletonId INTEGER NOT NULL PRIMARY KEY, aquariumId TEXT NOT NULL)",
    )
}

private val MIGRATION_14_15 = Migration(14, 15) { connection ->
    connection.execSQL("ALTER TABLE parameter_definitions ADD COLUMN analysisIntervalDays INTEGER")
    connection.execSQL("ALTER TABLE tasks ADD COLUMN maintenanceActionType TEXT")
    connection.execSQL("ALTER TABLE task_occurrences ADD COLUMN maintenanceActionType TEXT")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS assistant_dismissals (aquariumId TEXT NOT NULL, kind TEXT NOT NULL, sessionId TEXT NOT NULL, PRIMARY KEY(aquariumId, kind))",
    )
}

private val MIGRATION_15_16 = Migration(15, 16) { connection ->
    connection.execSQL("ALTER TABLE aquariums ADD COLUMN photoId TEXT")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS aquarium_photo_syncs " +
            "(aquariumId TEXT NOT NULL, uploaded INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(aquariumId))",
    )
}

private val MIGRATION_16_17 = Migration(16, 17) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS inhabitants (id TEXT NOT NULL, aquariumId TEXT NOT NULL, speciesId TEXT, " +
            "customName TEXT, family TEXT NOT NULL, count INTEGER NOT NULL, addedAtEpochMillis INTEGER NOT NULL, " +
            "removedAtEpochMillis INTEGER, PRIMARY KEY(id))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS index_inhabitants_aquariumId ON inhabitants (aquariumId)")
}

/** « Every N days » Tasks and Tasks counting from the day they were done; existing Tasks keep their fixed rhythm. */
private val MIGRATION_17_18 = Migration(17, 18) { connection ->
    connection.execSQL("ALTER TABLE tasks ADD COLUMN intervalDays INTEGER")
    connection.execSQL("ALTER TABLE tasks ADD COLUMN countsFrom TEXT NOT NULL DEFAULT 'due'")
}

/** Shared Aquariums: Pro coverage from the owner (false until the next pull) and each row's author (unknown until synced). */
private val MIGRATION_18_19 = Migration(18, 19) { connection ->
    connection.execSQL("ALTER TABLE aquariums ADD COLUMN proCovered INTEGER NOT NULL DEFAULT 0")
    listOf("sessions", "measurements", "maintenance_actions", "session_events", "tasks", "task_occurrences").forEach {
        connection.execSQL("ALTER TABLE $it ADD COLUMN createdBy TEXT")
    }
}

/** Aquariums no longer have a photo. The files are deleted when the app starts. */
private val MIGRATION_19_20 = Migration(19, 20) { connection ->
    connection.execSQL("DROP TABLE aquarium_photo_syncs")
    connection.execSQL("ALTER TABLE aquariums DROP COLUMN photoId")
}

/** Which Aquariums belong to someone else, and who shares each one: both unknown until the next pull. */
private val MIGRATION_20_21 = Migration(20, 21) { connection ->
    connection.execSQL("ALTER TABLE aquariums ADD COLUMN isMember INTEGER NOT NULL DEFAULT 0")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS aquarium_participants (aquariumId TEXT NOT NULL, accountId TEXT NOT NULL, " +
            "isOwner INTEGER NOT NULL, displayName TEXT, PRIMARY KEY(aquariumId, accountId))",
    )
}

/** Aquariums whose owner deleted their account: unknown until the next pull. */
private val MIGRATION_21_22 = Migration(21, 22) { connection ->
    connection.execSQL("ALTER TABLE aquariums ADD COLUMN awaitingRecovery INTEGER NOT NULL DEFAULT 0")
}

/** Who resolved each Occurrence: unknown until the next pull. */
private val MIGRATION_22_23 = Migration(22, 23) { connection ->
    connection.execSQL("ALTER TABLE task_occurrences ADD COLUMN resolvedBy TEXT")
}
