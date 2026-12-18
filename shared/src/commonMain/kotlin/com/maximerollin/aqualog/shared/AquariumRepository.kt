package com.maximerollin.aqualog.shared

import com.maximerollin.aqualog.shared.assistance.ReadingSample
import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlin.random.Random

interface AquariumRepository {
    fun observeAquariums(includeArchived: Boolean = false): Flow<List<Aquarium>>

    fun observeCurrentAquarium(): Flow<Aquarium?>

    fun observeCurrentSetup(): Flow<AquariumSetup?>

    suspend fun createAquarium(
        name: String,
        volume: Double,
        volumeUnit: VolumeUnit,
        access: AquariumCreationAccess = AquariumCreationAccess.FREE,
    ): Aquarium

    suspend fun createConfiguredAquarium(
        name: String,
        volume: Double,
        volumeUnit: VolumeUnit,
        profile: AquariumProfile,
        parameters: List<ParameterDefinitionDraft>,
        access: AquariumCreationAccess = AquariumCreationAccess.FREE,
    ): AquariumSetup

    suspend fun selectAquarium(aquariumId: String)

    /** Who shares each Aquarium, by Aquarium id, the owner first; empty without an account. */
    fun observeParticipants(): Flow<Map<String, List<AquariumParticipant>>> = flowOf(emptyMap())

    /** Forgets an Aquarium the account just left, without waiting for the next pull. */
    suspend fun forgetSharedAquarium(aquariumId: String) = Unit

    /** Ids of the rows changed here that the server has not accepted yet: the server has not named their author. */
    fun observeChangedHereIds(): Flow<Set<String>> = flowOf(emptySet())

    /** Only the owner archives: the server keeps their choice whatever a Member sends. */
    suspend fun archiveAquarium(aquariumId: String): Aquarium

    /** Brings an archived Aquarium back; Free is refused once [FREE_AQUARIUM_LIMIT] Aquariums are in use. */
    suspend fun unarchiveAquarium(
        aquariumId: String,
        access: AquariumCreationAccess = AquariumCreationAccess.FREE,
    ): Aquarium

    suspend fun updateAquarium(aquarium: Aquarium): Aquarium

    suspend fun updateParameterDefinition(parameter: ParameterDefinition): ParameterDefinition

    /** Sets the per-Aquarium analysis rhythm of one Parameter; null means the profile default. */
    suspend fun updateAnalysisInterval(parameterDefinitionId: String, days: Int?): ParameterDefinition

    suspend fun loadRapidSessionContext(aquariumId: String): RapidSessionContext

    suspend fun saveRapidSession(input: RapidSessionInput): RecordedSession

    fun observeLatestSession(aquariumId: String): Flow<RecordedSession?>

    fun observeSession(sessionId: String): Flow<RecordedSession?>

    fun observeLatestReadings(aquariumId: String): Flow<List<LatestReading>>

    /** Every reading of the Aquarium, dated by its day in [timeZoneId], newest first. */
    fun observeReadingSamples(aquariumId: String, timeZoneId: String): Flow<List<ReadingSample>>

    /** One Aquarium with its Parameters, read once; null when it does not exist. */
    suspend fun loadSetup(aquariumId: String): AquariumSetup?

    /** Local-only: assistant card kind to the id of the Session that last dismissed it. */
    fun observeDismissals(aquariumId: String): Flow<Map<String, String>>

    suspend fun dismiss(aquariumId: String, kind: String, sessionId: String)

    suspend fun updateSession(input: SessionEditInput): RecordedSession

    suspend fun deleteSession(sessionId: String)

    fun observeTimeline(filter: TimelineFilter): Flow<List<TimelineSession>>

    /** Present inhabitant groups of an Aquarium (not removed). */
    fun observeInhabitants(aquariumId: String): Flow<List<Inhabitant>> = flowOf(emptyList())

    /** Present inhabitant groups of every Aquarium, keyed by Aquarium id; an Aquarium with none has no entry. */
    fun observePresentInhabitantsByAquarium(): Flow<Map<String, List<Inhabitant>>> = flowOf(emptyMap())

    suspend fun addInhabitant(
        aquariumId: String,
        speciesId: String?,
        customName: String?,
        family: DrawingFamily,
        count: Int,
    ): Inhabitant = error("unsupported")

    /** Removes [count] from a present group; less than its count splits it. Throws when more than present. */
    suspend fun removeInhabitants(inhabitantId: String, count: Int): Unit = error("unsupported")

    /** Every row, present or removed, of one Aquarium or of all (null). */
    fun observeInhabitantHistory(aquariumId: String?): Flow<List<Inhabitant>> = flowOf(emptyList())

    /** The adds and removals the Chronologie shows, oldest first, with the same filters as [observeTimeline]. */
    fun observeInhabitantTimeline(filter: TimelineFilter): Flow<List<TimelineInhabitantChange>> = flowOf(emptyList())

    fun observeFreeTrends(aquariumId: String, period: TrendPeriod): Flow<TrendSnapshot>

    fun observeAdvancedTrends(
        aquariumId: String,
        customWindow: TrendWindow? = null,
    ): Flow<AdvancedTrendSnapshot>

    suspend fun createTask(input: TaskInput): CreatedTask

    suspend fun resolveTaskOccurrence(input: TaskResolutionInput): TaskResolutionResult

    /** Changes the Task and its pending Occurrence together; the Occurrence keeps its id, so its reminder is replaced. */
    suspend fun updateTask(input: TaskEditInput): CreatedTask

    /** Removes the Task's pending Occurrences so it never recurs; what was already resolved stays in the history. */
    suspend fun deleteTask(taskId: String)

    /**
     * Resolves as COMPLETED every pending linked Occurrence of the Aquarium due on or before [doneOn], the day the
     * actions were done (today, or a past day for a Session dated later), plus [alsoOccurrenceId] whatever its date.
     * Each next Occurrence falls strictly after [doneOn].
     */
    suspend fun completeLinkedTasks(
        aquariumId: String,
        actionTypes: Set<MaintenanceActionType>,
        doneOn: TaskDate,
        resolvedAtEpochMillis: Long,
        alsoOccurrenceId: String? = null,
    ): List<TaskResolutionResult>

    fun observePendingTaskOccurrences(): Flow<List<TaskOccurrence>>

    fun observeResolvedTaskOccurrences(): Flow<List<TaskOccurrence>>

    /** How each Task comes back, by Task id: what an Occurrence alone does not say. */
    fun observeTaskRepeats(): Flow<Map<String, TaskRepeat>> = flowOf(emptyMap())

    /** Emits each time what a widget shows may have changed (no initial emission). */
    fun observeChanges(): Flow<Unit> = emptyFlow()
}

