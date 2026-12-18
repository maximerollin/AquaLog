package com.maximerollin.aqualog

import com.maximerollin.aqualog.shared.AquariumParticipant
import com.maximerollin.aqualog.shared.AquariumTask
import com.maximerollin.aqualog.shared.EventType
import com.maximerollin.aqualog.shared.MaintenanceAction
import com.maximerollin.aqualog.shared.MaintenanceActionType
import com.maximerollin.aqualog.shared.Measurement
import com.maximerollin.aqualog.shared.Session
import com.maximerollin.aqualog.shared.SessionEvent
import com.maximerollin.aqualog.shared.TaskDate
import com.maximerollin.aqualog.shared.TaskOccurrence
import com.maximerollin.aqualog.shared.TaskRecurrence
import com.maximerollin.aqualog.shared.TaskResolution
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

/** Rows of a shared Aquarium: pro_covered and created_by are read from the pull, never sent back. */
class SupabasePullRowsTest {
    private val author = "6f1c1d2e-0000-4000-8000-000000000001"

    private fun aquariumRow() = JSONObject()
        .put("id", "a").put("account_id", "owner").put("name", "Bac").put("volume", 60.0)
        .put("volume_unit", "liters").put("created_at_epoch_millis", 10L).put("profile", "established")
        .put("is_archived", false).put("photo_id", JSONObject.NULL)

    @Test
    fun `an Aquarium reads the owner's Pro coverage, false when absent or null`() {
        assertTrue(aquariumRow().put("pro_covered", true).toAquarium("owner").proCovered)
        assertFalse(aquariumRow().put("pro_covered", false).toAquarium("owner").proCovered)
        assertFalse(aquariumRow().put("pro_covered", JSONObject.NULL).toAquarium("owner").proCovered)
        // A server from before shared Aquariums sends no such key.
        assertFalse(aquariumRow().toAquarium("owner").proCovered)
        assertEquals("Bac", aquariumRow().toAquarium("owner").name)
    }

    @Test
    fun `an Aquarium under another account is one this account is a Member of`() {
        assertFalse(aquariumRow().toAquarium("owner").isMember)
        assertTrue(aquariumRow().toAquarium("someone-else").isMember)
    }

    @Test
    fun `an Aquarium waits for recovery while the server has a date for it`() {
        assertTrue(aquariumRow().put("awaiting_recovery_since", "2026-12-18T10:00:00+00:00").toAquarium("lea").awaitingRecovery)
        assertFalse(aquariumRow().put("awaiting_recovery_since", JSONObject.NULL).toAquarium("lea").awaitingRecovery)
        // A server from before recovery sends no such key.
        assertFalse(aquariumRow().toAquarium("lea").awaitingRecovery)
    }

    @Test
    fun `a participant reads their role and name, null until they chose one`() {
        val row = JSONObject().put("aquarium_id", "a").put("account_id", "lea").put("role", "member")
        assertEquals(AquariumParticipant("a", "lea", isOwner = false, "Léa"), row.toParticipant(mapOf("lea" to "Léa")))
        assertEquals(AquariumParticipant("a", "max", isOwner = true, null), row.put("account_id", "max").put("role", "owner").toParticipant(emptyMap()))
    }

    @Test
    fun `each row reads its author, null when absent or null`() {
        val session = Session("s", "a", 20L, 21L)
        val measurement = Measurement("m", "s", "p", 7.1)
        val action = MaintenanceAction("ma", "s", MaintenanceActionType.WATER_CHANGE, 20.0, "%", null)
        val event = SessionEvent("e", "s", EventType.OBSERVATION, "Eau claire")
        val task = AquariumTask("t", "a", "Filtre", TaskRecurrence.WEEKLY, 14)
        val occurrence = TaskOccurrence("o", "t", "a", "Filtre", TaskDate(2026, 12, 14), 600, "Europe/Paris", null, null)
        // The rows as pushed: the client never sends created_by, the server fills it.
        val rows = listOf(
            session.toRemoteJson("member"), measurement.toRemoteJson("member"), action.toRemoteJson("member"),
            event.toRemoteJson("member"), task.toRemoteJson("member"), occurrence.toRemoteJson("member"),
        )
        rows.forEach { assertFalse(it.has("created_by")) }
        fun parse(rows: List<JSONObject>) = listOf(
            rows[0].toSession().createdBy, rows[1].toMeasurement().createdBy, rows[2].toMaintenanceAction().createdBy,
            rows[3].toSessionEvent().createdBy, rows[4].toTask().createdBy, rows[5].toTaskOccurrence().createdBy,
        )

        assertEquals(List(6) { null }, parse(rows))
        assertEquals(List(6) { null }, parse(rows.map { JSONObject(it.toString()).put("created_by", JSONObject.NULL) }))
        val pulled = rows.map { JSONObject(it.toString()).put("created_by", author) }
        assertEquals(List(6) { author }, parse(pulled))

        // The rest of each row reads as before.
        assertEquals(session.copy(createdBy = author), pulled[0].toSession())
        assertEquals(measurement.copy(createdBy = author), pulled[1].toMeasurement())
        assertEquals(action.copy(createdBy = author), pulled[2].toMaintenanceAction())
        assertEquals(event.copy(createdBy = author), pulled[3].toSessionEvent())
        assertEquals(task.copy(createdBy = author), pulled[4].toTask())
        assertEquals(occurrence.copy(createdBy = author), pulled[5].toTaskOccurrence())
    }

    @Test
    fun `an Occurrence reads who resolved it, never sends it, and reads null from a server without the column`() {
        val occurrence = TaskOccurrence(
            "o", "t", "a", "Filtre", TaskDate(2026, 12, 14), 600, "Europe/Paris", TaskResolution.COMPLETED, 30L,
        )
        val pushed = occurrence.copy(resolvedBy = "member").toRemoteJson("owner")

        assertFalse(pushed.has("resolved_by"))
        assertNull(pushed.toTaskOccurrence().resolvedBy)
        assertEquals(occurrence.copy(resolvedBy = "member"), JSONObject(pushed.toString()).put("resolved_by", "member").toTaskOccurrence())
    }

    @Test
    fun `a pushed Aquarium carries neither the server's coverage nor its former photo`() {
        val pushed = aquariumRow().put("pro_covered", true).put("photo_id", "p1").toAquarium("owner").toRemoteJson("owner")
        assertFalse(pushed.has("pro_covered"))
        // Without the key the server keeps its value, still read by older apps.
        assertFalse(pushed.has("photo_id"))
        assertNull(pushed.opt("created_by"))
    }
}
