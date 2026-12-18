package com.maximerollin.aqualog

import com.maximerollin.aqualog.shared.Aquarium
import com.maximerollin.aqualog.shared.BuiltInParameter
import com.maximerollin.aqualog.shared.EventType
import com.maximerollin.aqualog.shared.MaintenanceAction
import com.maximerollin.aqualog.shared.MaintenanceActionType
import com.maximerollin.aqualog.shared.Measurement
import com.maximerollin.aqualog.shared.ParameterDefinition
import com.maximerollin.aqualog.shared.Session
import com.maximerollin.aqualog.shared.SessionEvent
import com.maximerollin.aqualog.shared.TaskDate
import com.maximerollin.aqualog.shared.TaskOccurrence
import com.maximerollin.aqualog.shared.TaskResolution
import com.maximerollin.aqualog.shared.TimelineMeasurement
import com.maximerollin.aqualog.shared.TimelineSession
import com.maximerollin.aqualog.shared.VolumeUnit
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The journal as a spreadsheet of the person's region reads it. */
class CsvJournalTest {
    private val paris = ZoneId.of("Europe/Paris")
    private val salon = Aquarium("aq", "Salon", 120.0, VolumeUnit.LITERS, 0L)
    private val labels = CsvJournalLabels(
        columns = listOf("Date", "Aquarium", "Type", "Nom", "Valeur", "Unité", "Note"),
        measurement = "Mesure", maintenance = "Entretien", observation = "Observation", incident = "Incident", task = "Tâche",
        parameter = { if (it == BuiltInParameter.PH) "pH" else "Nitrates" },
        action = { "Changement d’eau" },
        author = "Auteur",
    )

    @Test
    fun `a comma region gets semicolons and decimal commas, a byte-order mark and Windows line ends`() {
        val csv = journal(decimalSeparator = ',')

        assertTrue(csv.startsWith("﻿Date;Aquarium;Type;Nom;Valeur;Unité;Note\r\n"))
        assertEquals(
            listOf(
                "2026-12-05 10:30;Salon;Mesure;Nitrates;10;mg/L;",
                "2026-12-05 10:30;Salon;Mesure;pH;7,20;;",
                "2026-12-05 10:30;Salon;Entretien;Changement d’eau;30,5;L;Prime",
                "2026-12-05 10:30;Salon;Observation;;;;Feuilles jaunes",
                "2026-12-07 09:00;Salon;Tâche;Nettoyer le filtre;;;",
            ),
            csv.removePrefix("﻿").split("\r\n").drop(1).dropLast(1),
        )
    }

    @Test
    fun `a point region gets commas and decimal points`() {
        val lines = journal(decimalSeparator = '.').split("\r\n")

        assertEquals("2026-12-05 10:30,Salon,Mesure,pH,7.20,,", lines[2])
    }

    @Test
    fun `text with the separator, quotes or line breaks is quoted, and none can start a formula`() {
        assertEquals("\"Eau; trouble\"", field("Eau; trouble", ';'))
        assertEquals("\"Le \"\"filtre\"\"\"", field("Le \"filtre\"", ';'))
        assertEquals("\"deux\nlignes\"", field("deux\nlignes", ';'))
        assertEquals("'=HYPERLINK(\"x\")".let { "\"" + it.replace("\"", "\"\"") + "\"" }, field("=HYPERLINK(\"x\")", ';'))
        assertEquals("'@SUM(A1)", field("@SUM(A1)", ';'))
        // A number we wrote ourselves stays a number.
        assertEquals("-1,5", field("-1,5", ';'))
    }

    @Test
    fun `a shared Aquarium says who did each line in a last column`() {
        val authors = mapOf("m1" to "Léa", "m2" to "Léa", "a" to "Max", "e" to "Ancien participant", "t" to "Léa")
        val csv = journal(decimalSeparator = ',', authorOf = { aquariumId, _, entityId -> authors[entityId].takeIf { aquariumId == "aq" } })

        val lines = csv.removePrefix("\uFEFF").split("\r\n").dropLast(1)
        assertEquals("Date;Aquarium;Type;Nom;Valeur;Unité;Note;Auteur", lines[0])
        assertEquals(
            listOf(
                "2026-12-05 10:30;Salon;Mesure;Nitrates;10;mg/L;;Léa",
                "2026-12-05 10:30;Salon;Mesure;pH;7,20;;;Léa",
                "2026-12-05 10:30;Salon;Entretien;Changement d’eau;30,5;L;Prime;Max",
                "2026-12-05 10:30;Salon;Observation;;;;Feuilles jaunes;Ancien participant",
                "2026-12-07 09:00;Salon;Tâche;Nettoyer le filtre;;;;Léa",
            ),
            lines.drop(1),
        )
    }

    @Test
    fun `a skipped Task is not in the journal`() {
        val csv = journal(decimalSeparator = ',', resolution = TaskResolution.IGNORED)

        assertTrue("Nettoyer le filtre" !in csv)
    }

    private fun journal(
        decimalSeparator: Char,
        resolution: TaskResolution = TaskResolution.COMPLETED,
        authorOf: (String, String?, String) -> String? = { _, _, _ -> null },
    ): String {
        val at = epoch(LocalDateTime.of(2026, 12, 5, 10, 30))
        val ph = definition("ph", BuiltInParameter.PH, "", 2, position = 1)
        val nitrate = definition("no3", BuiltInParameter.NITRATE, "mg/L", 0, position = 0)
        val session = TimelineSession(
            aquarium = salon,
            session = Session("s", "aq", at, at),
            measurements = listOf(
                TimelineMeasurement(Measurement("m1", "s", "ph", 7.2), ph),
                TimelineMeasurement(Measurement("m2", "s", "no3", 10.0), nitrate),
            ),
            maintenanceActions = listOf(MaintenanceAction("a", "s", MaintenanceActionType.WATER_CHANGE, 30.5, "L", "Prime")),
            events = listOf(SessionEvent("e", "s", EventType.OBSERVATION, "Feuilles jaunes")),
        )
        val task = TaskOccurrence(
            id = "t", taskId = "task", aquariumId = "aq", title = "Nettoyer le filtre", dueDate = TaskDate(2026, 12, 7),
            minuteOfDay = null, timeZoneId = "Europe/Paris", resolution = resolution,
            resolvedAtEpochMillis = epoch(LocalDateTime.of(2026, 12, 7, 9, 0)),
        )
        return buildCsvJournal(listOf(session), listOf(task), mapOf("aq" to "Salon"), labels, paris, decimalSeparator, authorOf)
    }

    private fun definition(id: String, parameter: BuiltInParameter, unit: String, precision: Int, position: Int) =
        ParameterDefinition(id, "aq", parameter, true, position, unit, precision, null, null)

    private fun epoch(time: LocalDateTime) = time.atZone(paris).toInstant().toEpochMilli()
}