class RoomAquariumRepository(
    private val database: AquaLogDatabase,
    private val generateId: () -> String,
    private val currentTimeMillis: () -> Long,
    private val onSyncNeeded: () -> Unit = {},
    private val generateOperationKey: () -> String = ::randomSyncOperationKey,
) : AquariumRepository, AccountLocalDataSource, AccountControlLocalData, AccountAccessMarkerStore, SyncLocalDataSource {
    private val aquariumDao = database.aquariumDao()
    private val sessionDao = database.sessionDao()
    private val taskDao = database.taskDao()
    private val assistantDao = database.assistantDao()
    private val inhabitantDao = database.inhabitantDao()
    private val accountDao = database.accountDao()
    private val accountControlDao = database.accountControlDao()
    private val syncDao = database.syncDao()

    override fun observeAquariums(includeArchived: Boolean): Flow<List<Aquarium>> =
        aquariumDao.observeAquariums(includeArchived).map { aquariums -> aquariums.map(AquariumEntity::toDomain) }

    override fun observeCurrentAquarium(): Flow<Aquarium?> =
        aquariumDao.observeCurrent().map { it?.toDomain() }

    override fun observeCurrentSetup(): Flow<AquariumSetup?> =
        aquariumDao.observeCurrentSetup().map { it?.toDomain() }

    override fun observeChanges(): Flow<Unit> = database.invalidationTracker.createFlow(
        "aquariums", "selected_aquarium", "parameter_definitions", "sessions", "measurements", "task_occurrences", "inhabitants",
        emitInitialState = false,
    ).map { }

    override suspend fun createAquarium(
        name: String,
        volume: Double,
        volumeUnit: VolumeUnit,
        access: AquariumCreationAccess,
    ): Aquarium {
        require(name.isNotBlank()) { "Aquarium name must not be blank" }
        require(volume > 0.0 && volume.isFinite()) { "Aquarium volume must be positive" }

        val aquarium = Aquarium(
            id = generateId(),
            name = name.trim(),
            volume = volume,
            volumeUnit = volumeUnit,
            createdAtEpochMillis = currentTimeMillis(),
        )
        aquariumDao.create(
            aquarium = aquarium.toEntity(),
            syncOperation = newSyncOperation(SyncEntityType.AQUARIUM, aquarium.id),
            allowMultiple = access == AquariumCreationAccess.PRO,
        )
        onSyncNeeded()
        return aquarium
    }

    override suspend fun createConfiguredAquarium(
        name: String,
        volume: Double,
        volumeUnit: VolumeUnit,
        profile: AquariumProfile,
        parameters: List<ParameterDefinitionDraft>,
        access: AquariumCreationAccess,
    ): AquariumSetup {
        require(name.isNotBlank()) { "Aquarium name must not be blank" }
        require(volume > 0.0 && volume.isFinite()) { "Aquarium volume must be positive" }
        require(
            parameters.size == BuiltInParameter.entries.size &&
                parameters.map(ParameterDefinitionDraft::parameter).toSet() == BuiltInParameter.entries.toSet(),
        ) {
            "Every built-in Parameter must be configured exactly once"
        }
        require(parameters.map(ParameterDefinitionDraft::position).toSet() == parameters.indices.toSet()) {
            "Parameter positions must be contiguous and unique"
        }
        require(parameters.any(ParameterDefinitionDraft::isActive)) {
            "At least one Parameter must be active"
        }
        parameters.forEach { parameter ->
            require(parameter.unit.isNotBlank()) { "Parameter unit must not be blank" }
            require(parameter.precision in 0..3) { "Parameter precision must be between zero and three" }
            require(
                parameter.indicativeMinimum == null ||
                    parameter.indicativeMaximum == null ||
                    parameter.indicativeMinimum <= parameter.indicativeMaximum,
            ) { "Parameter indicative range must be ordered" }
        }

        val aquarium = Aquarium(
            id = generateId(),
            name = name.trim(),
            volume = volume,
            volumeUnit = volumeUnit,
            createdAtEpochMillis = currentTimeMillis(),
            profile = profile,
        )
        val definitions = parameters.sortedBy(ParameterDefinitionDraft::position).map { draft ->
            ParameterDefinition(
                id = generateId(),
                aquariumId = aquarium.id,
                parameter = draft.parameter,
                isActive = draft.isActive,
                position = draft.position,
                unit = draft.unit.trim(),
                precision = draft.precision,
                indicativeMinimum = draft.indicativeMinimum,
                indicativeMaximum = draft.indicativeMaximum,
            )
        }
        aquariumDao.createConfigured(
            aquarium = aquarium.toEntity(),
            parameters = definitions.map(ParameterDefinition::toEntity),
            syncOperations = listOf(newSyncOperation(SyncEntityType.AQUARIUM, aquarium.id)) +
                definitions.map { newSyncOperation(SyncEntityType.PARAMETER_DEFINITION, it.id) },
            allowMultiple = access == AquariumCreationAccess.PRO,
        )
        onSyncNeeded()
        return AquariumSetup(aquarium, definitions)
    }

    override suspend fun selectAquarium(aquariumId: String) {
        aquariumDao.selectAquarium(aquariumId)
    }

    override fun observeParticipants(): Flow<Map<String, List<AquariumParticipant>>> =
        aquariumDao.observeParticipants().map { participants ->
            participants.map { AquariumParticipant(it.aquariumId, it.accountId, it.isOwner, it.displayName) }
                .groupBy(AquariumParticipant::aquariumId)
        }

    override fun observeChangedHereIds(): Flow<Set<String>> = syncDao.observePendingEntityIds().map { it.toSet() }

    override suspend fun forgetSharedAquarium(aquariumId: String) {
        if (aquariumDao.getSetup(aquariumId)?.aquarium?.isMember == true) syncDao.removeAquariums(listOf(aquariumId))
    }

    override suspend fun archiveAquarium(aquariumId: String): Aquarium {
        val existing = requireNotNull(aquariumDao.getSetup(aquariumId)) { "Aquarium does not exist" }.aquarium.toDomain()
        require(!existing.isMember) { "A Member cannot archive a shared Aquarium" }
        val archived = existing.copy(isArchived = true)
        aquariumDao.updateAquarium(
            archived.toEntity(),
            newSyncOperation(SyncEntityType.AQUARIUM, archived.id),
        )
        onSyncNeeded()
        return archived
    }

    override suspend fun unarchiveAquarium(aquariumId: String, access: AquariumCreationAccess): Aquarium {
        val existing = requireNotNull(aquariumDao.getSetup(aquariumId)) { "Aquarium does not exist" }.aquarium.toDomain()
        if (!existing.isArchived) return existing
        if (access == AquariumCreationAccess.FREE && aquariumDao.activeAquariumCount() >= FREE_AQUARIUM_LIMIT) {
            throw FreeAquariumLimitReached()
        }
        val restored = existing.copy(isArchived = false)
        aquariumDao.updateAquarium(restored.toEntity(), newSyncOperation(SyncEntityType.AQUARIUM, restored.id))
        onSyncNeeded()
        return restored
    }

    override suspend fun updateAquarium(aquarium: Aquarium): Aquarium {
        require(aquarium.name.isNotBlank()) { "Aquarium name must not be blank" }
        require(aquarium.volume > 0.0 && aquarium.volume.isFinite()) { "Aquarium volume must be positive" }
        val normalized = aquarium.copy(name = aquarium.name.trim())
        val stored = aquariumDao.updateAquarium(
            normalized.toEntity(),
            newSyncOperation(SyncEntityType.AQUARIUM, normalized.id),
        )
        onSyncNeeded()
        return stored.toDomain()
    }

    override suspend fun updateParameterDefinition(parameter: ParameterDefinition): ParameterDefinition {
        require(parameter.unit.isNotBlank()) { "Parameter unit must not be blank" }
        require(parameter.precision in 0..3) { "Parameter precision must be between zero and three" }
        require(
            parameter.indicativeMinimum == null || parameter.indicativeMaximum == null ||
                parameter.indicativeMinimum <= parameter.indicativeMaximum,
        ) { "Parameter indicative range must be ordered" }
        val normalized = parameter.copy(unit = parameter.unit.trim())
        aquariumDao.updateParameter(
            normalized.toEntity(),
            newSyncOperation(SyncEntityType.PARAMETER_DEFINITION, normalized.id),
        )
        onSyncNeeded()
        return normalized
    }

    override suspend fun updateAnalysisInterval(parameterDefinitionId: String, days: Int?): ParameterDefinition {
        require(days == null || days > 0) { "Analysis interval must be positive" }
        val existing = requireNotNull(aquariumDao.getParameter(parameterDefinitionId)) { "Parameter does not exist" }
        return updateParameterDefinition(existing.toDomain().copy(analysisIntervalDays = days))
    }

    override suspend fun loadRapidSessionContext(aquariumId: String): RapidSessionContext {
        val setup = requireNotNull(aquariumDao.getSetup(aquariumId)) { "Aquarium does not exist" }.toDomain()
        val activeParameters = setup.parameters.filter(ParameterDefinition::isActive)
            .sortedBy(ParameterDefinition::position)
        val newestReadings = sessionDao.readingsForAquarium(aquariumId).distinctBy(ReadingRow::parameterDefinitionId)
        val lastMeasurements = newestReadings.associate { it.parameterDefinitionId to it.value }
        val lastActions = sessionDao.maintenanceActionsForAquarium(aquariumId)
            .map(MaintenanceActionEntity::toDomain)
            .distinctBy(MaintenanceAction::type)
            .associateBy(MaintenanceAction::type)
        return RapidSessionContext(
            activeParameters = activeParameters,
            measurementInputs = activeParameters.associate { it.id to "" },
            lastMeasurements = lastMeasurements,
            lastMeasurementTimes = newestReadings.associate { it.parameterDefinitionId to it.occurredAtEpochMillis },
            lastMaintenanceActions = lastActions,
        )
    }

    override suspend fun saveRapidSession(input: RapidSessionInput): RecordedSession {
        require(input.idempotencyKey.isNotBlank()) { "A Session interaction requires an idempotency key" }
        val setup = requireNotNull(aquariumDao.getSetup(input.aquariumId)) { "Aquarium does not exist" }.toDomain()
        val activeParameters = setup.parameters.filter(ParameterDefinition::isActive).associateBy(ParameterDefinition::id)
        val session = Session(
            id = generateId(),
            aquariumId = input.aquariumId,
            occurredAtEpochMillis = input.occurredAtEpochMillis,
            createdAtEpochMillis = currentTimeMillis(),
        )
        val measurements = input.measurementInputs.mapNotNull { (parameterId, rawValue) ->
            if (rawValue.isBlank()) return@mapNotNull null
            val definition = requireNotNull(activeParameters[parameterId]) { "Measure must target an active Parameter" }
            val feedback = evaluateMeasurement(rawValue, definition)
            require(feedback.isValid) { "Measure must be a decimal value" }
            Measurement(
                id = generateId(),
                sessionId = session.id,
                parameterDefinitionId = parameterId,
                value = requireNotNull(feedback.value),
            )
        }
        val actions = input.maintenanceActions.map { draft ->
            val quantity = if (draft.quantity.isBlank()) null else parseDecimalInput(draft.quantity)
            require(draft.quantity.isBlank() || quantity?.isFinite() == true) { "Action quantity must be a decimal value" }
            MaintenanceAction(
                id = generateId(),
                sessionId = session.id,
                type = draft.type,
                quantity = quantity,
                unit = draft.unit.trim().ifBlank { null },
                product = draft.product.trim().ifBlank { null },
            )
        }
        val events = buildList {
            input.observation.trim().takeIf(String::isNotEmpty)?.let { note ->
                add(SessionEvent(generateId(), session.id, EventType.OBSERVATION, note))
            }
            input.incident.trim().takeIf(String::isNotEmpty)?.let { note ->
                add(SessionEvent(generateId(), session.id, EventType.INCIDENT, note))
            }
        }
        require(measurements.isNotEmpty() || actions.isNotEmpty() || events.isNotEmpty()) {
            "An empty Session cannot be recorded"
        }
        return sessionDao.create(
            session = session.toEntity(input.idempotencyKey),
            measurements = measurements.map(Measurement::toEntity),
            actions = actions.map(MaintenanceAction::toEntity),
            events = events.map(SessionEvent::toEntity),
            syncOperations = listOf(newSyncOperation(SyncEntityType.SESSION, session.id)) +
                measurements.map { newSyncOperation(SyncEntityType.MEASUREMENT, it.id) } +
                actions.map { newSyncOperation(SyncEntityType.MAINTENANCE_ACTION, it.id) } +
                events.map { newSyncOperation(SyncEntityType.EVENT, it.id) },
        ).toDomain().also { onSyncNeeded() }
    }

    override fun observeLatestSession(aquariumId: String): Flow<RecordedSession?> =
        sessionDao.observeLatest(aquariumId).map { it?.toDomain() }

    override fun observeLatestReadings(aquariumId: String): Flow<List<LatestReading>> =
        sessionDao.observeReadingsForAquarium(aquariumId).map { rows ->
            // Rows come newest first, so each group starts with the latest value then the previous one.
            rows.groupBy(ReadingRow::parameterDefinitionId).map { (id, readings) ->
                LatestReading(id, readings[0].value, readings[0].occurredAtEpochMillis, readings.getOrNull(1)?.value)
            }
        }

    override fun observeReadingSamples(aquariumId: String, timeZoneId: String): Flow<List<ReadingSample>> =
        sessionDao.observeReadingsForAquarium(aquariumId).map { rows ->
            val zone = ZoneId.of(timeZoneId)
            rows.map { row ->
                val day = Instant.ofEpochMilli(row.occurredAtEpochMillis).atZone(zone).toLocalDate()
                ReadingSample(row.parameterDefinitionId, row.value, TaskDate(day.year, day.monthValue, day.dayOfMonth))
            }
        }

    override suspend fun loadSetup(aquariumId: String): AquariumSetup? = aquariumDao.getSetup(aquariumId)?.toDomain()

    override fun observeDismissals(aquariumId: String): Flow<Map<String, String>> = assistantDao.observeDismissals(aquariumId)

    override suspend fun dismiss(aquariumId: String, kind: String, sessionId: String) =
        assistantDao.dismiss(aquariumId, kind, sessionId)

    override fun observeSession(sessionId: String): Flow<RecordedSession?> =
        sessionDao.observeById(sessionId).map { it?.toDomain() }

    override suspend fun updateSession(input: SessionEditInput): RecordedSession {
        val setup = requireNotNull(aquariumDao.getSetup(input.aquariumId)) { "Aquarium does not exist" }.toDomain()
        val existing = requireNotNull(sessionDao.getById(input.sessionId)) { "Session does not exist" }.toDomain()
        val existingMeasurements = existing.measurements.associateBy(Measurement::parameterDefinitionId)
        // A Parameter switched off since keeps the Measurement this Session already has: editing must not fail on it.
        val activeParameters = setup.parameters.filter { it.isActive || it.id in existingMeasurements }
            .associateBy(ParameterDefinition::id)
        val existingActions = existing.maintenanceActions.associateBy(MaintenanceAction::type)
        val existingEvents = existing.events.associateBy(SessionEvent::type)
        val measurements = input.measurementInputs.mapNotNull { (parameterId, rawValue) ->
            if (rawValue.isBlank()) return@mapNotNull null
            val definition = requireNotNull(activeParameters[parameterId]) { "Measure must target an active Parameter" }
            val feedback = evaluateMeasurement(rawValue, definition)
            require(feedback.isValid) { "Measure must be a decimal value" }
            Measurement(
                id = existingMeasurements[parameterId]?.id ?: generateId(),
                sessionId = input.sessionId,
                parameterDefinitionId = parameterId,
                value = requireNotNull(feedback.value),
                // An edited row keeps its author: the server only names the creator.
                createdBy = existingMeasurements[parameterId]?.createdBy,
            )
        }
        val actions = input.maintenanceActions.map { draft ->
            val quantity = if (draft.quantity.isBlank()) null else parseDecimalInput(draft.quantity)
            require(draft.quantity.isBlank() || quantity?.isFinite() == true) { "Action quantity must be a decimal value" }
            MaintenanceAction(
                id = existingActions[draft.type]?.id ?: generateId(),
                sessionId = input.sessionId,
                type = draft.type,
                quantity = quantity,
                unit = draft.unit.trim().ifBlank { null },
                product = draft.product.trim().ifBlank { null },
                createdBy = existingActions[draft.type]?.createdBy,
            )
        }
        val events = buildList {
            input.observation.trim().takeIf(String::isNotEmpty)?.let { note ->
                add(
                    SessionEvent(
                        existingEvents[EventType.OBSERVATION]?.id ?: generateId(),
                        input.sessionId,
                        EventType.OBSERVATION,
                        note,
                        existingEvents[EventType.OBSERVATION]?.createdBy,
                    ),
                )
            }
            input.incident.trim().takeIf(String::isNotEmpty)?.let { note ->
                add(
                    SessionEvent(
                        existingEvents[EventType.INCIDENT]?.id ?: generateId(),
                        input.sessionId,
                        EventType.INCIDENT,
                        note,
                        existingEvents[EventType.INCIDENT]?.createdBy,
                    ),
                )
            }
        }
        require(measurements.isNotEmpty() || actions.isNotEmpty() || events.isNotEmpty()) {
            "An empty Session cannot be recorded"
        }
        val updatedSession = existing.session.copy(occurredAtEpochMillis = input.occurredAtEpochMillis)
        val removedMeasurements = existing.measurements.filter { old -> measurements.none { it.id == old.id } }
        val removedActions = existing.maintenanceActions.filter { old -> actions.none { it.id == old.id } }
        val removedEvents = existing.events.filter { old -> events.none { it.id == old.id } }
        return sessionDao.update(
            sessionId = input.sessionId,
            aquariumId = input.aquariumId,
            occurredAtEpochMillis = input.occurredAtEpochMillis,
            measurements = measurements.map(Measurement::toEntity),
            actions = actions.map(MaintenanceAction::toEntity),
            events = events.map(SessionEvent::toEntity),
            syncOperations = listOf(newSyncOperation(SyncEntityType.SESSION, updatedSession.id)) +
                measurements.map { newSyncOperation(SyncEntityType.MEASUREMENT, it.id) } +
                actions.map { newSyncOperation(SyncEntityType.MAINTENANCE_ACTION, it.id) } +
                events.map { newSyncOperation(SyncEntityType.EVENT, it.id) } +
                removedMeasurements.map {
                    newSyncOperation(SyncEntityType.MEASUREMENT, it.id, SyncOperationKind.DELETE)
                } +
                removedActions.map {
                    newSyncOperation(SyncEntityType.MAINTENANCE_ACTION, it.id, SyncOperationKind.DELETE)
                } +
                removedEvents.map { newSyncOperation(SyncEntityType.EVENT, it.id, SyncOperationKind.DELETE) },
        ).toDomain().also { onSyncNeeded() }
    }

    override suspend fun deleteSession(sessionId: String) {
        val existing = requireNotNull(sessionDao.getById(sessionId)) { "Session does not exist" }.toDomain()
        sessionDao.delete(
            sessionId = sessionId,
            syncOperations = existing.measurements.map {
                newSyncOperation(SyncEntityType.MEASUREMENT, it.id, SyncOperationKind.DELETE)
            } + existing.maintenanceActions.map {
                newSyncOperation(SyncEntityType.MAINTENANCE_ACTION, it.id, SyncOperationKind.DELETE)
            } + existing.events.map {
                newSyncOperation(SyncEntityType.EVENT, it.id, SyncOperationKind.DELETE)
            } + newSyncOperation(SyncEntityType.SESSION, sessionId, SyncOperationKind.DELETE),
        )
        onSyncNeeded()
    }

    override fun observeTimeline(filter: TimelineFilter): Flow<List<TimelineSession>> =
        combine(
            aquariumDao.observeAllSetups(),
            sessionDao.observeAll(),
        ) { setupEntities, recordedEntities ->
            val setups = setupEntities.map(AquariumSetupEntity::toDomain)
                .associateBy { it.aquarium.id }
            recordedEntities.mapNotNull { recordedEntity ->
                val recorded = recordedEntity.toDomain()
                val setup = setups[recorded.session.aquariumId] ?: return@mapNotNull null
                TimelineSession(
                    aquarium = setup.aquarium,
                    session = recorded.session,
                    measurements = recorded.measurements.mapNotNull { measurement ->
                        setup.parameters.firstOrNull { it.id == measurement.parameterDefinitionId }
                            ?.let { TimelineMeasurement(measurement, it) }
                    },
                    maintenanceActions = recorded.maintenanceActions,
                    events = recorded.events,
                )
            }.filter { item ->
                (filter.sinceEpochMillisInclusive == null ||
                    item.session.occurredAtEpochMillis >= filter.sinceEpochMillisInclusive) &&
                    (filter.aquariumId == null || item.aquarium.id == filter.aquariumId) &&
                    (filter.parameterDefinitionId == null ||
                        item.measurements.any { it.definition.id == filter.parameterDefinitionId }) &&
                    (filter.maintenanceActionType == null ||
                        item.maintenanceActions.any { it.type == filter.maintenanceActionType })
            }
        }

    override fun observeInhabitants(aquariumId: String): Flow<List<Inhabitant>> =
        inhabitantDao.observePresent(aquariumId).map { rows -> rows.map(InhabitantEntity::toDomain) }

    override fun observePresentInhabitantsByAquarium(): Flow<Map<String, List<Inhabitant>>> =
        inhabitantDao.observeAllPresent().map { rows -> rows.map(InhabitantEntity::toDomain).groupBy(Inhabitant::aquariumId) }

    override suspend fun addInhabitant(
        aquariumId: String,
        speciesId: String?,
        customName: String?,
        family: DrawingFamily,
        count: Int,
    ): Inhabitant {
        require(count >= 1) { "An inhabitant group has at least one" }
        require(speciesId != null || !customName.isNullOrBlank()) { "A custom species needs a name" }
        val inhabitant = Inhabitant(
            id = generateId(),
            aquariumId = aquariumId,
            speciesId = speciesId,
            customName = customName?.trim()?.takeIf(String::isNotEmpty),
            family = family,
            count = count,
            addedAtEpochMillis = currentTimeMillis(),
        )
        inhabitantDao.add(inhabitant.toEntity(), newSyncOperation(SyncEntityType.INHABITANT, inhabitant.id))
        onSyncNeeded()
        return inhabitant
    }

    override suspend fun removeInhabitants(inhabitantId: String, count: Int) {
        val splitId = generateId()
        inhabitantDao.remove(
            inhabitantId, count, currentTimeMillis(), splitId,
            groupOperation = newSyncOperation(SyncEntityType.INHABITANT, inhabitantId),
            splitOperation = newSyncOperation(SyncEntityType.INHABITANT, splitId),
        )
        onSyncNeeded()
    }

    override fun observeInhabitantHistory(aquariumId: String?): Flow<List<Inhabitant>> =
        inhabitantDao.observeHistory(aquariumId).map { rows -> rows.map(InhabitantEntity::toDomain) }

    override fun observeInhabitantTimeline(filter: TimelineFilter): Flow<List<TimelineInhabitantChange>> =
        combine(
            aquariumDao.observeAquariums(includeArchived = true),
            inhabitantDao.observeHistory(filter.aquariumId),
        ) { aquariums, rows ->
            timelineInhabitantChanges(rows.map(InhabitantEntity::toDomain), aquariums.map(AquariumEntity::toDomain), filter)
        }

    override fun observeFreeTrends(aquariumId: String, period: TrendPeriod): Flow<TrendSnapshot> =
        currentTimeMillis().let { now ->
            combine(
                aquariumDao.observeAllSetups(),
                sessionDao.observeForAquariumBetween(
                    aquariumId = aquariumId,
                    sinceEpochMillisInclusive = now - period.days * DAY_MILLIS,
                    untilEpochMillisInclusive = now,
                ),
            ) { setupEntities, recordedEntities ->
                val setup = requireNotNull(
                    setupEntities.firstOrNull { it.aquarium.id == aquariumId },
                ) { "Aquarium does not exist" }.toDomain()
                val content = mapTrendContent(setup, recordedEntities.map(RecordedSessionEntity::toDomain))
                TrendSnapshot(
                    aquarium = setup.aquarium,
                    period = period,
                    windowStartEpochMillis = now - period.days * DAY_MILLIS,
                    windowEndEpochMillis = now,
                    series = content.series,
                    events = content.events,
                )
            }
        }

    override fun observeAdvancedTrends(
        aquariumId: String,
        customWindow: TrendWindow?,
    ): Flow<AdvancedTrendSnapshot> = currentTimeMillis().let { now ->
        combine(
            aquariumDao.observeAllSetups(),
            sessionDao.observeAll(),
        ) { setupEntities, allRecordedEntities ->
            val setup = requireNotNull(
                setupEntities.firstOrNull { it.aquarium.id == aquariumId },
            ) { "Aquarium does not exist" }.toDomain()
            val aquariumRecords = allRecordedEntities.filter { it.session.aquariumId == aquariumId }
            val requestedWindow = customWindow ?: TrendWindow(
                aquariumRecords.minOfOrNull { it.session.occurredAtEpochMillis } ?: now,
                now,
            )
            val records = aquariumRecords.filter {
                it.session.occurredAtEpochMillis in
                    requestedWindow.startEpochMillis..requestedWindow.endEpochMillis
            }.map(RecordedSessionEntity::toDomain)
            val content = mapTrendContent(setup, records)
            AdvancedTrendSnapshot(
                aquarium = setup.aquarium,
                windowStartEpochMillis = requestedWindow.startEpochMillis,
                windowEndEpochMillis = requestedWindow.endEpochMillis,
                series = content.series,
                events = content.events,
            )
        }
    }

    override suspend fun createTask(input: TaskInput): CreatedTask {
        requireNotNull(aquariumDao.getSetup(input.aquariumId)) { "Aquarium does not exist" }
        require(input.title.isNotBlank()) { "Task title must not be blank" }
        require(input.minuteOfDay == null || input.minuteOfDay in 0 until 24 * 60)
        require(input.timeZoneId.isNotBlank())
        requireValidInterval(input.recurrence, input.intervalDays)
        val task = AquariumTask(
            id = generateId(),
            aquariumId = input.aquariumId,
            title = input.title.trim(),
            recurrence = input.recurrence,
            monthlyAnchorDay = input.firstDueDate.day,
            maintenanceActionType = input.maintenanceActionType,
            intervalDays = input.intervalDays,
            countsFrom = input.countsFrom,
        )
        val occurrence = TaskOccurrence(
            id = generateId(),
            taskId = task.id,
            aquariumId = input.aquariumId,
            title = task.title,
            dueDate = input.firstDueDate,
            minuteOfDay = input.minuteOfDay,
            timeZoneId = input.timeZoneId,
            resolution = null,
            resolvedAtEpochMillis = null,
            maintenanceActionType = input.maintenanceActionType,
        )
        taskDao.create(
            task.toEntity(),
            occurrence.toEntity(),
            listOf(
                newSyncOperation(SyncEntityType.TASK, task.id),
                newSyncOperation(SyncEntityType.TASK_OCCURRENCE, occurrence.id),
            ),
        )
        onSyncNeeded()
        return CreatedTask(task, occurrence)
    }

    override suspend fun resolveTaskOccurrence(input: TaskResolutionInput): TaskResolutionResult =
        resolve(input, catchUpAfter = null)

    override suspend fun updateTask(input: TaskEditInput): CreatedTask {
        require(input.title.isNotBlank()) { "Task title must not be blank" }
        require(input.minuteOfDay == null || input.minuteOfDay in 0 until 24 * 60)
        require(input.timeZoneId.isNotBlank())
        requireValidInterval(input.recurrence, input.intervalDays)
        val pending = observePendingTaskOccurrences().first().firstOrNull { it.id == input.occurrenceId }
            ?: error("Occurrence is not pending")
        val task = taskDao.taskForOccurrence(input.occurrenceId).toDomain().copy(
            title = input.title.trim(),
            recurrence = input.recurrence,
            monthlyAnchorDay = input.dueDate.day,
            maintenanceActionType = input.maintenanceActionType,
            intervalDays = input.intervalDays,
            countsFrom = input.countsFrom,
        )
        val occurrence = pending.copy(
            title = task.title,
            dueDate = input.dueDate,
            minuteOfDay = input.minuteOfDay,
            timeZoneId = input.timeZoneId,
            maintenanceActionType = input.maintenanceActionType,
        )
        taskDao.update(
            task.toEntity(),
            occurrence.toEntity(),
            listOf(
                newSyncOperation(SyncEntityType.TASK, task.id),
                newSyncOperation(SyncEntityType.TASK_OCCURRENCE, occurrence.id),
            ),
        )
        onSyncNeeded()
        return CreatedTask(task, occurrence)
    }

    override suspend fun deleteTask(taskId: String) {
        val operations = taskDao.pendingOccurrenceIds(taskId)
            .map { newSyncOperation(SyncEntityType.TASK_OCCURRENCE, it, SyncOperationKind.DELETE) }
            // The Task row itself only goes when no resolved Occurrence still refers to it.
            .plus(
                listOfNotNull(
                    newSyncOperation(SyncEntityType.TASK, taskId, SyncOperationKind.DELETE)
                        .takeIf { taskDao.resolvedOccurrenceCount(taskId) == 0 },
                ),
            )
        taskDao.delete(taskId, operations)
        onSyncNeeded()
    }

    /**
     * [catchUpAfter] skips the recurrence dates up to that day, so a late Occurrence is not completed again at once;
     * it is also the day the work was done (a linked action), else the day of [TaskResolutionInput.resolvedAtEpochMillis].
     */
    private suspend fun resolve(input: TaskResolutionInput, catchUpAfter: TaskDate?): TaskResolutionResult {
        require(input.resolvedAtEpochMillis > 0)
        val task = taskDao.taskForOccurrence(input.occurrenceId).toDomain()
        val pending = observePendingTaskOccurrences().first().firstOrNull { it.id == input.occurrenceId }
            ?: error("Occurrence is not pending")
        val next = when (input.resolution) {
            TaskResolution.POSTPONED -> pending.following(
                date = requireNotNull(input.postponedUntil) { "A postponed date is required" },
                minute = input.postponedMinuteOfDay ?: pending.minuteOfDay,
                zone = input.postponedTimeZoneId ?: pending.timeZoneId,
            )
            TaskResolution.COMPLETED, TaskResolution.IGNORED -> if (task.recurrence == TaskRecurrence.ONCE) {
                null
            } else {
                // Done, a Task counting from the done day starts again from that day (its monthly day with it).
                val doneDay = (catchUpAfter ?: dayOf(input.resolvedAtEpochMillis, pending.timeZoneId))
                    .takeIf { input.resolution == TaskResolution.COMPLETED && task.countsFrom == TaskCountsFrom.DONE_DAY }
                val from = doneDay ?: pending.dueDate
                val anchorDay = doneDay?.day ?: task.monthlyAnchorDay
                pending.following(
                    date = generateSequence(nextTaskDate(from, task.recurrence, anchorDay, task.intervalDays)) {
                        nextTaskDate(it, task.recurrence, anchorDay, task.intervalDays)
                    }.first {
                        catchUpAfter == null ||
                            compareValuesBy(it, catchUpAfter, TaskDate::year, TaskDate::month, TaskDate::day) > 0
                    },
                    minute = pending.minuteOfDay,
                    zone = pending.timeZoneId,
                )
            }
        }
        val (resolvedEntity, nextEntity) = taskDao.resolve(
            occurrenceId = input.occurrenceId,
            resolution = input.resolution.storageValue,
            resolvedAt = input.resolvedAtEpochMillis,
            nextOccurrence = next?.toEntity(),
            syncOperation = { newSyncOperation(SyncEntityType.TASK_OCCURRENCE, it) },
        )
        onSyncNeeded()
        return TaskResolutionResult(resolvedEntity.toDomain(), nextEntity?.toDomain())
    }

    override suspend fun completeLinkedTasks(
        aquariumId: String,
        actionTypes: Set<MaintenanceActionType>,
        doneOn: TaskDate,
        resolvedAtEpochMillis: Long,
        alsoOccurrenceId: String?,
    ): List<TaskResolutionResult> {
        val due = observePendingTaskOccurrences().first().filter {
            it.aquariumId == aquariumId && (
                it.id == alsoOccurrenceId || (
                    it.maintenanceActionType in actionTypes &&
                        compareValuesBy(it.dueDate, doneOn, TaskDate::year, TaskDate::month, TaskDate::day) <= 0
                    )
                )
        }
        return due.map {
            resolve(TaskResolutionInput(it.id, TaskResolution.COMPLETED, resolvedAtEpochMillis), catchUpAfter = doneOn)
        }
    }

    override fun observePendingTaskOccurrences(): Flow<List<TaskOccurrence>> =
        taskDao.observePending().map { occurrences -> occurrences.map(TaskOccurrenceEntity::toDomain) }

    override fun observeResolvedTaskOccurrences(): Flow<List<TaskOccurrence>> =
        taskDao.observeResolved().map { occurrences -> occurrences.map(TaskOccurrenceEntity::toDomain) }

    /** A stored recurrence this version does not know is left out (the row reads without one) rather than failing the flow. */
    override fun observeTaskRepeats(): Flow<Map<String, TaskRepeat>> =
        taskDao.observeTasks().map { tasks ->
            tasks.mapNotNull { task ->
                val recurrence = TaskRecurrence.entries.firstOrNull { it.storageValue == task.recurrence } ?: return@mapNotNull null
                val countsFrom = TaskCountsFrom.entries.firstOrNull { it.storageValue == task.countsFrom } ?: TaskCountsFrom.DUE_DATE
                task.id to TaskRepeat(recurrence, task.intervalDays, countsFrom)
            }.toMap()
        }

    suspend fun sessionCount(aquariumId: String): Int = sessionDao.count(aquariumId)

    override suspend fun hasRecordedSession(): Boolean = sessionDao.countAll() > 0

    override suspend fun wasAccountInvitationOffered(): Boolean =
        accountDao.wasInvitationOffered() == true

    override suspend fun markAccountInvitationOffered() {
        accountDao.upsertInvitation(AccountInvitationEntity(wasOffered = true))
    }

    /** Only the account's own Aquariums: one it is a Member of is already in the cloud, under its owner. */
    override suspend fun initialAccountCopy(): InitialAccountCopy {
        val own = ownAquariumIds()
        val sessions = sessionDao.allSessions().filter { it.aquariumId in own }
        val sessionIds = sessions.mapTo(mutableSetOf(), SessionEntity::id)
        return InitialAccountCopy(
            aquariums = aquariumDao.allAquariums().filter { it.id in own }.map(AquariumEntity::toDomain),
            parameterDefinitions = aquariumDao.allParameterDefinitions().filter { it.aquariumId in own }
                .map(ParameterDefinitionEntity::toDomain),
            sessions = sessions.map(SessionEntity::toDomain),
            measurements = sessionDao.allMeasurements().filter { it.sessionId in sessionIds }.map(MeasurementEntity::toDomain),
            maintenanceActions = sessionDao.allMaintenanceActions().filter { it.sessionId in sessionIds }
                .map(MaintenanceActionEntity::toDomain),
            events = sessionDao.allEvents().filter { it.sessionId in sessionIds }.map(SessionEventEntity::toDomain),
        )
    }

    private suspend fun ownAquariumIds(): Set<String> =
        aquariumDao.allAquariums().filterNot(AquariumEntity::isMember).mapTo(mutableSetOf(), AquariumEntity::id)

    override suspend fun accountMigrationState(): AccountMigrationState? = accountDao.get()?.let {
        AccountMigrationState(it.accountId, InitialMigrationStatus.fromStorageValue(it.migrationStatus), it.email)
    }

    override suspend fun beginAccountMigration(accountId: String, email: String?) {
        val current = accountDao.get()
        if (current?.accountId == accountId && current.migrationStatus == InitialMigrationStatus.COMPLETE.storageValue) return
        accountDao.upsert(
            AccountStateEntity(
                accountId = accountId,
                migrationStatus = InitialMigrationStatus.PENDING.storageValue,
                email = email ?: current?.email,
            ),
        )
    }

    override suspend fun completeAccountMigration(accountId: String) {
        // migrate-initial-copy does not carry inhabitants: these upserts send them.
        val own = ownAquariumIds()
        inhabitantDao.insertSyncOperations(
            inhabitantDao.all().filter { it.aquariumId in own }.map { newSyncOperation(SyncEntityType.INHABITANT, it.id) },
        )
        // Nor Tasks and their Occurrences; a Task goes before its Occurrences, which reference it.
        taskDao.insertSyncOperations(
            taskDao.allTasks().filter { it.aquariumId in own }.map { newSyncOperation(SyncEntityType.TASK, it.id) } +
                taskDao.allOccurrences().filter { it.aquariumId in own }
                    .map { newSyncOperation(SyncEntityType.TASK_OCCURRENCE, it.id) },
        )
        accountDao.upsert(
            AccountStateEntity(
                accountId = accountId,
                migrationStatus = InitialMigrationStatus.COMPLETE.storageValue,
                email = accountDao.get()?.takeIf { it.accountId == accountId }?.email,
            ),
        )
        onSyncNeeded()
    }

    override suspend fun accountIdentity(): AccountIdentity? = accountControlDao.accountIdentity()

    override suspend fun pendingDeletion(): PendingAccountDeletion? = accountControlDao.pendingDeletion()?.let {
        PendingAccountDeletion(it.operationKey, AccountDeletionPhase.valueOf(it.phase))
    }

    override suspend fun beginDeletion(operationKey: String) {
        accountControlDao.upsertDeletion(
            AccountDeletionStateEntity(
                operationKey = operationKey,
                phase = AccountDeletionPhase.CLOUD_PENDING.name,
            ),
        )
    }

    override suspend fun isAccountAccessRevoked(): Boolean = accountControlDao.isAccountAccessRevoked()

    override suspend fun markAccountAccessRevoked() {
        accountControlDao.upsertAccountAccessState(AccountAccessStateEntity())
    }

    override suspend fun markCloudDeletionComplete() = accountControlDao.markCloudDeletionComplete()

    override suspend fun detachAccountKeepingLocalCopy() = accountControlDao.detachAccountKeepingLocalCopy()

    override suspend fun removeAccountAndLocalCopy() = accountControlDao.removeAccountAndLocalCopy()

    override fun observeSyncState(): Flow<SyncState> = combine(
        syncDao.observePending(),
        syncDao.observeRuntimeState(),
    ) { operations, runtime ->
        val latestFailure = operations.lastOrNull { it.failureCategory != null }
        val failureCategory = runtime?.failureCategory ?: latestFailure?.failureCategory
        val failureDetail = runtime?.failureDetail ?: latestFailure?.failureDetail
        SyncState(
            status = when {
                failureCategory != null -> SyncStatus.FAILED
                operations.isEmpty() -> SyncStatus.SYNCED
                else -> SyncStatus.PENDING
            },
            pendingOperationCount = operations.size,
            failure = failureCategory?.let {
                SyncFailure(SyncFailureCategory.valueOf(it), failureDetail)
            },
            nextRetryAtEpochMillis = runtime?.nextAttemptAtEpochMillis
                ?: operations.minOfOrNull(SyncOperationEntity::nextAttemptAtEpochMillis)?.takeIf { it > 0L },
        )
    }

    override suspend fun pendingSyncBatch(limit: Int, eligibleAtEpochMillis: Long): PendingSyncBatch {
        val operations = syncDao.pendingEligible(limit, eligibleAtEpochMillis).map(SyncOperationEntity::toDomain)
        val idsByType = operations.groupBy(SyncOperation::entityType)
            .mapValues { (_, values) -> values.map(SyncOperation::entityId).toSet() }
        val aquariums = aquariumDao.allAquariums().filter { it.id in idsByType[SyncEntityType.AQUARIUM].orEmpty() }
            .map(AquariumEntity::toDomain)
        return PendingSyncBatch(
            operations = operations,
            aquariums = aquariums,
            parameterDefinitions = aquariumDao.allParameterDefinitions()
                .filter { it.id in idsByType[SyncEntityType.PARAMETER_DEFINITION].orEmpty() }
                .map(ParameterDefinitionEntity::toDomain),
            sessions = sessionDao.allSessions().filter { it.id in idsByType[SyncEntityType.SESSION].orEmpty() }
                .map(SessionEntity::toDomain),
            measurements = sessionDao.allMeasurements().filter { it.id in idsByType[SyncEntityType.MEASUREMENT].orEmpty() }
                .map(MeasurementEntity::toDomain),
            maintenanceActions = sessionDao.allMaintenanceActions()
                .filter { it.id in idsByType[SyncEntityType.MAINTENANCE_ACTION].orEmpty() }
                .map(MaintenanceActionEntity::toDomain),
            events = sessionDao.allEvents().filter { it.id in idsByType[SyncEntityType.EVENT].orEmpty() }
                .map(SessionEventEntity::toDomain),
            inhabitants = inhabitantDao.all().filter { it.id in idsByType[SyncEntityType.INHABITANT].orEmpty() }
                .map(InhabitantEntity::toDomain),
            tasks = taskDao.allTasks().filter { it.id in idsByType[SyncEntityType.TASK].orEmpty() }
                .map(TaskEntity::toDomain),
            taskOccurrences = taskDao.allOccurrences()
                .filter { it.id in idsByType[SyncEntityType.TASK_OCCURRENCE].orEmpty() }
                .map(TaskOccurrenceEntity::toDomain),
        )
    }

    override suspend fun nextRetryAtEpochMillis(): Long? = listOfNotNull(
        syncDao.nextOperationRetryAtEpochMillis(),
        syncDao.runtimeState()?.nextAttemptAtEpochMillis,
    ).minOrNull()?.takeIf { it > 0L }

    override suspend fun syncAttemptCount(): Int = syncDao.runtimeState()?.attemptCount ?: 0

    override suspend fun syncGeneration(): Long = syncDao.syncGeneration() ?: 0L

    override suspend fun acknowledgeSyncOperations(operationIds: List<Long>) {
        if (operationIds.isNotEmpty()) syncDao.acknowledge(operationIds)
    }

    override suspend fun recordSyncFailure(
        operationIds: List<Long>,
        failure: SyncFailure,
        nextRetryAtEpochMillis: Long,
        expectedGeneration: Long,
    ): Boolean = syncDao.recordFailure(
            operationIds,
            failure.category.name,
            failure.technicalDetail,
            nextRetryAtEpochMillis,
            expectedGeneration,
        )

    override suspend fun retrySyncNow() = syncDao.retryNow()

    override suspend fun commitRemoteCopy(copy: InitialAccountCopy, acknowledgedOperationIds: List<Long>) {
        syncDao.applyRemoteCopy(
            aquariums = copy.aquariums.map(Aquarium::toEntity),
            parameters = copy.parameterDefinitions.map(ParameterDefinition::toEntity),
            sessions = copy.sessions.map { it.toEntity(idempotencyKey = "remote:${it.id}") },
            measurements = copy.measurements.map(Measurement::toEntity),
            actions = copy.maintenanceActions.map(MaintenanceAction::toEntity),
            events = copy.events.map(SessionEvent::toEntity),
            inhabitants = copy.inhabitants.map(Inhabitant::toEntity),
            tasks = copy.tasks.map(AquariumTask::toEntity),
            taskOccurrences = copy.taskOccurrences.map(TaskOccurrence::toEntity),
            acknowledgedOperationIds = acknowledgedOperationIds,
        )
    }

    override suspend fun commitRemoteSnapshot(
        snapshot: RemoteSyncSnapshot,
        acknowledgedOperationIds: List<Long>,
    ) {
        if (snapshot.versions.isEmpty()) {
            commitRemoteCopy(snapshot.copy, acknowledgedOperationIds)
            return
        }
        syncDao.applyRemoteSnapshot(
            aquariums = snapshot.copy.aquariums.map(Aquarium::toEntity),
            parameters = snapshot.copy.parameterDefinitions.map(ParameterDefinition::toEntity),
            sessions = snapshot.copy.sessions.map { it.toEntity(idempotencyKey = "remote:${it.id}") },
            measurements = snapshot.copy.measurements.map(Measurement::toEntity),
            actions = snapshot.copy.maintenanceActions.map(MaintenanceAction::toEntity),
            events = snapshot.copy.events.map(SessionEvent::toEntity),
            inhabitants = snapshot.copy.inhabitants.map(Inhabitant::toEntity),
            tasks = snapshot.copy.tasks.map(AquariumTask::toEntity),
            taskOccurrences = snapshot.copy.taskOccurrences.map(TaskOccurrence::toEntity),
            versions = snapshot.versions.map {
                SyncEntityVersionEntity(
                    entityType = it.entityType.storageValue,
                    entityId = it.entityId,
                    serverVersion = it.serverVersion,
                    serverUpdatedAtEpochMillis = it.serverUpdatedAtEpochMillis,
                    deletedAtEpochMillis = it.deletedAtEpochMillis,
                )
            },
            participants = snapshot.participants.map {
                AquariumParticipantEntity(it.aquariumId, it.accountId, it.isOwner, it.displayName)
            },
            acknowledgedOperationIds = acknowledgedOperationIds,
        )
    }

    private suspend fun newSyncOperation(
        entityType: SyncEntityType,
        entityId: String,
        kind: SyncOperationKind = SyncOperationKind.UPSERT,
    ) = SyncOperationEntity(
        operationKey = generateOperationKey(),
        entityType = entityType.storageValue,
        entityId = entityId,
        kind = kind.storageValue,
        clientUpdatedAtEpochMillis = currentTimeMillis(),
        baseServerVersion = syncDao.serverVersion(entityType.storageValue, entityId) ?: 0L,
    )
}

