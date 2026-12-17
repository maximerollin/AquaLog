package com.maximerollin.aqualog.sharing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maximerollin.aqualog.shared.ActiveInvitation
import com.maximerollin.aqualog.shared.Aquarium
import com.maximerollin.aqualog.shared.AquariumSharingCoordinator
import com.maximerollin.aqualog.shared.DisabledProductTelemetry
import com.maximerollin.aqualog.shared.InvitationAnswer
import com.maximerollin.aqualog.shared.InvitationStatus
import com.maximerollin.aqualog.shared.MAX_DISPLAY_NAME_LENGTH
import com.maximerollin.aqualog.shared.ProductEvent
import com.maximerollin.aqualog.shared.ProductTelemetry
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
}

enum class SharingError { OFFLINE, FAILED }

data class SharingUiState(
    val step: SharingStep = SharingStep.CLOSED,
    /** Null while only the name is edited. */
    val aquarium: Aquarium? = null,
    val invitation: ActiveInvitation? = null,
    val nameInput: String = "",
    val isWorking: Boolean = false,
    val error: SharingError? = null,
) {
    val canSaveName: Boolean get() = nameInput.isNotBlank() && !isWorking
}

/**
 * Sharing an Aquarium, apart from [com.maximerollin.aqualog.HomeViewModel]: it only lives while its sheet is open. Every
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

    fun open(aquarium: Aquarium) {
        when {
            aquarium.isMember -> show(SharingUiState(SharingStep.MEMBER, aquarium))
            !canInvite -> show(SharingUiState(SharingStep.NO_INVITATION, aquarium))
            else -> {
                show(SharingUiState(SharingStep.LOADING, aquarium))
                loadInvitation()
            }
        }
    }

    /** From More: the name alone, without an Aquarium. */
    fun editName() {
        show(SharingUiState(SharingStep.LOADING))
        loadName()
    }

    fun close() = show(SharingUiState())

    private fun show(state: SharingUiState) {
        work?.cancel()
        mutableUiState.value = state
    }

    /** Again after an error, and once the account asked for is there. */
    fun retry() {
        mutableUiState.update { it.copy(step = SharingStep.LOADING, error = null) }
        if (mutableUiState.value.aquarium == null) loadName() else loadInvitation()
    }

    fun updateName(value: String) =
        mutableUiState.update { it.copy(nameInput = value.take(MAX_DISPLAY_NAME_LENGTH), error = null) }

    fun saveName() {
        val state = mutableUiState.value
        if (!state.canSaveName) return
        run({ coordinator.saveDisplayName(state.nameInput) }) {
            if (state.aquarium == null) close() else retry()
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
        run({ coordinator.removeMember(aquarium.id, accountId) }) { showNoInvitation() }
    }

    fun leave() {
        val aquarium = mutableUiState.value.aquarium ?: return
        run({ coordinator.leave(aquarium.id) }) { close() }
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
