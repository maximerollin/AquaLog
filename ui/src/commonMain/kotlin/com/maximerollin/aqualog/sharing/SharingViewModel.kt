package com.maximerollin.aqualog.sharing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maximerollin.aqualog.shared.ActiveInvitation
import com.maximerollin.aqualog.shared.ActivityNotificationSettings
import com.maximerollin.aqualog.shared.Aquarium
import com.maximerollin.aqualog.shared.AquariumSharingCoordinator
import com.maximerollin.aqualog.shared.DisabledProductTelemetry
import com.maximerollin.aqualog.shared.InvitationAnswer
import com.maximerollin.aqualog.shared.InvitationLink
import com.maximerollin.aqualog.shared.InvitationStatus
import com.maximerollin.aqualog.shared.MAX_DISPLAY_NAME_LENGTH
import com.maximerollin.aqualog.shared.ProductEvent
import com.maximerollin.aqualog.shared.ProductTelemetry
import com.maximerollin.aqualog.shared.RecoveryStatus
import com.maximerollin.aqualog.shared.SharingResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SharingStep {
    CLOSED,
    LOADING,

    /** Sharing needs an account: it is created first, then the step resumes. */
    ACCOUNT,

    /** The name the other participants will see. */
    NAME,
    INVITATION,

    /** The link was turned off; another can be made. */
    NO_INVITATION,
    FULL,

    /** What a Member sees: who shares the Aquarium, and leaving it. */
    MEMBER,

    /** An invitation was opened: who invites, where, and the choice to join. */
    JOIN,

    /** Joining would be a third Aquarium for a Free account. */
    JOIN_LIMIT,
    JOIN_REFUSED,
    JOINED,

    /** The owner deleted their account: recover the Aquarium, leave it, or decide later. */
    RECOVERY,
    RECOVERED,

    /** Another Member recovered it first. */
    RECOVERY_TAKEN,

    /** What the other participants' activity in the Aquarium tells this account (#102). */
    NOTIFICATIONS,
}

/** Why an invitation leads nowhere. */
enum class JoinRefusal { EXPIRED, INVALID, FULL, OWN_AQUARIUM, ALREADY_MEMBER, NOT_AN_INVITATION, SCANNER_UNAVAILABLE }

enum class SharingError { OFFLINE, FAILED }

data class SharingUiState(
    val step: SharingStep = SharingStep.CLOSED,
    /** The Aquarium being shared; null while answering an invitation or only editing the name. */
    val aquarium: Aquarium? = null,
    /** The invitation being answered, as far as it is known. */
    val isJoining: Boolean = false,
    val joinAquariumId: String? = null,
    val joinAquariumName: String? = null,
    val joinOwnerName: String? = null,
    val refusal: JoinRefusal? = null,
    val invitation: ActiveInvitation? = null,
    val nameInput: String = "",
    /** Opened for the activity notifications: [notifications] once loaded. */
    val isNotifications: Boolean = false,
    val notifications: ActivityNotificationSettings? = null,
    val isWorking: Boolean = false,
    val error: SharingError? = null,
) {
    val canSaveName: Boolean get() = nameInput.isNotBlank() && !isWorking
}

/**
 * Sharing an Aquarium and answering an invitation, apart from [com.maximerollin.aqualog.HomeViewModel]: it only lives while its sheet is open. Every
 * step asks the server, so an error keeps the sheet where it is with a way to try again.
 */