private fun SyncOperationEntity.toDomain() = SyncOperation(
    id = id,
    operationKey = operationKey,
    entityType = SyncEntityType.fromStorageValue(entityType),
    entityId = entityId,
    kind = SyncOperationKind.fromStorageValue(kind),
    attemptCount = attemptCount,
    nextAttemptAtEpochMillis = nextAttemptAtEpochMillis,
    clientUpdatedAtEpochMillis = clientUpdatedAtEpochMillis,
    baseServerVersion = baseServerVersion,
)

private fun randomSyncOperationKey(): String = Random.nextBytes(16).joinToString(separator = "") { byte ->
    byte.toUByte().toString(radix = 16).padStart(2, '0')
}

private fun AquariumTask.toEntity() = TaskEntity(
    id,
    aquariumId,
    title,
    recurrence.storageValue,
    monthlyAnchorDay,
    maintenanceActionType?.storageValue,
    intervalDays,
    countsFrom.storageValue,
    createdBy,
)

private fun TaskEntity.toDomain() = AquariumTask(
    id,
    aquariumId,
    title,
    TaskRecurrence.fromStorageValue(recurrence),
    monthlyAnchorDay,
    maintenanceActionType?.let(MaintenanceActionType::fromStorageValue),
    intervalDays,
    TaskCountsFrom.fromStorageValue(countsFrom),
    createdBy,
)

