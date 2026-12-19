package com.maximerollin.aqualog.shared

/**
 * The link a QR code carries. The token stays after the `#`: a browser never sends that part, so the site that
 * shows « install Aquagenda » cannot log it. The token opens an Aquarium to whoever holds it, so it must not reach a
 * log, an analytics event or a crash report either.
 */
object InvitationLink {
    const val HOST = "aquagenda-website.vercel.app"

    /** The site's languages; French is at its root. */
    private val prefixes = mapOf("fr" to "", "en" to "en/", "de" to "de/", "it" to "it/", "es" to "es/")
    private val pattern = Regex("https://${Regex.escape(HOST)}/(?:(?:en|de|it|es)/)?join/?(?:#(.*))?", RegexOption.IGNORE_CASE)
    private val token = Regex("[A-Za-z0-9_-]{32}")

    /** [language] only chooses the page a phone without the app shows; English for one the site does not have. */
    fun of(token: String, language: String): String = "https://$HOST/${prefixes[language] ?: "en/"}join/#$token"

    fun isInvitation(link: String): Boolean = pattern.matches(link.trim())

    /** The token of an invitation link; null when [link] is something else or its token is cut or altered. */
    fun tokenIn(link: String): String? = pattern.matchEntire(link.trim())?.groupValues?.get(1)?.takeIf(token::matches)
}

enum class InvitationStatus(val wireValue: String) {
    CREATED("created"),
    READY("ready"),
    JOINED("joined"),
    OWNER("owner"),
    ALREADY_MEMBER("already_member"),
    FULL("full"),
    AQUARIUM_LIMIT("aquarium_limit"),
    NAME_REQUIRED("name_required"),
    EXPIRED("expired"),
    INVALID("invalid"),

    /** Not the account's Aquarium, archived, or not synchronized yet. */
    UNAVAILABLE("unavailable"),
    ;

    companion object {
        /** A status added by a later server refuses rather than lets through. */
        fun fromWireValue(value: String): InvitationStatus = entries.firstOrNull { it.wireValue == value } ?: UNAVAILABLE
    }
}

/** The server's answer about an invitation; which fields are set depends on [status]. */
data class InvitationAnswer(
    val status: InvitationStatus,
    val token: String? = null,
    val aquariumId: String? = null,
    val aquariumName: String? = null,
    val ownerName: String? = null,
    val expiresAtEpochMillis: Long? = null,
)

/** What recovering an Aquarium whose owner deleted their account came to. */
enum class RecoveryStatus(val wireValue: String) {
    /** The account is now the owner. */
    RECOVERED("recovered"),

    /** Another Member recovered it first: the account stays a Member. */
    TAKEN("taken"),

    /** The account is no longer in the Aquarium, or the Aquarium is gone. */
    UNAVAILABLE("unavailable");

    companion object {
        fun fromWireValue(value: String): RecoveryStatus = entries.firstOrNull { it.wireValue == value } ?: UNAVAILABLE
    }
}

/** A link the owner can show. */
data class ActiveInvitation(val token: String, val expiresAtEpochMillis: Long)

/** What the name field starts with: the name others already see, else the Google account's, else nothing. */
data class DisplayName(val saved: String?, val suggested: String?)

/** Throws the same exceptions as [SyncBackend]. */
interface AquariumSharingGateway {
    suspend fun displayName(session: SyncSession): String?
    suspend fun suggestedName(session: SyncSession): String?
    suspend fun saveDisplayName(session: SyncSession, name: String)
    suspend fun createInvitation(session: SyncSession, aquariumId: String): InvitationAnswer
    suspend fun revokeInvitation(session: SyncSession, aquariumId: String)
    suspend fun previewInvitation(session: SyncSession, token: String): InvitationAnswer
    suspend fun acceptInvitation(session: SyncSession, token: String): InvitationAnswer
    suspend fun leave(session: SyncSession, aquariumId: String)
    suspend fun removeMember(session: SyncSession, aquariumId: String, accountId: String)
    suspend fun recoverAquarium(session: SyncSession, aquariumId: String): RecoveryStatus

    /** Everything on while the participant never changed them. */
    suspend fun activityNotifications(session: SyncSession, aquariumId: String): ActivityNotificationSettings
    suspend fun saveActivityNotifications(session: SyncSession, aquariumId: String, settings: ActivityNotificationSettings)
}

/** Keeps invitation tokens on this device, encrypted. The server only has their hash, so it cannot give them back. */
interface InvitationTokenStorage {
    suspend fun ownedToken(aquariumId: String): String?
    suspend fun saveOwnedToken(aquariumId: String, token: String?)

    /** The invitation being answered: signing in can leave the app for an e-mail, and Android may close it meanwhile. */
    suspend fun pendingToken(): String?
    suspend fun savePendingToken(token: String?)
}

sealed interface SharingResult<out T> {
    data class Success<T>(val value: T) : SharingResult<T>

    /** No account on this device, or its session has to be renewed. */
    data object SignedOut : SharingResult<Nothing>
    data object Offline : SharingResult<Nothing>
    data object Failed : SharingResult<Nothing>
}

const val MAX_DISPLAY_NAME_LENGTH = 40