class SharingViewModel(
    private val coordinator: AquariumSharingCoordinator,
    /** False hides inviting in a build where sharing is not released; a Member still sees and leaves their Aquarium. */
    val canInvite: Boolean,
    private val telemetry: ProductTelemetry = DisabledProductTelemetry,
) : ViewModel() {
    private val mutableUiState = MutableStateFlow(SharingUiState())
    val uiState: StateFlow<SharingUiState> = mutableUiState.asStateFlow()
    private var work: Job? = null

    /** The invitation being answered. Not in the state: nothing on screen needs it. */
    private var joiningToken: String? = null

    /** Aquariums whose recovery was put off: offered again at the next start, not before. */
    private val postponedRecoveries = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            val pending = coordinator.pendingInvitation()
            // Opened meanwhile by a link, the sheet is about that one.
            if (pending != null && mutableUiState.value.step == SharingStep.CLOSED) join(pending)
        }
    }

    /** A link opened from outside, or the content of a scanned QR code. */
    fun openInvitation(link: String) {
        val token = InvitationLink.tokenIn(link)
        when {
            token != null -> join(token)
            InvitationLink.isInvitation(link) -> refuse(JoinRefusal.INVALID)
            else -> refuse(JoinRefusal.NOT_AN_INVITATION)
        }
    }

    fun reportScannerUnavailable() = refuse(JoinRefusal.SCANNER_UNAVAILABLE)

    private fun join(token: String) {
        show(SharingUiState(SharingStep.LOADING, isJoining = true))
        joiningToken = token
        loadJoin(token)
    }

    private fun refuse(refusal: JoinRefusal) =
        show(SharingUiState(SharingStep.JOIN_REFUSED, isJoining = true, refusal = refusal))

    private fun loadJoin(token: String) = run({ coordinator.previewInvitation(token) }, ::showJoin)

    fun acceptInvitation() {
        val token = joiningToken ?: return
        run({ coordinator.acceptInvitation(token) }, ::showJoin)
    }

    private fun showJoin(answer: InvitationAnswer) {
        mutableUiState.update {
            it.copy(
                joinAquariumId = answer.aquariumId, joinAquariumName = answer.aquariumName, joinOwnerName = answer.ownerName,
            )
        }
        when (answer.status) {
            InvitationStatus.READY -> step(SharingStep.JOIN)
            InvitationStatus.NAME_REQUIRED -> loadName()
            InvitationStatus.AQUARIUM_LIMIT -> step(SharingStep.JOIN_LIMIT)
            InvitationStatus.JOINED -> {
                telemetry.record(ProductEvent.InvitationAccepted)
                step(SharingStep.JOINED)
            }
            InvitationStatus.ALREADY_MEMBER -> step(SharingStep.JOIN_REFUSED, JoinRefusal.ALREADY_MEMBER)
            InvitationStatus.OWNER -> step(SharingStep.JOIN_REFUSED, JoinRefusal.OWN_AQUARIUM)
            InvitationStatus.FULL -> step(SharingStep.JOIN_REFUSED, JoinRefusal.FULL)
            InvitationStatus.EXPIRED -> step(SharingStep.JOIN_REFUSED, JoinRefusal.EXPIRED)
            InvitationStatus.INVALID -> step(SharingStep.JOIN_REFUSED, JoinRefusal.INVALID)
            InvitationStatus.CREATED, InvitationStatus.UNAVAILABLE -> mutableUiState.update { it.copy(error = SharingError.FAILED) }
        }
    }

    private fun step(step: SharingStep, refusal: JoinRefusal? = null) =
        mutableUiState.update { it.copy(step = step, refusal = refusal) }

    fun open(aquarium: Aquarium) {
        when {
            aquarium.awaitingRecovery -> show(SharingUiState(SharingStep.RECOVERY, aquarium))
            aquarium.isMember -> show(SharingUiState(SharingStep.MEMBER, aquarium))
            !canInvite -> show(SharingUiState(SharingStep.NO_INVITATION, aquarium))
            else -> {
                show(SharingUiState(SharingStep.LOADING, aquarium))
                loadInvitation()
            }
        }
    }

    /** From More, for a shared Aquarium: what its other participants' activity tells this account. */
    fun openNotifications(aquarium: Aquarium) {
        show(SharingUiState(SharingStep.LOADING, aquarium, isNotifications = true))
        loadNotifications()
    }

    private fun loadNotifications() {
        val aquarium = mutableUiState.value.aquarium ?: return
        run({ coordinator.activityNotifications(aquarium.id) }) { settings ->
            mutableUiState.update { it.copy(step = SharingStep.NOTIFICATIONS, notifications = settings) }
        }
    }

    fun setSessionNotifications(on: Boolean) = changeNotifications { it.copy(sessions = on) }

    fun setInhabitantNotifications(on: Boolean) = changeNotifications { it.copy(inhabitants = on) }

    fun setTaskNotifications(on: Boolean) = changeNotifications { it.copy(tasks = on) }

    fun setTaskNotifications(taskId: String, on: Boolean) =
        changeNotifications { it.copy(mutedTaskIds = if (on) it.mutedTaskIds - taskId else it.mutedTaskIds + taskId) }

    /**
     * Shown at once and saved; put back as it was when the server refuses. One save at a time (the switches wait for
     * it), so two quick changes cannot reach the server in the wrong order.
     */
    private fun changeNotifications(change: (ActivityNotificationSettings) -> ActivityNotificationSettings) {
        val state = mutableUiState.value
        val aquarium = state.aquarium ?: return
        val before = state.notifications ?: return
        val after = change(before)
        if (state.isWorking || after == before) return
        mutableUiState.update { it.copy(notifications = after) }
        run({
            coordinator.saveActivityNotifications(aquarium.id, after).also { result ->
                if (result !is SharingResult.Success) mutableUiState.update { it.copy(notifications = before) }
            }
        }) {
            before.mutedIn(after).forEach { telemetry.record(ProductEvent.ActivityNotificationsMuted(it)) }
        }
    }

    /** From More: the name alone, without an Aquarium. */
    fun editName() {
        show(SharingUiState(SharingStep.LOADING))
        loadName()
    }

    /**
     * Offered without being asked, once per start, while the owner's account is gone and nobody recovered the
     * Aquarium yet. Never over something already on screen.
     */
    fun offerRecovery(aquarium: Aquarium) {
        if (aquarium.awaitingRecovery && aquarium.id !in postponedRecoveries && mutableUiState.value.step == SharingStep.CLOSED) {
            show(SharingUiState(SharingStep.RECOVERY, aquarium))
        }
    }

    fun recover() {
        val aquarium = mutableUiState.value.aquarium ?: return
        run({ coordinator.recover(aquarium.id) }) { status ->
            when (status) {
                RecoveryStatus.RECOVERED -> {
                    telemetry.record(ProductEvent.AquariumRecovered)
                    step(SharingStep.RECOVERED)
                }
                RecoveryStatus.TAKEN -> step(SharingStep.RECOVERY_TAKEN)
                RecoveryStatus.UNAVAILABLE -> mutableUiState.update { it.copy(error = SharingError.FAILED) }
            }
        }
    }

    /**
     * Closing an invitation is saying no to it: it does not come back at the next start. Closing a recovery only puts
     * it off.
     */
    fun close() {
        if (joiningToken != null) viewModelScope.launch { coordinator.dropInvitation() }
        val state = mutableUiState.value
        if (state.step == SharingStep.RECOVERY) state.aquarium?.let { postponedRecoveries += it.id }
        show(SharingUiState())
    }

    private fun show(state: SharingUiState) {
        work?.cancel()
        joiningToken = null
        mutableUiState.value = state
    }

    /** Again after an error, and once the account asked for is there. */
    fun retry() {
        mutableUiState.update { it.copy(step = SharingStep.LOADING, error = null) }
        val token = joiningToken
        when {
            token != null -> loadJoin(token)
            mutableUiState.value.isNotifications -> loadNotifications()
            mutableUiState.value.aquarium == null -> loadName()
            else -> loadInvitation()
        }
    }

    fun updateName(value: String) =
        mutableUiState.update { it.copy(nameInput = value.take(MAX_DISPLAY_NAME_LENGTH), error = null) }

    fun saveName() {
        val state = mutableUiState.value
        if (!state.canSaveName) return
        run({ coordinator.saveDisplayName(state.nameInput) }) {
            when {
                // The name was the only thing missing: the person already said yes.
                joiningToken != null -> acceptInvitation()
                state.aquarium == null -> close()
                else -> retry()
            }
        }
    }

    fun createInvitation() {
        val aquarium = mutableUiState.value.aquarium ?: return
        run({ coordinator.createInvitation(aquarium.id) }, ::showAnswer)
    }

    fun revokeInvitation() {
        val aquarium = mutableUiState.value.aquarium ?: return
        run({ coordinator.revokeInvitation(aquarium.id) }) { showNoInvitation() }
    }

    /** The server turns the link off with it: shown as it is, the link would look usable. */
    fun removeMember(accountId: String) {
        val aquarium = mutableUiState.value.aquarium ?: return
        run({ coordinator.removeMember(aquarium.id, accountId) }) {
            telemetry.record(ProductEvent.MemberRemoved)
            showNoInvitation()
        }
    }

    fun leave() {
        val aquarium = mutableUiState.value.aquarium ?: return
        run({ coordinator.leave(aquarium.id) }) {
            telemetry.record(ProductEvent.MemberLeft)
            show(SharingUiState())
        }
    }

    private fun showNoInvitation() =
        mutableUiState.update { it.copy(step = SharingStep.NO_INVITATION, invitation = null) }

    private fun loadInvitation() {
        val aquarium = mutableUiState.value.aquarium ?: return
        run({ coordinator.openInvitation(aquarium.id) }, ::showAnswer)
    }

    private fun loadName() = run({ coordinator.displayName() }) { name ->
        mutableUiState.update { it.copy(step = SharingStep.NAME, nameInput = name.saved ?: name.suggested.orEmpty()) }
    }

    private fun showAnswer(answer: InvitationAnswer) {
        val token = answer.token
        val expiresAt = answer.expiresAtEpochMillis
        when {
            answer.status == InvitationStatus.CREATED && token != null && expiresAt != null -> {
                telemetry.record(ProductEvent.InvitationShown)
                mutableUiState.update {
                    it.copy(step = SharingStep.INVITATION, invitation = ActiveInvitation(token, expiresAt))
                }
            }
            answer.status == InvitationStatus.NAME_REQUIRED -> loadName()
            answer.status == InvitationStatus.FULL -> mutableUiState.update { it.copy(step = SharingStep.FULL, invitation = null) }
            else -> mutableUiState.update { it.copy(error = SharingError.FAILED) }
        }
    }

    private fun <T> run(request: suspend () -> SharingResult<T>, onSuccess: (T) -> Unit) {
        mutableUiState.update { it.copy(isWorking = true, error = null) }
        work = viewModelScope.launch {
            val result = request()
            mutableUiState.update { it.copy(isWorking = false) }
            when (result) {
                is SharingResult.Success -> onSuccess(result.value)
                SharingResult.SignedOut -> mutableUiState.update { it.copy(step = SharingStep.ACCOUNT) }
                SharingResult.Offline -> mutableUiState.update { it.copy(error = SharingError.OFFLINE) }
                SharingResult.Failed -> mutableUiState.update { it.copy(error = SharingError.FAILED) }
            }
        }
    }
}