/** The calendar day of [epochMillis] where an Occurrence is due. */
private fun dayOf(epochMillis: Long, timeZoneId: String): TaskDate =
    Instant.ofEpochMilli(epochMillis).atZone(ZoneId.of(timeZoneId)).toLocalDate().let { TaskDate(it.year, it.monthValue, it.dayOfMonth) }

private fun TaskOccurrence.toEntity() = TaskOccurrenceEntity(
    id = id,
    taskId = taskId,
    aquariumId = aquariumId,
    title = title,
    dueYear = dueDate.year,
    dueMonth = dueDate.month,
    dueDay = dueDate.day,
    dueMinuteOfDay = minuteOfDay ?: -1,
    timeZoneId = timeZoneId,
    resolution = resolution?.storageValue,
    resolvedAtEpochMillis = resolvedAtEpochMillis,
    maintenanceActionType = maintenanceActionType?.storageValue,
    createdBy = createdBy,
    resolvedBy = resolvedBy,
)

private fun TaskOccurrenceEntity.toDomain() = TaskOccurrence(
    id = id,
    taskId = taskId,
    aquariumId = aquariumId,
    title = title,
    dueDate = TaskDate(dueYear, dueMonth, dueDay),
    minuteOfDay = dueMinuteOfDay.takeIf { it >= 0 },
    timeZoneId = timeZoneId,
    resolution = resolution?.let(TaskResolution::fromStorageValue),
    resolvedAtEpochMillis = resolvedAtEpochMillis,
    maintenanceActionType = maintenanceActionType?.let(MaintenanceActionType::fromStorageValue),
    createdBy = createdBy,
    resolvedBy = resolvedBy,
)

