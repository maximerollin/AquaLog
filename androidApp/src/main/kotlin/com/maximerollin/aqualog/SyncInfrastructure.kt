package com.maximerollin.aqualog

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.maximerollin.aqualog.shared.AccountLocalDataSource
import com.maximerollin.aqualog.shared.AuthGateway
import com.maximerollin.aqualog.shared.AuthTokens
import com.maximerollin.aqualog.shared.AuthenticationResult
import com.maximerollin.aqualog.shared.Aquarium
import com.maximerollin.aqualog.shared.AquariumParticipant
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.BuiltInParameter
import com.maximerollin.aqualog.shared.CloudAuthenticationExpiredException
import com.maximerollin.aqualog.shared.EventType
import com.maximerollin.aqualog.shared.Inhabitant
import com.maximerollin.aqualog.shared.InitialAccountCopy
import com.maximerollin.aqualog.shared.InitialMigrationStatus
import com.maximerollin.aqualog.shared.MaintenanceAction
import com.maximerollin.aqualog.shared.MaintenanceActionType
import com.maximerollin.aqualog.shared.Measurement
import com.maximerollin.aqualog.shared.ParameterDefinition
import com.maximerollin.aqualog.shared.PendingSyncBatch
import com.maximerollin.aqualog.shared.SecureTokenStorage
import com.maximerollin.aqualog.shared.Session
import com.maximerollin.aqualog.shared.SessionEvent
import com.maximerollin.aqualog.shared.SyncBackend
import com.maximerollin.aqualog.shared.SyncConflictException
import com.maximerollin.aqualog.shared.SyncCoordinator
import com.maximerollin.aqualog.shared.AccountOperationGate
import com.maximerollin.aqualog.shared.AccountLeaseResult
import com.maximerollin.aqualog.shared.SyncEntityType
import com.maximerollin.aqualog.shared.SyncNetworkException
import com.maximerollin.aqualog.shared.SyncRefusedException
import com.maximerollin.aqualog.shared.RemoteEntityVersion
import com.maximerollin.aqualog.shared.RemoteSyncSnapshot
import com.maximerollin.aqualog.shared.ScheduledSyncExecution
import com.maximerollin.aqualog.shared.SyncServerException
import com.maximerollin.aqualog.shared.SyncSession
import com.maximerollin.aqualog.shared.SyncSessionProvider
import com.maximerollin.aqualog.shared.SyncOperation
import com.maximerollin.aqualog.shared.SyncOperationKind
import com.maximerollin.aqualog.shared.SyncWorkScheduler
import com.maximerollin.aqualog.shared.AquariumTask
import com.maximerollin.aqualog.shared.TaskDate
import com.maximerollin.aqualog.shared.TaskOccurrence
import com.maximerollin.aqualog.shared.TaskCountsFrom
import com.maximerollin.aqualog.shared.TaskRecurrence
import com.maximerollin.aqualog.shared.TaskResolution
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.IOException
import java.util.concurrent.TimeUnit

class LocalAccountSyncSessionProvider(
    private val localData: AccountLocalDataSource,
    private val tokenStorage: SecureTokenStorage,
    private val authGateway: AuthGateway,
    private val operationGate: AccountOperationGate? = null,
) : SyncSessionProvider {
    override suspend fun currentSession(): SyncSession? {
        val account = localData.accountMigrationState()
            ?.takeIf { it.status == InitialMigrationStatus.COMPLETE }
            ?: return null
        val tokens = tokenStorage.read() ?: return null
        return SyncSession(account.accountId, tokens.accessToken)
    }

    // Sync and the Pro check share this provider: without the lock both would spend the same refresh token.
    private val refreshMutex = Mutex()

    override suspend fun refreshSession(expiredSession: SyncSession): SyncSession? = refreshMutex.withLock {
        val lease = operationGate?.acquire()
        if (operationGate != null && lease == null) return null
        val tokens = tokenStorage.read() ?: return null
        if (tokens.accessToken != expiredSession.accessToken) {
            return SyncSession(expiredSession.accountId, tokens.accessToken)
        }
        val result = authGateway.refreshSession(tokens.refreshToken)
        if (result is AuthenticationResult.Failed && result.transient) throw SyncNetworkException(result.reason)
        val refreshed = result as? AuthenticationResult.Authenticated ?: return null
        if (refreshed.account.accountId != expiredSession.accountId) return null
        if (operationGate != null) {
            val saved = operationGate.runIfCurrent(requireNotNull(lease)) {
                tokenStorage.save(AuthTokens(refreshed.account.accessToken, refreshed.account.refreshToken))
            }
            if (saved is AccountLeaseResult.Revoked) return null
        } else {
            tokenStorage.save(AuthTokens(refreshed.account.accessToken, refreshed.account.refreshToken))
        }
        SyncSession(refreshed.account.accountId, refreshed.account.accessToken)
    }

    override suspend fun requireReauthentication() {
        tokenStorage.clear()
    }
}

