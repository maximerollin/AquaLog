package com.maximerollin.aqualog.shared

/** Who did an entry of a shared Aquarium: a Session, or a Tâche done, skipped or moved. */
sealed interface EntryAuthor {
    data object You : EntryAuthor

    /** [name] is null for a participant who has not chosen one. */
    data class Participant(val name: String?) : EntryAuthor

    /** Someone who left the Aquarium or deleted their account (« Ancien participant »). */
    data object FormerParticipant : EntryAuthor
}

/**
 * Who did an entry of an Aquarium shared by [participants], whose server author is [authorId]. Null when the Aquarium
 * is not shared (one participant, or none known before the first pull) or without an account: nothing is said then.
 *
 * [changedHere]: the entry has a change the server has not accepted yet. The server names the author of a row once
 * pushed, so until then a missing author is this account. Once synced, a missing author is an account that was deleted.
 */
fun entryAuthor(
    authorId: String?,
    changedHere: Boolean,
    ownAccountId: String?,
    participants: List<AquariumParticipant>,
): EntryAuthor? {
    if (ownAccountId == null || participants.size < 2) return null
    return when {
        authorId == ownAccountId || (authorId == null && changedHere) -> EntryAuthor.You
        authorId == null -> EntryAuthor.FormerParticipant
        else -> participants.firstOrNull { it.accountId == authorId }?.let { EntryAuthor.Participant(it.displayName) }
            ?: EntryAuthor.FormerParticipant
    }
}