private fun TaskOccurrence.following(date: TaskDate, minute: Int?, zone: String) = copy(
    id = nextOccurrenceId(taskId, date, minute, zone),
    dueDate = date,
    minuteOfDay = minute,
    timeZoneId = zone,
    resolution = null,
    resolvedAtEpochMillis = null,
    // Created here: the server names its author once pushed.
    createdBy = null,
    resolvedBy = null,
)

private fun AquariumEntity.toDomain() = Aquarium(
    id = id,
    name = name,
    volume = volume,
    volumeUnit = VolumeUnit.fromStorageValue(volumeUnit),
    createdAtEpochMillis = createdAtEpochMillis,
    profile = AquariumProfile.fromStorageValue(profile),
    isArchived = isArchived,
    proCovered = proCovered,
    isMember = isMember,
    awaitingRecovery = awaitingRecovery,
)

private fun Aquarium.toEntity() = AquariumEntity(
    id = id,
    name = name,
    volume = volume,
    volumeUnit = volumeUnit.storageValue,
    createdAtEpochMillis = createdAtEpochMillis,
    profile = profile.storageValue,
    isArchived = isArchived,
    proCovered = proCovered,
    isMember = isMember,
    awaitingRecovery = awaitingRecovery,
)

private fun AquariumSetupEntity.toDomain() = AquariumSetup(
    aquarium = aquarium.toDomain(),
    parameters = parameters.map(ParameterDefinitionEntity::toDomain).sortedBy(ParameterDefinition::position),
)