class SupabaseSyncBackend(
    private val configuration: SupabaseConfiguration,
) : SyncBackend {
    override suspend fun push(session: SyncSession, batch: PendingSyncBatch) = withContext(Dispatchers.IO) {
        require(configuration.isConfigured) { "Supabase is not configured for this build" }
        batch.operations.inPushOrder()
            .forEach { operation ->
                val payload = when (operation.entityType) {
                    SyncEntityType.AQUARIUM -> batch.aquariums.firstOrNull { it.id == operation.entityId }
                        ?.toRemoteJson(session.accountId)
                    SyncEntityType.PARAMETER_DEFINITION -> batch.parameterDefinitions
                        .firstOrNull { it.id == operation.entityId }?.toRemoteJson(session.accountId)
                    SyncEntityType.SESSION -> batch.sessions.firstOrNull { it.id == operation.entityId }
                        ?.toRemoteJson(session.accountId)
                    SyncEntityType.MEASUREMENT -> batch.measurements.firstOrNull { it.id == operation.entityId }
                        ?.toRemoteJson(session.accountId)
                    SyncEntityType.MAINTENANCE_ACTION -> batch.maintenanceActions
                        .firstOrNull { it.id == operation.entityId }?.toRemoteJson(session.accountId)
                    SyncEntityType.EVENT -> batch.events.firstOrNull { it.id == operation.entityId }
                        ?.toRemoteJson(session.accountId)
                    SyncEntityType.INHABITANT -> batch.inhabitants.firstOrNull { it.id == operation.entityId }
                        ?.toRemoteJson(session.accountId)
                    SyncEntityType.TASK -> batch.tasks.firstOrNull { it.id == operation.entityId }
                        ?.toRemoteJson(session.accountId)
                    SyncEntityType.TASK_OCCURRENCE -> batch.taskOccurrences.firstOrNull { it.id == operation.entityId }
                        ?.toRemoteJson(session.accountId)
                }
                // The row was deleted after this upsert was queued and its delete sits in a later batch:
                // there is nothing to send, and failing here would block every later sync.
                if (operation.kind == SyncOperationKind.UPSERT && payload == null) return@forEach
                try {
                    request(
                        path = "/rest/v1/rpc/apply_sync_operation",
                        method = "POST",
                        accessToken = session.accessToken,
                        body = JSONObject()
                            .put("p_operation_key", operation.operationKey)
                            .put("p_entity_type", operation.entityType.storageValue)
                            .put("p_entity_id", operation.entityId)
                            .put("p_kind", operation.kind.storageValue)
                            .put("p_client_updated_at_epoch_millis", operation.clientUpdatedAtEpochMillis)
                            .put("p_base_server_version", operation.baseServerVersion)
                            .put("p_payload", payload ?: JSONObject.NULL)
                            .toString(),
                        prefer = "return=minimal",
                    )
                } catch (failure: SyncServerException) {
                    if (failure.httpStatus != HttpURLConnection.HTTP_FORBIDDEN) throw failure
                    throw SyncRefusedException(operation, failure.message)
                }
            }
    }

    override suspend fun pull(session: SyncSession): InitialAccountCopy = pullVersioned(session).copy

    override suspend fun pullVersioned(session: SyncSession): RemoteSyncSnapshot = withContext(Dispatchers.IO) {
        require(configuration.isConfigured) { "Supabase is not configured for this build" }
        // pro_covered is computed by the server (the owner has an active Pro), so it is asked for by name.
        val aquariums = get("aquariums", session.accessToken, select = "*,pro_covered")
        val parameters = get("parameter_definitions", session.accessToken)
        val sessions = get("sessions", session.accessToken)
        val measurements = get("measurements", session.accessToken)
        val actions = get("maintenance_actions", session.accessToken)
        val events = get("session_events", session.accessToken)
        val inhabitants = get("inhabitants", session.accessToken).withKnownFamily()
        val tasks = get("tasks", session.accessToken).withKnownTaskValues()
        val taskOccurrences = get("task_occurrences", session.accessToken).withKnownTaskValues()
        val participants = pullParticipants(session)
        RemoteSyncSnapshot(
            copy = InitialAccountCopy(
            aquariums = aquariums.filterLive().map { it.toAquarium(session.accountId) },
            parameterDefinitions = parameters.filterLive().map { value ->
                ParameterDefinition(
                    id = value.getString("id"),
                    aquariumId = value.getString("aquarium_id"),
                    parameter = BuiltInParameter.fromStorageValue(value.getString("parameter")),
                    isActive = value.getBoolean("is_active"),
                    position = value.getInt("position"),
                    unit = value.getString("unit"),
                    precision = value.getInt("precision"),
                    indicativeMinimum = value.nullableDouble("indicative_minimum"),
                    indicativeMaximum = value.nullableDouble("indicative_maximum"),
                    analysisIntervalDays = value.nullableInt("analysis_interval_days"),
                )
            },
            sessions = sessions.filterLive().map { it.toSession() },
            measurements = measurements.filterLive().map { it.toMeasurement() },
            maintenanceActions = actions.filterLive().map { it.toMaintenanceAction() },
            events = events.filterLive().map { it.toSessionEvent() },
            inhabitants = inhabitants.filterLive().map { it.toInhabitant() },
            tasks = tasks.filterLive().map { it.toTask() },
            taskOccurrences = taskOccurrences.filterLive().map { it.toTaskOccurrence() },
            ),
            versions = buildList {
                addAll(aquariums.toVersions(SyncEntityType.AQUARIUM))
                addAll(parameters.toVersions(SyncEntityType.PARAMETER_DEFINITION))
                addAll(sessions.toVersions(SyncEntityType.SESSION))
                addAll(measurements.toVersions(SyncEntityType.MEASUREMENT))
                addAll(actions.toVersions(SyncEntityType.MAINTENANCE_ACTION))
                addAll(events.toVersions(SyncEntityType.EVENT))
                addAll(inhabitants.toVersions(SyncEntityType.INHABITANT))
                addAll(tasks.toVersions(SyncEntityType.TASK))
                addAll(taskOccurrences.toVersions(SyncEntityType.TASK_OCCURRENCE))
            },
            participants = participants,
        )
    }

    private fun pullParticipants(session: SyncSession): List<AquariumParticipant> {
        val members = get("aquarium_members", session.accessToken, select = "aquarium_id,account_id,role", key = MEMBER_KEY)
        // Names only matter once someone else is there: an account that shares nothing makes no extra request.
        val names = if (members.all { it.getString("account_id") == session.accountId }) {
            emptyMap()
        } else {
            get("profiles", session.accessToken, select = "account_id,display_name", key = listOf("account_id"))
                .associate { it.getString("account_id") to it.getString("display_name") }
        }
        return members.map { it.toParticipant(names) }
    }

    /** PostgREST caps a response at its max_rows (1000), so a table is read page by page, in the order of its [key]. */
    private fun get(
        table: String,
        accessToken: String,
        select: String = "*",
        key: List<String> = listOf("id"),
    ): List<JSONObject> =
        readAllPages(PULL_PAGE_SIZE) { offset ->
            val values = JSONArray(
                request(
                    path = "/rest/v1/$table?select=$select&order=${key.joinToString(",")}&limit=$PULL_PAGE_SIZE&offset=$offset",
                    method = "GET",
                    accessToken = accessToken,
                ),
            )
            List(values.length()) { index -> values.getJSONObject(index) }
        }.distinctBy { row -> key.map(row::getString) }

    private fun request(
        path: String,
        method: String,
        accessToken: String,
        body: String? = null,
        prefer: String? = null,
    ): String {
        val connection = URL("${configuration.projectUrl}$path").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = method
            connection.connectTimeout = 20_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("apikey", configuration.anonymousKey)
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            prefer?.let { connection.setRequestProperty("Prefer", it) }
            if (body != null) {
                connection.setRequestProperty("Content-Type", "application/json")
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            val response = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (status == HttpURLConnection.HTTP_UNAUTHORIZED) throw CloudAuthenticationExpiredException()
            if (status == HttpURLConnection.HTTP_CONFLICT) {
                throw SyncConflictException("Supabase rejected a concurrent write (HTTP $status)")
            }
            if (status !in 200..299) throw SyncServerException("Supabase sync failed (HTTP $status)", status)
            response
        } catch (network: IOException) {
            throw SyncNetworkException(network.message?.take(160) ?: "Network request failed")
        } finally {
            connection.disconnect()
        }
    }
}