/** Sharing an Aquarium. Every step needs the server, which decides; nothing here is queued for later. */
class AquariumSharingCoordinator(
    private val gateway: AquariumSharingGateway,
    private val sessionProvider: SyncSessionProvider,
    private val tokens: InvitationTokenStorage,
    private val repository: AquariumRepository,
    private val synchronize: suspend () -> SyncRunResult,
) {
    suspend fun displayName(): SharingResult<DisplayName> = call { session ->
        val saved = gateway.displayName(session)
        DisplayName(saved, suggested = if (saved == null) gateway.suggestedName(session)?.take(MAX_DISPLAY_NAME_LENGTH) else null)
    }

    suspend fun saveDisplayName(name: String): SharingResult<Unit> = call { session ->
        gateway.saveDisplayName(session, name.trim().take(MAX_DISPLAY_NAME_LENGTH))
    }.also { if (it is SharingResult.Success) synchronize() }

    /**
     * The link already shown for [aquariumId] while it works, so opening the screen again does not break one sent
     * earlier; otherwise a new one.
     */
    suspend fun openInvitation(aquariumId: String): SharingResult<InvitationAnswer> {
        val known = tokens.ownedToken(aquariumId) ?: return createInvitation(aquariumId)
        val state = call { gateway.previewInvitation(it, known) }
        if (state !is SharingResult.Success) return state
        return if (state.value.status == InvitationStatus.OWNER && state.value.aquariumId == aquariumId) {
            SharingResult.Success(state.value.copy(status = InvitationStatus.CREATED, token = known))
        } else {
            createInvitation(aquariumId)
        }
    }

    /** Replaces the previous link, which stops working. */
    suspend fun createInvitation(aquariumId: String): SharingResult<InvitationAnswer> {
        val first = call { gateway.createInvitation(it, aquariumId) }
        // Created offline or seconds ago, the Aquarium may not have reached the server yet.
        val answer = if (first is SharingResult.Success && first.value.status == InvitationStatus.UNAVAILABLE) {
            synchronize()
            call { gateway.createInvitation(it, aquariumId) }
        } else {
            first
        }
        if (answer is SharingResult.Success) answer.value.token?.let { tokens.saveOwnedToken(aquariumId, it) }
        return answer
    }

    suspend fun revokeInvitation(aquariumId: String): SharingResult<Unit> =
        call { gateway.revokeInvitation(it, aquariumId) }
            .also { if (it is SharingResult.Success) tokens.saveOwnedToken(aquariumId, null) }

    /** Also turns off the link, which would let them straight back in. */
    suspend fun removeMember(aquariumId: String, accountId: String): SharingResult<Unit> =
        call { gateway.removeMember(it, aquariumId, accountId) }.also {
            if (it is SharingResult.Success) {
                tokens.saveOwnedToken(aquariumId, null)
                synchronize()
            }
        }

    suspend fun pendingInvitation(): String? = tokens.pendingToken()

    suspend fun dropInvitation() = tokens.savePendingToken(null)

    /** Who invites, and to which Aquarium. Joins nothing. The invitation is kept until it is answered. */
    suspend fun previewInvitation(token: String): SharingResult<InvitationAnswer> {
        tokens.savePendingToken(token)
        return call { gateway.previewInvitation(it, token) }.also { forgetOnceSettled(it) }
    }

    suspend fun acceptInvitation(token: String): SharingResult<InvitationAnswer> {
        // The Free limit counts the Aquariums the server knows: those created here must be there first.
        synchronize()
        val result = call { gateway.acceptInvitation(it, token) }
        forgetOnceSettled(result)
        if (result is SharingResult.Success && result.value.status == InvitationStatus.JOINED) synchronize()
        return result
    }

    private suspend fun forgetOnceSettled(result: SharingResult<InvitationAnswer>) {
        if (result is SharingResult.Success && result.value.status in settled) dropInvitation()
    }

    /** What this phone still had to send goes first: once out, the server would refuse it. */
    suspend fun leave(aquariumId: String): SharingResult<Unit> {
        synchronize()
        return call { gateway.leave(it, aquariumId) }
            .also { if (it is SharingResult.Success) repository.forgetSharedAquarium(aquariumId) }
    }

    /**
     * The owner deleted their account: the first Member to recover the Aquarium becomes its owner. What this phone
     * still had to send goes first, and the pull after it brings the new owner.
     */
    suspend fun recover(aquariumId: String): SharingResult<RecoveryStatus> {
        synchronize()
        return call { gateway.recoverAquarium(it, aquariumId) }.also { if (it is SharingResult.Success) synchronize() }
    }

    /** What the other participants' activity in [aquariumId] tells this account, on all its phones (#102). */
    suspend fun activityNotifications(aquariumId: String): SharingResult<ActivityNotificationSettings> =
        call { gateway.activityNotifications(it, aquariumId) }

    suspend fun saveActivityNotifications(aquariumId: String, settings: ActivityNotificationSettings): SharingResult<Unit> =
        call { gateway.saveActivityNotifications(it, aquariumId, settings) }

    /** Nothing more can be done with the invitation; the others can change (a name given, Pro bought, a place freed). */
    private val settled = setOf(
        InvitationStatus.JOINED, InvitationStatus.ALREADY_MEMBER, InvitationStatus.OWNER,
        InvitationStatus.EXPIRED, InvitationStatus.INVALID,
    )

    private suspend fun <T> call(request: suspend (SyncSession) -> T): SharingResult<T> = try {
        val session = sessionProvider.currentSession()
        when {
            session == null -> SharingResult.SignedOut
            else -> try {
                SharingResult.Success(request(session))
            } catch (_: CloudAuthenticationExpiredException) {
                val renewed = sessionProvider.refreshSession(session)
                if (renewed == null) SharingResult.SignedOut else SharingResult.Success(request(renewed))
            }
        }
    } catch (_: CloudAuthenticationExpiredException) {
        SharingResult.SignedOut
    } catch (_: SyncNetworkException) {
        SharingResult.Offline
    } catch (_: SyncServerException) {
        SharingResult.Failed
    } catch (_: SyncConflictException) {
        SharingResult.Failed
    }
}