private fun ParameterDefinitionEntity.toDomain() = ParameterDefinition(
    id = id,
    aquariumId = aquariumId,
    parameter = BuiltInParameter.fromStorageValue(parameter),
    isActive = isActive,
    position = position,
    unit = unit,
    precision = precision,
    indicativeMinimum = indicativeMinimum,
    indicativeMaximum = indicativeMaximum,
    analysisIntervalDays = analysisIntervalDays,
)

private fun ParameterDefinition.toEntity() = ParameterDefinitionEntity(
    id = id,
    aquariumId = aquariumId,
    parameter = parameter.storageValue,
    isActive = isActive,
    position = position,
    unit = unit,
    precision = precision,
    indicativeMinimum = indicativeMinimum,
    indicativeMaximum = indicativeMaximum,
    analysisIntervalDays = analysisIntervalDays,
)

private fun Session.toEntity(idempotencyKey: String) = SessionEntity(
    id = id,
    aquariumId = aquariumId,
    occurredAtEpochMillis = occurredAtEpochMillis,
    createdAtEpochMillis = createdAtEpochMillis,
    idempotencyKey = idempotencyKey,
    createdBy = createdBy,
)

private fun InhabitantEntity.toDomain() = Inhabitant(
    id, aquariumId, speciesId, customName, DrawingFamily.valueOf(family), count,
    addedAtEpochMillis, removedAtEpochMillis,
)

