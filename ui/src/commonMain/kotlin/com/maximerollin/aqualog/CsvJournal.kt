package com.maximerollin.aqualog

import com.maximerollin.aqualog.resources.Res
import com.maximerollin.aqualog.resources.csv_column_aquarium
import com.maximerollin.aqualog.resources.csv_column_date
import com.maximerollin.aqualog.resources.csv_column_name
import com.maximerollin.aqualog.resources.csv_column_note
import com.maximerollin.aqualog.resources.csv_column_type
import com.maximerollin.aqualog.resources.csv_column_unit
import com.maximerollin.aqualog.resources.csv_column_value
import com.maximerollin.aqualog.resources.csv_type_incident
import com.maximerollin.aqualog.resources.csv_type_maintenance
import com.maximerollin.aqualog.resources.csv_type_measurement
import com.maximerollin.aqualog.resources.csv_type_observation
import com.maximerollin.aqualog.resources.csv_type_task
import com.maximerollin.aqualog.shared.AquariumRepository
import com.maximerollin.aqualog.shared.BuiltInParameter
import com.maximerollin.aqualog.shared.EventType
import com.maximerollin.aqualog.shared.MaintenanceActionType
import com.maximerollin.aqualog.shared.TaskOccurrence
import com.maximerollin.aqualog.shared.TaskResolution
import com.maximerollin.aqualog.shared.TimelineFilter
import com.maximerollin.aqualog.shared.TimelineSession
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.getString
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The words of the journal: its column headings, its row types and the names of Parameters and actions. */
class CsvJournalLabels(
    val columns: List<String>,
    val measurement: String,
    val maintenance: String,
    val observation: String,
    val incident: String,
    val task: String,
    val parameter: (BuiltInParameter) -> String,
    val action: (MaintenanceActionType) -> String,
)

/**
 * Every Session of every Aquarium, archived ones included, and every Task done, as one CSV that opens in Excel,
 * LibreOffice or Sheets: one line per Measurement, action, observation, incident or Task, oldest first.
 *
 * Read by a spreadsheet of the person's region: UTF-8 with a byte-order mark (Excel otherwise misreads accents), `;`
 * between fields where the comma is the decimal separator, numbers in that separator without grouping, dates as
 * « 2026-12-05 10:30 » in [zone]. Text the person typed cannot start a formula.
 */
fun buildCsvJournal(
    sessions: List<TimelineSession>,
    resolvedTasks: List<TaskOccurrence>,
    aquariumNames: Map<String, String>,
    labels: CsvJournalLabels,
    zone: ZoneId,
    decimalSeparator: Char,
): String {
    val separator = if (decimalSeparator == ',') ';' else ','
    val rows = mutableListOf<Pair<Long, List<String>>>()
    sessions.forEach { entry ->
        val at = entry.session.occurredAtEpochMillis
        val aquarium = entry.aquarium.name
        entry.measurements.sortedBy { it.definition.position }.forEach { (measurement, definition) ->
            rows += at to listOf(
                aquarium, labels.measurement, labels.parameter(definition.parameter),
                number(measurement.value, definition.precision, decimalSeparator), definition.unit, "",
            )
        }
        entry.maintenanceActions.forEach { action ->
            rows += at to listOf(
                aquarium, labels.maintenance, labels.action(action.type),
                action.quantity?.let { number(it, null, decimalSeparator) }.orEmpty(), action.unit.orEmpty(), action.product.orEmpty(),
            )
        }
        entry.events.forEach { event ->
            val type = when (event.type) {
                EventType.OBSERVATION -> labels.observation
                EventType.INCIDENT -> labels.incident
            }
            rows += at to listOf(aquarium, type, "", "", "", event.note)
        }
    }
    resolvedTasks.filter { it.resolution == TaskResolution.COMPLETED }.forEach { task ->
        val at = task.resolvedAtEpochMillis ?: return@forEach
        rows += at to listOf(aquariumNames[task.aquariumId].orEmpty(), labels.task, task.title, "", "", "")
    }
    val dates = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone)
    return buildString {
        // The byte-order mark: without it Excel reads the file as Windows-1252 and garbles accents.
        append(0xFEFF.toChar())
        val lines = listOf(labels.columns) +
            // Stable: the lines of one Session keep their order (Measurements, then actions, then notes).
            rows.sortedBy { it.first }.map { (at, cells) -> listOf(dates.format(Instant.ofEpochMilli(at))) + cells }
        lines.forEach { cells ->
            append(cells.joinToString(separator.toString()) { field(it, separator) })
            append("\r\n")
        }
    }
}

/**
 * [value] in [decimalSeparator], never in exponent notation: at the Parameter's [precision] as the app shows it, or
 * without trailing zeros when there is none (an action's quantity).
 */
private fun number(value: Double, precision: Int?, decimalSeparator: Char): String {
    val decimal = if (precision != null) {
        BigDecimal.valueOf(value).setScale(precision, RoundingMode.HALF_UP)
    } else {
        BigDecimal.valueOf(value).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
    }
    return decimal.toPlainString().replace('.', decimalSeparator)
}

/**
 * One CSV field: quoted when it holds the separator, a quote or a line break (quotes doubled), and led by an
 * apostrophe when it would start a formula (= + - @), so a note typed by the person is never run by the spreadsheet.
 */
internal fun field(text: String, separator: Char): String {
    val safe = if (text.isNotEmpty() && text[0] in "=+-@\t\r" && !PLAIN_NUMBER.matches(text)) "'$text" else text
    return if (safe.any { it == separator || it == '"' || it == '\n' || it == '\r' }) {
        "\"" + safe.replace("\"", "\"\"") + "\""
    } else {
        safe
    }
}

/** A number as this file writes one (« -1,5 », « 7.20 »): never a formula, so never escaped. */
private val PLAIN_NUMBER = Regex("""-?\d+([.,]\d+)?""")

/** The journal file in the app's language and the device's time zone and decimal separator. */
suspend fun exportCsvJournal(
    repository: AquariumRepository,
    zone: ZoneId,
    decimalSeparator: Char = regionalDecimalSeparator(),
): String {
    val aquariums = repository.observeAquariums(includeArchived = true).first()
    val parameters = BuiltInParameter.entries.associateWith { getString(it.labelResource()) }
    val actions = MaintenanceActionType.entries.associateWith { getString(it.labelResource()) }
    val labels = CsvJournalLabels(
        columns = listOf(
            Res.string.csv_column_date, Res.string.csv_column_aquarium, Res.string.csv_column_type, Res.string.csv_column_name,
            Res.string.csv_column_value, Res.string.csv_column_unit, Res.string.csv_column_note,
        ).map { getString(it) },
        measurement = getString(Res.string.csv_type_measurement),
        maintenance = getString(Res.string.csv_type_maintenance),
        observation = getString(Res.string.csv_type_observation),
        incident = getString(Res.string.csv_type_incident),
        task = getString(Res.string.csv_type_task),
        parameter = parameters::getValue,
        action = actions::getValue,
    )
    return buildCsvJournal(
        sessions = repository.observeTimeline(TimelineFilter()).first(),
        resolvedTasks = repository.observeResolvedTaskOccurrences().first(),
        aquariumNames = aquariums.associate { it.id to it.name },
        labels = labels,
        zone = zone,
        decimalSeparator = decimalSeparator,
    )
}
