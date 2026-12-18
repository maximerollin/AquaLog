package com.maximerollin.aqualog.shared

data class Aquarium(
    val id: String,
    val name: String,
    val volume: Double,
    val volumeUnit: VolumeUnit,
    val createdAtEpochMillis: Long,
    val profile: AquariumProfile = AquariumProfile.ESTABLISHED,
    val isArchived: Boolean = false,
    /**
     * Server-computed: the Aquarium's owner has an active Pro entitlement, so Pro applies to it for every participant.
     * Never pushed; refreshed by each pull, and false for a local copy that is not synced.
     */
    val proCovered: Boolean = false,
    /**
     * The signed-in account is a Member: the Aquarium belongs to someone else, who alone archives and shares it. Set by
     * each pull, never pushed. Such a copy lives with the account: it goes when the account leaves or signs out.
     */
    val isMember: Boolean = false,
    /**
     * Server-owned like [isMember]: the owner deleted their account. The Aquarium has no owner and no Pro until a
     * Member recovers it; meanwhile everyone keeps using it.
     */
    val awaitingRecovery: Boolean = false,
)

/** Someone who shares an Aquarium. [displayName] is null until they chose one. */
data class AquariumParticipant(
    val aquariumId: String,
    val accountId: String,
    val isOwner: Boolean,
    val displayName: String?,
)

/** The owner included; the server enforces it. */
const val MAX_AQUARIUM_PARTICIPANTS = 6

/**
 * Whether Pro applies to [aquarium]: the account's own Pro, or the owner's Pro covering it ([Aquarium.proCovered]).
 * Per-Aquarium features read this (history beyond 90 days, advanced analyses, weekly summary details, widgets);
 * account features (number of Aquariums, purchase) read the account's Pro alone.
 */
fun proApplies(aquarium: Aquarium?, accountProActive: Boolean): Boolean =
    accountProActive || aquarium?.proCovered == true

enum class AquariumCreationAccess {
    FREE,
    PRO,
}

/** Aquariums a Free user keeps in use at once; archived ones do not count, and Pro has no limit. */
const val FREE_AQUARIUM_LIMIT = 2

class FreeAquariumLimitReached : IllegalStateException("Free supports $FREE_AQUARIUM_LIMIT Aquariums")

data class AquariumSetup(
    val aquarium: Aquarium,
    val parameters: List<ParameterDefinition>,
)

enum class VolumeUnit(val storageValue: String) {
    LITERS("liters"),
    US_GALLONS("us_gallons");

    companion object {
        fun fromStorageValue(value: String): VolumeUnit =
            entries.first { it.storageValue == value }
    }
}
