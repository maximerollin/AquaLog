package com.maximerollin.aqualog.shared

data class Session(
    val id: String,
    val aquariumId: String,
    val occurredAtEpochMillis: Long,
    val createdAtEpochMillis: Long,
    /** Account that created the Session, filled by the server; null until synced, or for a former participant. */
    val createdBy: String? = null,
)

data class Measurement(
    val id: String,
    val sessionId: String,
    val parameterDefinitionId: String,
    val value: Double,
    val createdBy: String? = null,
)

enum class MaintenanceActionType(val storageValue: String) {
    WATER_CHANGE("water_change"),
    FERTILIZATION("fertilization"),
    FILTER_MAINTENANCE("filter_maintenance"),
    VACUUM("vacuum"),
    GLASS_CLEANING("glass_cleaning"),
    PRUNING("pruning");

    companion object {
        fun fromStorageValue(value: String) = entries.first { it.storageValue == value }
    }
}

data class MaintenanceAction(
    val id: String,
    val sessionId: String,
    val type: MaintenanceActionType,
    val quantity: Double?,
    val unit: String?,
    val product: String?,
    val createdBy: String? = null,
)

enum class EventType(val storageValue: String) {
    OBSERVATION("observation"),
    INCIDENT("incident");

    companion object {
        fun fromStorageValue(value: String) = entries.first { it.storageValue == value }
    }
}

data class SessionEvent(
    val id: String,
    val sessionId: String,
    val type: EventType,
    val note: String,
    val createdBy: String? = null,
)

data class RecordedSession(
    val session: Session,
    val measurements: List<Measurement>,
    val maintenanceActions: List<MaintenanceAction>,
    val events: List<SessionEvent>,
)

data class MaintenanceActionInput(
    val type: MaintenanceActionType,
    val quantity: String = "",
    val unit: String = "",
    val product: String = "",
)

data class RapidSessionInput(
    val aquariumId: String,
    val occurredAtEpochMillis: Long,
    val idempotencyKey: String,
    val measurementInputs: Map<String, String> = emptyMap(),
    val maintenanceActions: List<MaintenanceActionInput> = emptyList(),
    val observation: String = "",
    val incident: String = "",
)

data class SessionEditInput(
    val sessionId: String,
    val aquariumId: String,
    val occurredAtEpochMillis: Long,
    val measurementInputs: Map<String, String> = emptyMap(),
    val maintenanceActions: List<MaintenanceActionInput> = emptyList(),
    val observation: String = "",
    val incident: String = "",
)

data class RapidSessionContext(
    val activeParameters: List<ParameterDefinition>,
    val measurementInputs: Map<String, String>,
    val lastMeasurements: Map<String, Double>,
    /** parameterDefinitionId to the occurredAt of its newest reading. */
    val lastMeasurementTimes: Map<String, Long>,
    val lastMaintenanceActions: Map<MaintenanceActionType, MaintenanceAction>,
)

data class MeasurementFeedback(
    val value: Double?,
    val isValid: Boolean,
    val isOutsideIndicativeRange: Boolean,
)

fun evaluateMeasurement(input: String, definition: ParameterDefinition): MeasurementFeedback {
    if (input.isBlank()) return MeasurementFeedback(null, isValid = true, isOutsideIndicativeRange = false)
    val value = parseDecimalInput(input)
        ?: return MeasurementFeedback(null, isValid = false, isOutsideIndicativeRange = false)
    return MeasurementFeedback(value, isValid = value.isFinite(), isOutsideIndicativeRange = definition.isOutsideIndicativeRange(value))
}

fun ParameterDefinition.isOutsideIndicativeRange(value: Double): Boolean =
    indicativeMinimum?.let { value < it } == true || indicativeMaximum?.let { value > it } == true

data class LatestReading(
    val parameterDefinitionId: String,
    val value: Double,
    val occurredAtEpochMillis: Long,
    /** The second-newest value of the same parameter, for the trend; null when there is only one. */
    val previousValue: Double? = null,
)

fun parseDecimalInput(input: String): Double? = input.trim().replace(',', '.').toDoubleOrNull()