private fun Inhabitant.toEntity() = InhabitantEntity(
    id, aquariumId, speciesId, customName, family.name, count, addedAtEpochMillis, removedAtEpochMillis,
)

private fun SessionEntity.toDomain() = Session(id, aquariumId, occurredAtEpochMillis, createdAtEpochMillis, createdBy)

private fun Measurement.toEntity() = MeasurementEntity(id, sessionId, parameterDefinitionId, value, createdBy)

private fun MeasurementEntity.toDomain() = Measurement(id, sessionId, parameterDefinitionId, value, createdBy)

private fun MaintenanceAction.toEntity() = MaintenanceActionEntity(
    id,
    sessionId,
    type.storageValue,
    quantity,
    unit,
    product,
    createdBy,
)

private fun MaintenanceActionEntity.toDomain() = MaintenanceAction(
    id,
    sessionId,
    MaintenanceActionType.fromStorageValue(type),
    quantity,
    unit,
    product,
    createdBy,
)

private fun SessionEvent.toEntity() = SessionEventEntity(id, sessionId, type.storageValue, note, createdBy)

private fun SessionEventEntity.toDomain() = SessionEvent(id, sessionId, EventType.fromStorageValue(type), note, createdBy)

private fun RecordedSessionEntity.toDomain() = RecordedSession(
    session = session.toDomain(),
    measurements = measurements.map(MeasurementEntity::toDomain),
    maintenanceActions = maintenanceActions.map(MaintenanceActionEntity::toDomain),
    events = events.map(SessionEventEntity::toDomain),
)

