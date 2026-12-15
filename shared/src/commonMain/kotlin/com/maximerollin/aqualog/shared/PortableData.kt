package com.maximerollin.aqualog.shared

import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

const val PORTABLE_DATA_FORMAT_VERSION = 1
const val PORTABLE_DATA_DUPLICATE_STRATEGY = "replace_local_portable_data"

enum class PortableDuplicateStrategy {
    REPLACE_LOCAL_PORTABLE_DATA,
}

enum class PortableImportRejection {
    INVALID_FORMAT,
    UNSUPPORTED_VERSION,
    INVALID_DATA,
    ACCOUNT_LINKED,
    IMPORT_FAILED,
}

enum class PortableImportProblem(val safeExplanation: String) {
    INVALID_DOCUMENT("The selected file is not a complete Aquagenda JSON export."),
    MISSING_VERSION("The selected file has no numeric format version."),
    UNSUPPORTED_VERSION("This Aquagenda export version is not supported."),
    SCHEMA_MISMATCH("The selected file does not match its Aquagenda format version."),
    UNSUPPORTED_DUPLICATE_STRATEGY("The export uses an unsupported duplicate strategy."),
    DUPLICATE_IDENTIFIERS("Stable identifiers must be non-empty and unique."),
    INVALID_AQUARIUMS("An Aquarium record is invalid."),
    INVALID_PHOTO("An Aquarium photo in the selected file is not a readable JPEG."),
    INVALID_PARAMETERS("Parameters are incomplete, unordered, inactive, or reference a missing Aquarium."),
    INVALID_SESSIONS("A Session is empty, duplicated, or references a missing Aquarium."),
    INVALID_MEASUREMENTS("A Measurement is invalid or has broken Session and Parameter relations."),
    INVALID_ACTIONS("A maintenance Action is invalid or references a missing Session."),
    INVALID_EVENTS("An Event is invalid or references a missing Session."),
    INVALID_TASKS("A Task is invalid or references a missing Aquarium."),
    INVALID_OCCURRENCES("A Task Occurrence is invalid, duplicated, or has broken relations."),
    INVALID_INHABITANTS("An inhabitant is invalid or references a missing Aquarium."),
    ACCOUNT_LINKED("Disconnect the linked account before restoring a portable local copy."),
    DATABASE_WRITE_FAILED("The local copy could not be replaced; no imported data was kept."),
}

sealed interface PortableImportResult {
    data class Imported(
        val duplicateStrategy: PortableDuplicateStrategy,
    ) : PortableImportResult

