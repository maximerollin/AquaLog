package com.maximerollin.aqualog.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the Chronologie says of who did an entry. */
class AuthorshipTest {
    private val me = AquariumParticipant("salon", "me", isOwner = true, displayName = "Max")
    private val lea = AquariumParticipant("salon", "lea", isOwner = false, displayName = "Léa")
    private val unnamed = AquariumParticipant("salon", "sam", isOwner = false, displayName = null)
    private val shared = listOf(me, lea, unnamed)

    @Test
    fun `an Aquarium that is not shared says nothing, whoever wrote the entry`() {
        assertNull(entryAuthor("me", changedHere = false, ownAccountId = "me", participants = listOf(me)))
        assertNull(entryAuthor(null, changedHere = false, ownAccountId = "me", participants = listOf(me)))
        assertNull(entryAuthor("lea", changedHere = false, ownAccountId = "me", participants = emptyList()))
        assertNull(entryAuthor("lea", changedHere = false, ownAccountId = null, participants = shared))
    }

    @Test
    fun `a shared Aquarium names each participant`() {
        assertEquals(EntryAuthor.You, entryAuthor("me", changedHere = false, ownAccountId = "me", participants = shared))
        assertEquals(EntryAuthor.Participant("Léa"), entryAuthor("lea", changedHere = false, ownAccountId = "me", participants = shared))
        assertEquals(EntryAuthor.Participant(null), entryAuthor("sam", changedHere = false, ownAccountId = "me", participants = shared))
    }

    @Test
    fun `an entry changed here and not yet synced is this account's`() {
        assertEquals(EntryAuthor.You, entryAuthor(null, changedHere = true, ownAccountId = "me", participants = shared))
    }

    @Test
    fun `someone who left or deleted their account is a former participant`() {
        assertEquals(EntryAuthor.FormerParticipant, entryAuthor("gone", changedHere = false, ownAccountId = "me", participants = shared))
        assertEquals(EntryAuthor.FormerParticipant, entryAuthor(null, changedHere = false, ownAccountId = "me", participants = shared))
        // A known author wins over a pending edit here: editing Léa's Session keeps it hers.
        assertEquals(EntryAuthor.Participant("Léa"), entryAuthor("lea", changedHere = true, ownAccountId = "me", participants = shared))
    }
}