private const val PULL_PAGE_SIZE = 500
private val MEMBER_KEY = listOf("aquarium_id", "account_id")

/** Reads pages until a short one. A row inserted meanwhile can shift a page, so the caller removes duplicates. */
internal fun <T> readAllPages(pageSize: Int, readPage: (offset: Int) -> List<T>): List<T> = buildList {
    do {
        val page = readPage(size)
        addAll(page)
    } while (page.size >= pageSize)
}

/**
 * The latest operation per entity, ordered by when the entity was first touched: a later update must not
 * move an Aquarium's insert after the rows that reference it.
 */
internal fun List<SyncOperation>.inPushOrder(): List<SyncOperation> =
    groupBy { it.entityType to it.entityId }.values
        .sortedBy { operations -> operations.minOf { it.id } }
        .map { operations -> operations.maxBy { it.id } }

class AquaLogSyncWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val application = applicationContext as AquaLogApplication
        ScheduledSyncExecution(
            coordinator = application.syncCoordinator,
            scheduler = AndroidSyncWorkScheduler(applicationContext),
            currentTimeMillis = System::currentTimeMillis,
        ).runOnce()
        // Occurrences another device created or resolved: their reminders follow without waiting for the app to open.
        runCatching {
            application.taskReminderScheduler.reconcile(application.aquariumRepository.observePendingTaskOccurrences().first())
        }
        return Result.success()
    }
}

class AquaLogSyncDeadlineWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        AndroidSyncScheduler.appendDrain(applicationContext)
        return Result.success()
    }
}

private class AndroidSyncWorkScheduler(
    private val context: Context,
) : SyncWorkScheduler {
    override fun appendImmediate() = AndroidSyncScheduler.appendDrain(context)

    override fun replaceDeadline(deadlineEpochMillis: Long) =
        AndroidSyncScheduler.replaceDeadline(context, deadlineEpochMillis)

    override fun cancelDeadline() = AndroidSyncScheduler.cancelDeadline(context)
}

object AndroidSyncScheduler {
    private const val drainWorkName = "aqualog-entity-sync-drain"
    private const val deadlineWorkName = "aqualog-entity-sync-deadline"

    fun requestImmediate(context: Context) {
        cancelDeadline(context)
        appendDrain(context)
    }

    internal fun appendDrain(context: Context) {
        val request = OneTimeWorkRequestBuilder<AquaLogSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(drainWorkName, ExistingWorkPolicy.APPEND, request)
    }

    internal fun replaceDeadline(context: Context, deadlineEpochMillis: Long) {
        val delayMillis = (deadlineEpochMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<AquaLogSyncDeadlineWorker>()
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(deadlineWorkName, ExistingWorkPolicy.REPLACE, request)
    }

    internal fun cancelDeadline(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(deadlineWorkName)
    }
}

// Pulled rows: created_by, pro_covered and whose Aquarium it is are the server's, never pushed back. A missing key (a server from before
// shared Aquariums) reads as null or false, like a null.

/** [accountId] is the signed-in account: the Aquarium of anyone else is one it is a Member of. */
internal fun JSONObject.toAquarium(accountId: String) = Aquarium(
    id = getString("id"),
    name = getString("name"),
    volume = getDouble("volume"),
    volumeUnit = VolumeUnit.fromStorageValue(getString("volume_unit")),
    createdAtEpochMillis = getLong("created_at_epoch_millis"),
    profile = AquariumProfile.fromStorageValue(getString("profile")),
    isArchived = optBoolean("is_archived", false),
    proCovered = !isNull("pro_covered") && getBoolean("pro_covered"),
    isMember = getString("account_id") != accountId,
)

internal fun JSONObject.toParticipant(names: Map<String, String>) = AquariumParticipant(
    aquariumId = getString("aquarium_id"),
    accountId = getString("account_id"),
    isOwner = getString("role") == "owner",
    displayName = names[getString("account_id")],
)

internal fun JSONObject.toSession() = Session(
    id = getString("id"),
    aquariumId = getString("aquarium_id"),
    occurredAtEpochMillis = getLong("occurred_at_epoch_millis"),
    createdAtEpochMillis = getLong("created_at_epoch_millis"),
    createdBy = nullableString("created_by"),
)

internal fun JSONObject.toMeasurement() = Measurement(
    id = getString("id"),
    sessionId = getString("session_id"),
    parameterDefinitionId = getString("parameter_definition_id"),
    value = getDouble("value"),
    createdBy = nullableString("created_by"),
)

internal fun JSONObject.toMaintenanceAction() = MaintenanceAction(
    id = getString("id"),
    sessionId = getString("session_id"),
    type = MaintenanceActionType.fromStorageValue(getString("type")),
    quantity = nullableDouble("quantity"),
    unit = nullableString("unit"),
    product = nullableString("product"),
    createdBy = nullableString("created_by"),
)

internal fun JSONObject.toSessionEvent() = SessionEvent(
    id = getString("id"),
    sessionId = getString("session_id"),
    type = EventType.fromStorageValue(getString("type")),
    note = getString("note"),
    createdBy = nullableString("created_by"),
)

internal fun Aquarium.toRemoteJson(accountId: String) = JSONObject()
    .put("id", id).put("account_id", accountId).put("name", name).put("volume", volume)
    .put("volume_unit", volumeUnit.storageValue).put("created_at_epoch_millis", createdAtEpochMillis)
    .put("profile", profile.storageValue).put("is_archived", isArchived)

private fun ParameterDefinition.toRemoteJson(accountId: String) = JSONObject()
    .put("id", id).put("account_id", accountId).put("aquarium_id", aquariumId)
    .put("parameter", parameter.storageValue).put("is_active", isActive).put("position", position)
    .put("unit", unit).put("precision", precision).putNullable("indicative_minimum", indicativeMinimum)
    .putNullable("indicative_maximum", indicativeMaximum).putNullable("analysis_interval_days", analysisIntervalDays)

internal fun Session.toRemoteJson(accountId: String) = JSONObject()
    .put("id", id).put("account_id", accountId).put("aquarium_id", aquariumId)
    .put("occurred_at_epoch_millis", occurredAtEpochMillis).put("created_at_epoch_millis", createdAtEpochMillis)

internal fun Measurement.toRemoteJson(accountId: String) = JSONObject()
    .put("id", id).put("account_id", accountId).put("session_id", sessionId)
    .put("parameter_definition_id", parameterDefinitionId).put("value", value)

internal fun MaintenanceAction.toRemoteJson(accountId: String) = JSONObject()
    .put("id", id).put("account_id", accountId).put("session_id", sessionId).put("type", type.storageValue)
    .putNullable("quantity", quantity).putNullable("unit", unit).putNullable("product", product)

internal fun SessionEvent.toRemoteJson(accountId: String) = JSONObject()
    .put("id", id).put("account_id", accountId).put("session_id", sessionId)
    .put("type", type.storageValue).put("note", note)

internal fun Inhabitant.toRemoteJson(accountId: String) = JSONObject()
    .put("id", id).put("account_id", accountId).put("aquarium_id", aquariumId)
    .putNullable("species_id", speciesId).putNullable("custom_name", customName).put("family", family.name)
    .put("count", count).put("added_at_epoch_millis", addedAtEpochMillis)
    .putNullable("removed_at_epoch_millis", removedAtEpochMillis)

/** A family this build does not know (written by a newer one) is skipped, row and version, until an update knows it. */
internal fun List<JSONObject>.withKnownFamily() =
    filter { row -> DrawingFamily.entries.any { it.name == row.optString("family") } }

internal fun JSONObject.toInhabitant() = Inhabitant(
    id = getString("id"),
    aquariumId = getString("aquarium_id"),
    speciesId = nullableString("species_id"),
    customName = nullableString("custom_name"),
    family = DrawingFamily.valueOf(getString("family")),
    count = getInt("count"),
    addedAtEpochMillis = getLong("added_at_epoch_millis"),
    removedAtEpochMillis = if (isNull("removed_at_epoch_millis")) null else getLong("removed_at_epoch_millis"),
)

internal fun AquariumTask.toRemoteJson(accountId: String) = JSONObject()
    .put("id", id).put("account_id", accountId).put("aquarium_id", aquariumId).put("title", title)
    .put("recurrence", recurrence.storageValue).put("monthly_anchor_day", monthlyAnchorDay)
    .putNullable("maintenance_action_type", maintenanceActionType?.storageValue)
    .putNullable("interval_days", intervalDays).put("counts_from", countsFrom.storageValue)

internal fun TaskOccurrence.toRemoteJson(accountId: String) = JSONObject()
    .put("id", id).put("account_id", accountId).put("task_id", taskId).put("aquarium_id", aquariumId)
    .put("title", title).put("due_year", dueDate.year).put("due_month", dueDate.month).put("due_day", dueDate.day)
    .putNullable("minute_of_day", minuteOfDay).put("time_zone_id", timeZoneId)
    .putNullable("resolution", resolution?.storageValue)
    .putNullable("resolved_at_epoch_millis", resolvedAtEpochMillis)
    .putNullable("maintenance_action_type", maintenanceActionType?.storageValue)

/** A recurrence, resolution or action a newer build wrote is skipped, row and version, until an update knows it. */
internal fun List<JSONObject>.withKnownTaskValues() = filter { row ->
    fun known(name: String, values: List<String>) = row.isNull(name) || row.optString(name) in values
    known("recurrence", TaskRecurrence.entries.map { it.storageValue }) &&
        known("counts_from", TaskCountsFrom.entries.map { it.storageValue }) &&
        known("resolution", TaskResolution.entries.map { it.storageValue }) &&
        known("maintenance_action_type", MaintenanceActionType.entries.map { it.storageValue })
}

internal fun JSONObject.toTask() = AquariumTask(
    id = getString("id"),
    aquariumId = getString("aquarium_id"),
    title = getString("title"),
    recurrence = TaskRecurrence.fromStorageValue(getString("recurrence")),
    monthlyAnchorDay = getInt("monthly_anchor_day"),
    maintenanceActionType = nullableString("maintenance_action_type")?.let(MaintenanceActionType::fromStorageValue),
    intervalDays = nullableInt("interval_days"),
    // A server from before « counts from » sends none: the fixed rhythm every Task had then.
    countsFrom = nullableString("counts_from")?.let(TaskCountsFrom::fromStorageValue) ?: TaskCountsFrom.DUE_DATE,
    createdBy = nullableString("created_by"),
)

internal fun JSONObject.toTaskOccurrence() = TaskOccurrence(
    id = getString("id"),
    taskId = getString("task_id"),
    aquariumId = getString("aquarium_id"),
    title = getString("title"),
    dueDate = TaskDate(getInt("due_year"), getInt("due_month"), getInt("due_day")),
    minuteOfDay = nullableInt("minute_of_day"),
    timeZoneId = getString("time_zone_id"),
    resolution = nullableString("resolution")?.let(TaskResolution::fromStorageValue),
    resolvedAtEpochMillis = if (isNull("resolved_at_epoch_millis")) null else getLong("resolved_at_epoch_millis"),
    maintenanceActionType = nullableString("maintenance_action_type")?.let(MaintenanceActionType::fromStorageValue),
    createdBy = nullableString("created_by"),
)

private fun JSONObject.putNullable(name: String, value: Any?): JSONObject = put(name, value ?: JSONObject.NULL)
private fun JSONObject.nullableDouble(name: String): Double? = if (isNull(name)) null else getDouble(name)
// isNull is also true for a missing key, so rows from a server without the column read as null.
private fun JSONObject.nullableInt(name: String): Int? = if (isNull(name)) null else getInt(name)
private fun JSONObject.nullableString(name: String): String? = if (isNull(name)) null else getString(name)

private fun List<JSONObject>.filterLive() = filter { it.isNull("deleted_at_epoch_millis") }

private fun List<JSONObject>.toVersions(entityType: SyncEntityType) = map { value ->
    RemoteEntityVersion(
        entityType = entityType,
        entityId = value.getString("id"),
        serverVersion = value.getLong("server_version"),
        serverUpdatedAtEpochMillis = value.getLong("server_updated_at_epoch_millis"),
        deletedAtEpochMillis = if (value.isNull("deleted_at_epoch_millis")) {
            null
        } else {
            value.getLong("deleted_at_epoch_millis")
        },
    )
}