private data class TrendContent(
    val series: List<ParameterTrendSeries>,
    val events: List<TrendEventMarker>,
)

private fun mapTrendContent(setup: AquariumSetup, records: List<RecordedSession>): TrendContent = TrendContent(
    series = setup.parameters.filter(ParameterDefinition::isActive).map { definition ->
        ParameterTrendSeries(
            definition = definition,
            points = records.mapNotNull { recorded ->
                recorded.measurements.firstOrNull { it.parameterDefinitionId == definition.id }?.let { measurement ->
                    TrendPoint(
                        sessionId = recorded.session.id,
                        occurredAtEpochMillis = recorded.session.occurredAtEpochMillis,
                        value = measurement.value,
                    )
                }
            }.sortedBy(TrendPoint::occurredAtEpochMillis),
        )
    },
    events = records.mapNotNull { recorded ->
        if (recorded.maintenanceActions.isEmpty() && recorded.events.isEmpty()) return@mapNotNull null
        TrendEventMarker(
            sessionId = recorded.session.id,
            occurredAtEpochMillis = recorded.session.occurredAtEpochMillis,
            maintenanceActionTypes = recorded.maintenanceActions.map(MaintenanceAction::type),
            events = recorded.events.map { TrendEvent(it.type, it.note) },
        )
    }.sortedBy(TrendEventMarker::occurredAtEpochMillis),
)

private const val DAY_MILLIS = 24L * 60L * 60L * 1_000L
