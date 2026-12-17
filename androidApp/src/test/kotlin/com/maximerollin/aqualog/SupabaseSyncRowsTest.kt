package com.maximerollin.aqualog

import com.maximerollin.aqualog.shared.Inhabitant
import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import com.maximerollin.aqualog.shared.SyncEntityType
import com.maximerollin.aqualog.shared.SyncOperation
import com.maximerollin.aqualog.shared.SyncOperationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import org.json.JSONObject

class SupabaseSyncRowsTest {
    private fun operation(id: Long, type: SyncEntityType, entityId: String, kind: SyncOperationKind = SyncOperationKind.UPSERT) =
        SyncOperation(id, "key-$id", type, entityId, kind, 0, 0L, 0L, 0L)

    @Test
    fun `an Aquarium updated before its first sync is still pushed before the rows that reference it`() {
        val operations = listOf(
            operation(1, SyncEntityType.AQUARIUM, "a"),
            operation(2, SyncEntityType.PARAMETER_DEFINITION, "p1"),
            operation(3, SyncEntityType.PARAMETER_DEFINITION, "p2"),
            operation(4, SyncEntityType.AQUARIUM, "a"),
        )
        assertEquals(listOf(4L, 2L, 3L), operations.inPushOrder().map { it.id })
    }

    @Test
    fun `a Session updated after creation keeps its place and sends its latest operation`() {
        val operations = listOf(
            operation(1, SyncEntityType.SESSION, "s"),
            operation(2, SyncEntityType.MEASUREMENT, "m"),
            operation(3, SyncEntityType.SESSION, "s"),
        )
        assertEquals(listOf(3L, 2L), operations.inPushOrder().map { it.id })
    }

    @Test
    fun `an inhabitant added to a new Aquarium is pushed after it`() {
        val operations = listOf(
            operation(1, SyncEntityType.AQUARIUM, "a"),
            operation(2, SyncEntityType.INHABITANT, "i"),
            operation(3, SyncEntityType.AQUARIUM, "a"),
        )
        assertEquals(listOf(3L, 2L), operations.inPushOrder().map { it.id })
    }

    @Test
    fun `an inhabitant round-trips through its row and an unknown family is skipped`() {
        val neons = Inhabitant("i1", "a", "neon", null, DrawingFamily.TETRA, 6, 10L)
        val custom = Inhabitant("i2", "a", null, "Maison", DrawingFamily.CICHLID, 2, 10L, 20L)
        val unknown = JSONObject(neons.toRemoteJson("account").toString()).put("id", "i3").put("family", "KRAKEN")

        val rows = listOf(neons.toRemoteJson("account"), custom.toRemoteJson("account"), unknown).withKnownFamily()

        assertEquals(listOf(neons, custom), rows.map { it.toInhabitant() })
    }

    @Test
    fun `a table larger than one page is read to its end`() {
        val rows = (0 until 1_250).toList()
        val offsets = mutableListOf<Int>()

        val read = readAllPages(pageSize = 500) { offset ->
            offsets += offset
            rows.drop(offset).take(500)
        }

        assertEquals(rows, read)
        assertEquals(listOf(0, 500, 1_000), offsets)
        assertEquals(listOf(0), mutableListOf<Int>().also { seen -> readAllPages(500) { seen += it; emptyList<Int>() } })
    }
}