    data class Rejected(
        val reason: PortableImportRejection,
        val problem: PortableImportProblem,
        val explanation: String = problem.safeExplanation,
    ) : PortableImportResult
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PortableDataDocument(
    @Required
    val formatVersion: Int = PORTABLE_DATA_FORMAT_VERSION,
    @Required
    val duplicateStrategy: String = PORTABLE_DATA_DUPLICATE_STRATEGY,
    @Required
    val aquariums: List<PortableAquarium> = emptyList(),
    @Required
    val parameterDefinitions: List<PortableParameterDefinition> = emptyList(),
    @Required
    val sessions: List<PortableSession> = emptyList(),
    @Required
    val measurements: List<PortableMeasurement> = emptyList(),
    @Required
    val maintenanceActions: List<PortableMaintenanceAction> = emptyList(),
    @Required
    val events: List<PortableEvent> = emptyList(),
    @Required
    val tasks: List<PortableTask> = emptyList(),
    @Required
    val taskOccurrences: List<PortableTaskOccurrence> = emptyList(),
    // Not @Required: files exported before inhabitants existed import with none.
    val inhabitants: List<PortableInhabitant> = emptyList(),
)

@Serializable
data class PortableInhabitant(
    val id: String,
    val aquariumId: String,
    val speciesId: String?,
    val customName: String?,
    val family: String,
    val count: Int,
    val addedAtEpochMillis: Long,
    val removedAtEpochMillis: Long?,
)

@Serializable
data class PortableAquarium(
    val id: String,
    val name: String,
    val volume: Double,
    val volumeUnit: String,
    val createdAtEpochMillis: Long,
    val profile: String,
    val isArchived: Boolean = false,
    val photoJpegBase64: String? = null,
)

@Serializable
data class PortableParameterDefinition(
    val id: String,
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

@Serializable
data class PortableSession(
    val id: String,
    val aquariumId: String,
    val occurredAtEpochMillis: Long,
    val createdAtEpochMillis: Long,
    val idempotencyKey: String,
)

@Serializable
data class PortableMeasurement(
    val id: String,
    val sessionId: String,
    val parameterDefinitionId: String,
    val value: Double,
)

@Serializable
data class PortableMaintenanceAction(
    val id: String,
    val sessionId: String,
    val type: String,
    val quantity: Double?,
    val unit: String?,
    val product: String?,
)

@Serializable
data class PortableEvent(
    val id: String,
    val sessionId: String,
    val type: String,
    val note: String,
)

@Serializable
data class PortableTask(
    val id: String,
    val aquariumId: String,
    val title: String,
    val recurrence: String,
    val monthlyAnchorDay: Int,
    val maintenanceActionType: String? = null,
    val intervalDays: Int? = null,
    val countsFrom: String = TaskCountsFrom.DUE_DATE.storageValue,
)

@Serializable
data class PortableTaskOccurrence(
    val id: String,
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
)

/** With a null [photoStore], export omits photos and import ignores them. */
@OptIn(ExperimentalEncodingApi::class)
class PortableDataService(
    database: AquaLogDatabase,
    private val photoStore: AquariumPhotoStore? = null,
) {
    private val portableDataDao = database.portableDataDao()

    suspend fun export(): String {
        val snapshot = portableDataDao.snapshot()
        val document = snapshot.toDocument()
        val store = photoStore ?: return PORTABLE_JSON.encodeToString(document)
        val photos = snapshot.aquariums.mapNotNull { aquarium ->
            val photoId = aquarium.photoId ?: return@mapNotNull null
            store.read(photoId)?.let { aquarium.id to Base64.Default.encode(it) }
        }.toMap()
        return PORTABLE_JSON.encodeToString(
            document.copy(aquariums = document.aquariums.map { it.copy(photoJpegBase64 = photos[it.id]) }),
        )
    }

    suspend fun importData(payload: String): PortableImportResult {
        val document = when (val decoded = decodeAndMigrate(payload)) {
            is PortableDecodeResult.Accepted -> decoded.document
            is PortableDecodeResult.Rejected -> return PortableImportResult.Rejected(
                reason = decoded.reason,
                problem = decoded.problem,
            )
        }
        document.validationProblem()?.let { problem ->
            return PortableImportResult.Rejected(
                reason = PortableImportRejection.INVALID_DATA,
                problem = problem,
            )
        }
        val writtenIds = mutableMapOf<String, String>()
        var imported = false
        return try {
            photoStore?.let { store ->
                document.aquariums.forEach { aquarium ->
                    val photo = aquarium.photoJpegBase64 ?: return@forEach
                    val photoId = UUID.randomUUID().toString()
                    store.write(photoId, Base64.Default.decode(photo))
                    writtenIds[aquarium.id] = photoId
                }
            }
            imported = portableDataDao.replaceAll(document.toSnapshot(writtenIds))
            if (imported) {
                photoStore?.retainOnly(writtenIds.values.toSet())
                PortableImportResult.Imported(PortableDuplicateStrategy.REPLACE_LOCAL_PORTABLE_DATA)
            } else {
                deleteWritten(writtenIds.values)
                PortableImportResult.Rejected(
                    reason = PortableImportRejection.ACCOUNT_LINKED,
                    problem = PortableImportProblem.ACCOUNT_LINKED,
                )
            }
        } catch (cancelled: CancellationException) {
            if (!imported) withContext(NonCancellable) { deleteWritten(writtenIds.values) }
            throw cancelled
        } catch (_: Exception) {
            if (!imported) deleteWritten(writtenIds.values)
            PortableImportResult.Rejected(
                reason = PortableImportRejection.IMPORT_FAILED,
                problem = PortableImportProblem.DATABASE_WRITE_FAILED,
            )
        }
    }

    private suspend fun deleteWritten(photoIds: Collection<String>) {
        photoIds.forEach { runCatching { photoStore?.delete(it) } }
    }
}

@OptIn(ExperimentalSerializationApi::class)
private val PORTABLE_JSON = Json {
    encodeDefaults = true
    explicitNulls = true
    prettyPrint = true
    prettyPrintIndent = "    "
}

private sealed interface PortableDecodeResult {
    data class Accepted(val document: PortableDataDocument) : PortableDecodeResult
    data class Rejected(
        val reason: PortableImportRejection,
        val problem: PortableImportProblem,
    ) : PortableDecodeResult
}

private fun decodeAndMigrate(payload: String): PortableDecodeResult {
    val root = try {
        PORTABLE_JSON.parseToJsonElement(payload).jsonObject
    } catch (_: Exception) {
        return PortableDecodeResult.Rejected(
            PortableImportRejection.INVALID_FORMAT,
            PortableImportProblem.INVALID_DOCUMENT,
        )
    }
    val versionPrimitive = root["formatVersion"] as? JsonPrimitive
    val version = versionPrimitive?.takeUnless { it.isString }?.intOrNull
        ?: return PortableDecodeResult.Rejected(
            PortableImportRejection.INVALID_FORMAT,
            PortableImportProblem.MISSING_VERSION,
        )
    if (version != PORTABLE_DATA_FORMAT_VERSION) {
        return PortableDecodeResult.Rejected(
            PortableImportRejection.UNSUPPORTED_VERSION,
            PortableImportProblem.UNSUPPORTED_VERSION,
        )
    }
    val document = try {
        when (version) {
            1 -> PORTABLE_JSON.decodeFromString<PortableDataDocument>(payload)
            else -> error("Version was checked before migration")
        }
    } catch (_: Exception) {
        return PortableDecodeResult.Rejected(
            PortableImportRejection.INVALID_FORMAT,
            PortableImportProblem.SCHEMA_MISMATCH,
        )
    }
    return PortableDecodeResult.Accepted(document)
}

private fun PortableDataDocument.validationProblem(): PortableImportProblem? {
    if (duplicateStrategy != PORTABLE_DATA_DUPLICATE_STRATEGY) {
        return PortableImportProblem.UNSUPPORTED_DUPLICATE_STRATEGY
    }
    val idLists = listOf(
        "Aquarium" to aquariums.map(PortableAquarium::id),
        "Parameter" to parameterDefinitions.map(PortableParameterDefinition::id),
        "Session" to sessions.map(PortableSession::id),
        "Measurement" to measurements.map(PortableMeasurement::id),
        "Action" to maintenanceActions.map(PortableMaintenanceAction::id),
        "Event" to events.map(PortableEvent::id),
        "Task" to tasks.map(PortableTask::id),
        "Occurrence" to taskOccurrences.map(PortableTaskOccurrence::id),
        "Inhabitant" to inhabitants.map(PortableInhabitant::id),
    )
    idLists.firstOrNull { (_, ids) -> ids.any(String::isBlank) || ids.distinct().size != ids.size }
        ?.let { return PortableImportProblem.DUPLICATE_IDENTIFIERS }

    if (aquariums.any {
            it.name.isBlank() || !it.volume.isFinite() || it.volume <= 0.0 ||
                runCatching { VolumeUnit.fromStorageValue(it.volumeUnit) }.isFailure ||
                runCatching { AquariumProfile.fromStorageValue(it.profile) }.isFailure
        }
    ) {
        return PortableImportProblem.INVALID_AQUARIUMS
    }
    if (aquariums.any { it.photoJpegBase64?.isReadableJpeg() == false }) return PortableImportProblem.INVALID_PHOTO
    val aquariumsById = aquariums.associateBy(PortableAquarium::id)
    if (parameterDefinitions.any {
            it.aquariumId !in aquariumsById || it.unit.isBlank() || it.position < 0 || it.precision !in 0..3 ||
                it.indicativeMinimum?.isFinite() == false || it.indicativeMaximum?.isFinite() == false ||
                it.indicativeMinimum != null && it.indicativeMaximum != null &&
                it.indicativeMinimum > it.indicativeMaximum ||
                it.analysisIntervalDays?.let { days -> days <= 0 } == true ||
                runCatching { BuiltInParameter.fromStorageValue(it.parameter) }.isFailure
        }
    ) {
        return PortableImportProblem.INVALID_PARAMETERS
    }
    if (parameterDefinitions.hasDuplicateBy { it.aquariumId to it.parameter }) {
        return PortableImportProblem.INVALID_PARAMETERS
    }
    val expectedParameters = BuiltInParameter.entries.map(BuiltInParameter::storageValue).toSet()
    if (aquariums.any { aquarium ->
            val definitions = parameterDefinitions.filter { it.aquariumId == aquarium.id }
            definitions.map(PortableParameterDefinition::parameter).toSet() != expectedParameters ||
                definitions.map(PortableParameterDefinition::position).toSet() != definitions.indices.toSet() ||
                definitions.none(PortableParameterDefinition::isActive)
        }
    ) {
        return PortableImportProblem.INVALID_PARAMETERS
    }
    if (sessions.any {
            it.aquariumId !in aquariumsById || it.idempotencyKey.isBlank()
        } || sessions.hasDuplicateBy(PortableSession::idempotencyKey)
    ) {
        return PortableImportProblem.INVALID_SESSIONS
    }
    val sessionsById = sessions.associateBy(PortableSession::id)
    val parametersById = parameterDefinitions.associateBy(PortableParameterDefinition::id)
    // A Parameter can be disabled after a Measurement was recorded. Preserve that valid history;
    // only the stable relation to a Parameter in the Session's Aquarium is required here.
    if (measurements.any { measurement ->
            val session = sessionsById[measurement.sessionId]
            val parameter = parametersById[measurement.parameterDefinitionId]
            !measurement.value.isFinite() || session == null || parameter == null ||
                session.aquariumId != parameter.aquariumId
        }
    ) {
        return PortableImportProblem.INVALID_MEASUREMENTS
    }
    if (maintenanceActions.any {
            it.sessionId !in sessionsById || it.quantity?.isFinite() == false ||
                runCatching { MaintenanceActionType.fromStorageValue(it.type) }.isFailure
        }
    ) {
        return PortableImportProblem.INVALID_ACTIONS
    }
    if (events.any {
            it.sessionId !in sessionsById || it.note.isBlank() ||
                runCatching { EventType.fromStorageValue(it.type) }.isFailure
        }
    ) {
        return PortableImportProblem.INVALID_EVENTS
    }
    val sessionsWithContent = buildSet {
        measurements.mapTo(this, PortableMeasurement::sessionId)
        maintenanceActions.mapTo(this, PortableMaintenanceAction::sessionId)
        events.mapTo(this, PortableEvent::sessionId)
    }
    if (sessions.any { it.id !in sessionsWithContent }) {
        return PortableImportProblem.INVALID_SESSIONS
    }
    if (tasks.any {
            it.aquariumId !in aquariumsById || it.title.isBlank() || it.monthlyAnchorDay !in 1..31 ||
                runCatching { requireValidInterval(TaskRecurrence.fromStorageValue(it.recurrence), it.intervalDays) }.isFailure ||
                runCatching { TaskCountsFrom.fromStorageValue(it.countsFrom) }.isFailure ||
                !it.maintenanceActionType.isKnownActionType()
        }
    ) {
        return PortableImportProblem.INVALID_TASKS
    }
    val tasksById = tasks.associateBy(PortableTask::id)
    if (taskOccurrences.any { occurrence ->
            val task = tasksById[occurrence.taskId]
            task == null || occurrence.aquariumId != task.aquariumId || occurrence.title.isBlank() ||
                occurrence.dueMinuteOfDay !in -1 until 24 * 60 || occurrence.timeZoneId.isBlank() ||
                runCatching { TaskDate(occurrence.dueYear, occurrence.dueMonth, occurrence.dueDay) }.isFailure ||
                occurrence.resolution?.let { runCatching { TaskResolution.fromStorageValue(it) }.isFailure } == true ||
                (occurrence.resolution == null) != (occurrence.resolvedAtEpochMillis == null) ||
                !occurrence.maintenanceActionType.isKnownActionType()
        }
    ) {
        return PortableImportProblem.INVALID_OCCURRENCES
    }
    if (taskOccurrences.hasDuplicateBy {
            listOf(it.taskId, it.dueYear, it.dueMonth, it.dueDay, it.dueMinuteOfDay, it.timeZoneId)
        }
    ) {
        return PortableImportProblem.INVALID_OCCURRENCES
    }
    if (inhabitants.any {
            it.aquariumId !in aquariumsById || it.count < 1 ||
                runCatching { DrawingFamily.valueOf(it.family) }.isFailure ||
                it.speciesId?.isBlank() == true || it.speciesId == null && it.customName.isNullOrBlank() ||
                it.removedAtEpochMillis?.let { removed -> removed < it.addedAtEpochMillis } == true
        }
    ) {
        return PortableImportProblem.INVALID_INHABITANTS
    }
    return null
}

// The aquarium-photos bucket limit: a bigger photo would be rejected by Storage on every sync.
private const val MAX_PHOTO_BYTES = 1_048_576

@OptIn(ExperimentalEncodingApi::class)
private fun String.isReadableJpeg(): Boolean {
    if (length > MAX_PHOTO_BYTES * 4 / 3 + 4) return false
    val bytes = runCatching { Base64.Default.decode(this) }.getOrNull() ?: return false
    return bytes.size <= MAX_PHOTO_BYTES && bytes.size >= 3 &&
        bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
}

private fun String?.isKnownActionType() =
    this == null || runCatching { MaintenanceActionType.fromStorageValue(this) }.isSuccess

private fun <T, K> List<T>.hasDuplicateBy(selector: (T) -> K): Boolean {
    val values = map(selector)
    return values.distinct().size != values.size
}

private fun PortableDatabaseSnapshot.toDocument() = PortableDataDocument(
    aquariums = aquariums.map { it.toPortable() }.sortedBy(PortableAquarium::id),
    parameterDefinitions = parameterDefinitions.map { it.toPortable() }.sortedBy(PortableParameterDefinition::id),
    sessions = sessions.map { it.toPortable() }.sortedBy(PortableSession::id),
    measurements = measurements.map { it.toPortable() }.sortedBy(PortableMeasurement::id),
    maintenanceActions = maintenanceActions.map { it.toPortable() }.sortedBy(PortableMaintenanceAction::id),
    events = events.map { it.toPortable() }.sortedBy(PortableEvent::id),
    tasks = tasks.map { it.toPortable() }.sortedBy(PortableTask::id),
    taskOccurrences = taskOccurrences.map { it.toPortable() }.sortedBy(PortableTaskOccurrence::id),
    inhabitants = inhabitants.map { it.toPortable() }.sortedBy(PortableInhabitant::id),
)

private fun PortableDataDocument.toSnapshot(photoIds: Map<String, String>) = PortableDatabaseSnapshot(
    aquariums = aquariums.map { it.toEntity(photoIds[it.id]) },
    parameterDefinitions = parameterDefinitions.map(PortableParameterDefinition::toEntity),
    sessions = sessions.map(PortableSession::toEntity),
    measurements = measurements.map(PortableMeasurement::toEntity),
    maintenanceActions = maintenanceActions.map(PortableMaintenanceAction::toEntity),
    events = events.map(PortableEvent::toEntity),
    tasks = tasks.map(PortableTask::toEntity),
    taskOccurrences = taskOccurrences.map(PortableTaskOccurrence::toEntity),
    inhabitants = inhabitants.map(PortableInhabitant::toEntity),
)

// Shared-Aquarium fields stay out of the file, and import as unknown: proCovered is the server's verdict on the owner's
// Pro (a file must not grant it), and createdBy holds other accounts' ids that the server sets again when rows are pushed.
private fun AquariumEntity.toPortable() = PortableAquarium(
    id,
    name,
    volume,
    volumeUnit,
    createdAtEpochMillis,
    profile,
    isArchived,
)

private fun PortableAquarium.toEntity(photoId: String?) = AquariumEntity(
    id,
    name,
    volume,
    volumeUnit,
    createdAtEpochMillis,
    profile,
    isArchived,
    photoId,
)

private fun ParameterDefinitionEntity.toPortable() = PortableParameterDefinition(
    id,
    aquariumId,
    parameter,
    isActive,
    position,
    unit,
    precision,
    indicativeMinimum,
    indicativeMaximum,
    analysisIntervalDays,
)

private fun PortableParameterDefinition.toEntity() = ParameterDefinitionEntity(
    id,
    aquariumId,
    parameter,
    isActive,
    position,
    unit,
    precision,
    indicativeMinimum,
    indicativeMaximum,
    analysisIntervalDays,
)

private fun SessionEntity.toPortable() = PortableSession(
    id,
    aquariumId,
    occurredAtEpochMillis,
    createdAtEpochMillis,
    idempotencyKey,
)

private fun PortableSession.toEntity() = SessionEntity(
    id,
    aquariumId,
    occurredAtEpochMillis,
    createdAtEpochMillis,
    idempotencyKey,
)

private fun MeasurementEntity.toPortable() = PortableMeasurement(id, sessionId, parameterDefinitionId, value)

private fun PortableMeasurement.toEntity() = MeasurementEntity(id, sessionId, parameterDefinitionId, value)

private fun MaintenanceActionEntity.toPortable() = PortableMaintenanceAction(
    id,
    sessionId,
    type,
    quantity,
    unit,
    product,
)

private fun PortableMaintenanceAction.toEntity() = MaintenanceActionEntity(
    id,
    sessionId,
    type,
    quantity,
    unit,
    product,
)

private fun SessionEventEntity.toPortable() = PortableEvent(id, sessionId, type, note)

private fun PortableEvent.toEntity() = SessionEventEntity(id, sessionId, type, note)

private fun TaskEntity.toPortable() =
    PortableTask(id, aquariumId, title, recurrence, monthlyAnchorDay, maintenanceActionType, intervalDays, countsFrom)

private fun PortableTask.toEntity() =
    TaskEntity(id, aquariumId, title, recurrence, monthlyAnchorDay, maintenanceActionType, intervalDays, countsFrom)

private fun TaskOccurrenceEntity.toPortable() = PortableTaskOccurrence(
    id,
    taskId,
    aquariumId,
    title,
    dueYear,
    dueMonth,
    dueDay,
    dueMinuteOfDay,
    timeZoneId,
    resolution,
    resolvedAtEpochMillis,
    maintenanceActionType,
)

private fun PortableTaskOccurrence.toEntity() = TaskOccurrenceEntity(
    id,
    taskId,
    aquariumId,
    title,
    dueYear,
    dueMonth,
    dueDay,
    dueMinuteOfDay,
    timeZoneId,
    resolution,
    resolvedAtEpochMillis,
    maintenanceActionType,
)

private fun InhabitantEntity.toPortable() = PortableInhabitant(
    id, aquariumId, speciesId, customName, family, count, addedAtEpochMillis, removedAtEpochMillis,
)

private fun PortableInhabitant.toEntity() = InhabitantEntity(
    id, aquariumId, speciesId, customName?.takeIf(String::isNotBlank), family, count, addedAtEpochMillis, removedAtEpochMillis,
)
