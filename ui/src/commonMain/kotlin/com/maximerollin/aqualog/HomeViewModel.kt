package com.maximerollin.aqualog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.Aquarium
import com.maximerollin.aqualog.shared.proApplies
import com.maximerollin.aqualog.shared.AquariumCreationAccess
import com.maximerollin.aqualog.shared.FREE_AQUARIUM_LIMIT
import com.maximerollin.aqualog.shared.AccountActivationCoordinator
import com.maximerollin.aqualog.shared.AccountActivationResult
import com.maximerollin.aqualog.shared.AccountControlCoordinator
import com.maximerollin.aqualog.shared.AccountDeletionPhase
import com.maximerollin.aqualog.shared.AccountDeletionReauthenticationResult
import com.maximerollin.aqualog.shared.AccountControlFailure
import com.maximerollin.aqualog.shared.AccountControlResult
import com.maximerollin.aqualog.shared.AccountIdentity
import com.maximerollin.aqualog.shared.parseDecimalInput
import com.maximerollin.aqualog.shared.LocalCopyDecision
import com.maximerollin.aqualog.shared.PendingAccountDeletion
import com.maximerollin.aqualog.shared.AquariumRepository
import com.maximerollin.aqualog.shared.AquariumSetup
import com.maximerollin.aqualog.shared.BuiltInParameter
import com.maximerollin.aqualog.shared.AnalyticsSyncFailureCategory
import com.maximerollin.aqualog.shared.ANNUAL_PRO_PRODUCT_ID
import com.maximerollin.aqualog.shared.CrashReporter
import com.maximerollin.aqualog.shared.DisabledCrashReporter
import com.maximerollin.aqualog.shared.DisabledFeedbackGateway
import com.maximerollin.aqualog.shared.DisabledProductTelemetry
import com.maximerollin.aqualog.shared.EventType
import com.maximerollin.aqualog.shared.FeedbackCoordinator
import com.maximerollin.aqualog.shared.FeedbackGateway
import com.maximerollin.aqualog.shared.FeedbackKind
import com.maximerollin.aqualog.shared.FeedbackOutcome
import com.maximerollin.aqualog.shared.GraphPeriod
import com.maximerollin.aqualog.shared.MaintenanceAction
import com.maximerollin.aqualog.shared.MaintenanceActionInput
import com.maximerollin.aqualog.shared.MaintenanceActionType
import com.maximerollin.aqualog.shared.OnboardingPresets
import com.maximerollin.aqualog.shared.ParameterDefinition
import com.maximerollin.aqualog.shared.ParameterDefinitionDraft
import com.maximerollin.aqualog.shared.AnnualProOffer
import com.maximerollin.aqualog.shared.LifetimeProOffer
import com.maximerollin.aqualog.shared.LIFETIME_PRO_PRODUCT_ID
import com.maximerollin.aqualog.shared.ProEntitlement
import com.maximerollin.aqualog.shared.ProPurchaseCoordinator
import com.maximerollin.aqualog.shared.ProPurchaseOutcome
import com.maximerollin.aqualog.shared.PortableImportProblem
import com.maximerollin.aqualog.shared.PortableImportResult
import com.maximerollin.aqualog.shared.ProductEvent
import com.maximerollin.aqualog.shared.ProductTelemetry
import com.maximerollin.aqualog.shared.ProProduct
import com.maximerollin.aqualog.shared.PaywallSource
import com.maximerollin.aqualog.shared.RapidSessionContext
import com.maximerollin.aqualog.shared.RapidSessionInput
import com.maximerollin.aqualog.shared.RecordedSession
import com.maximerollin.aqualog.shared.ReviewCoordinator
import com.maximerollin.aqualog.shared.ReviewPrompt
import com.maximerollin.aqualog.shared.SessionEditInput
import com.maximerollin.aqualog.shared.SessionUsage
import com.maximerollin.aqualog.shared.SyncFailureCategory
import com.maximerollin.aqualog.shared.SyncLocalDataSource
import com.maximerollin.aqualog.shared.SyncOutcome
import com.maximerollin.aqualog.shared.SyncState
import com.maximerollin.aqualog.shared.SyncStatus
import com.maximerollin.aqualog.shared.TimelineFilter
import com.maximerollin.aqualog.shared.TimelineInhabitantChange
import com.maximerollin.aqualog.shared.TimelineSession
import com.maximerollin.aqualog.shared.LatestReading
import com.maximerollin.aqualog.shared.TaskDate
import com.maximerollin.aqualog.shared.TaskEditInput
import com.maximerollin.aqualog.shared.TaskInput
import com.maximerollin.aqualog.shared.TaskUsage
import com.maximerollin.aqualog.shared.TaskOccurrence
import com.maximerollin.aqualog.shared.TaskRecurrence
import com.maximerollin.aqualog.shared.TASK_INTERVAL_DAYS
import com.maximerollin.aqualog.shared.TaskRepeat
import com.maximerollin.aqualog.shared.TaskCountsFrom
import com.maximerollin.aqualog.shared.TaskResolution
import com.maximerollin.aqualog.shared.TaskResolutionInput
import com.maximerollin.aqualog.shared.TrendPeriod
import com.maximerollin.aqualog.shared.TrendSnapshot
import com.maximerollin.aqualog.shared.TrendWindow
import com.maximerollin.aqualog.shared.AdvancedTrendAnalysis
import com.maximerollin.aqualog.shared.AdvancedTrendAnalysisResult
import com.maximerollin.aqualog.shared.asTrendSnapshot
import com.maximerollin.aqualog.shared.TechnicalComponent
import com.maximerollin.aqualog.shared.TechnicalFailure
import com.maximerollin.aqualog.shared.TechnicalFailureKind
import com.maximerollin.aqualog.shared.OnboardingMilestone
import com.maximerollin.aqualog.shared.VoluntaryFeedback
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.assistance.DueTest
import com.maximerollin.aqualog.shared.assistance.MeasurementConcern
import com.maximerollin.aqualog.shared.assistance.NEVER_INTERVAL_DAYS
import com.maximerollin.aqualog.shared.assistance.dueTests
import com.maximerollin.aqualog.shared.assistance.WeeklySummary
import com.maximerollin.aqualog.shared.assistance.summaryWeekStart
import com.maximerollin.aqualog.shared.assistance.weeklySeries
import com.maximerollin.aqualog.shared.assistance.weeklySummary
import com.maximerollin.aqualog.shared.assistance.ReadingSample
import com.maximerollin.aqualog.shared.assistance.checkMeasurement
import com.maximerollin.aqualog.shared.evaluateMeasurement
import com.maximerollin.aqualog.shared.Inhabitant
import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import com.maximerollin.aqualog.shared.encyclopedia.Species
import com.maximerollin.aqualog.shared.encyclopedia.SpeciesKind
import com.maximerollin.aqualog.encyclopedia.loadEncyclopedia
import com.maximerollin.aqualog.habitants.AddInhabitantUiState
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.ui.graphics.ImageBitmap
import com.maximerollin.aqualog.photo.SquareCrop
import com.maximerollin.aqualog.photo.encodeAquariumPhoto
import com.maximerollin.aqualog.photo.normalizePhoto
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.pow
import kotlin.math.round
import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** Where a home-screen widget sends the app. */
enum class WidgetTarget { HOME, MEASURE, PRO }

private const val WIDGET_WAIT_MILLIS = 5_000L

enum class OnboardingStep {
    WELCOME,
    PROFILE,
    AQUARIUM,
    PARAMETERS,
    PRACTICE,
    PAYWALL,
}

enum class AccountStep {
    HIDDEN,
    INVITATION,
    METHODS,
    MAGIC_EMAIL,
    MAGIC_SENT,
    WAITING_BROWSER,
    WORKING,
    ERROR,
}

enum class AccountError { AUTHENTICATION, EXPIRED_LINK, MIGRATION }

enum class AccountInvitationPrompt {
    NONE,
    AFTER_SESSION_CONFIRMATION,
    REMINDER,
}

data class AccountUiState(
    val step: AccountStep = AccountStep.HIDDEN,
    val email: String = "",
    val error: AccountError? = null,
    /** Opened by « Choose Pro » without an account: the sheet says why one is asked before Google Play. */
    val forPro: Boolean = false,
)

enum class MainDestination {
    TANK,
    HISTORY,
    TRENDS,
    MORE,
}

enum class TimelinePeriod(val days: Int?) {
    ALL(null),
    SEVEN_DAYS(7),
    THIRTY_DAYS(30),
    NINETY_DAYS(90),
}

data class TimelineUiState(
    val isLoading: Boolean = false,
    val isOffline: Boolean = true,
    val entries: List<TimelineSession> = emptyList(),
    val resolvedTaskOccurrences: List<TaskOccurrence> = emptyList(),
    val inhabitantChanges: List<TimelineInhabitantChange> = emptyList(),
    val period: TimelinePeriod = TimelinePeriod.ALL,
    val aquariumId: String? = null,
    val parameterDefinitionId: String? = null,
    val maintenanceActionType: MaintenanceActionType? = null,
    val filtersExpanded: Boolean = false,
    val hasRecoverableError: Boolean = false,
)

data class TaskUiState(
    val isOpen: Boolean = false,
    val title: String = "",
    val dueDate: String = "",
    val time: String = "",
    val recurrence: TaskRecurrence = TaskRecurrence.ONCE,
    /** The N of « every N days », kept while another recurrence is picked. */
    val intervalDays: Int = DEFAULT_TASK_INTERVAL_DAYS,
    val countsFrom: TaskCountsFrom = TaskCountsFrom.DUE_DATE,
    /** Once the person picks where the next Occurrence counts from, a change of recurrence no longer resets it. */
    val countsFromChosen: Boolean = false,
    val linkedAction: MaintenanceActionType? = null,
    /** The pending Occurrence whose Task the form edits; null while it creates one. */
    val editingOccurrenceId: String? = null,
    val pendingOccurrences: List<TaskOccurrence> = emptyList(),
    /** How each Task comes back, by Task id; a Task missing here shows none. */
    val repeatByTaskId: Map<String, TaskRepeat> = emptyMap(),
    val showValidationError: Boolean = false,
    val isSaving: Boolean = false,
    val batteryOptimizationActive: Boolean = false,
    /** Counts the saves that succeeded: the screen closes its creation sheet when it changes. */
    val savedCount: Int = 0,
) {
    /** Only an « every N days » Task keeps its interval; a one-off counts from nothing. */
    val intervalDaysToSave: Int? get() = intervalDays.takeIf { recurrence == TaskRecurrence.EVERY_N_DAYS }
}

/** « Every 3 days »: the interval a new « every N days » Task starts with. */
const val DEFAULT_TASK_INTERVAL_DAYS = 3

/**
 * Where a Task counts from unless the person picks: the day it was done for « every N days » (« 3 days after I fed
 * the fry »), the due date for a calendar rhythm (« every Sunday »).
 */
fun defaultCountsFrom(recurrence: TaskRecurrence): TaskCountsFrom =
    if (recurrence == TaskRecurrence.EVERY_N_DAYS) TaskCountsFrom.DONE_DAY else TaskCountsFrom.DUE_DATE

data class TrendsUiState(
    val isLoading: Boolean = false,
    val period: TrendPeriod = TrendPeriod.THIRTY_DAYS,
    val snapshot: TrendSnapshot? = null,
    val selectedParameterDefinitionId: String? = null,
    val hasRecoverableError: Boolean = false,
    val advancedEnabled: Boolean = false,
    val customStartDate: String = "",
    val customEndDate: String = "",
    val customDateError: Boolean = false,
    val selectedInterventionSessionId: String? = null,
    val advancedAnalysis: AdvancedTrendAnalysisResult? = null,
)

enum class ProPurchaseStatus {
    IDLE,
    AWAITING_PLAY_CONFIRMATION,
    PENDING,
    VERIFYING,
    ACTIVE,
    CANCELLED,
    ERROR,
}

enum class ProAuthenticationContinuation {
    START_PURCHASE,
    START_LIFETIME_PURCHASE,
    RESTORE_PURCHASE,
}

internal fun resumeProAuthenticationContinuation(
    continuation: ProAuthenticationContinuation?,
    startAnnualPurchase: () -> Unit,
    startLifetimePurchase: () -> Unit,
    restorePurchase: () -> Unit,
) {
    when (continuation) {
        ProAuthenticationContinuation.START_PURCHASE -> startAnnualPurchase()
        ProAuthenticationContinuation.START_LIFETIME_PURCHASE -> startLifetimePurchase()
        ProAuthenticationContinuation.RESTORE_PURCHASE -> restorePurchase()
        null -> Unit
    }
}

data class ProUiState(
    val showPaywall: Boolean = false,
    val openedFromOnboarding: Boolean = false,
    val isLoadingOffer: Boolean = false,
    val offer: AnnualProOffer? = null,
val lifetimeOffer: LifetimeProOffer? = null,
    val purchaseStatus: ProPurchaseStatus = ProPurchaseStatus.IDLE,
    val message: ProMessage? = null,
    val actionAfterAuthentication: ProAuthenticationContinuation? = null,
)

enum class ProMessage {
    PLAY_UNAVAILABLE, PURCHASE_PENDING, PURCHASE_CANCELLED, AUTHENTICATION_REQUIRED,

    /** No account is signed in yet: Pro is bought with a free one, created or signed into now. */
    ACCOUNT_NEEDED,
    ACTIVE, VERIFICATION_FAILED, SAVE_FAILED,
}

enum class PortableDataMessage {
    EXPORT_READY,
    IMPORT_COMPLETE,
    STORAGE_ERROR,
}

data class PortableDataUiState(
    val isWorking: Boolean = false,
    val message: PortableDataMessage? = null,
    val importProblem: PortableImportProblem? = null,
    val showImportConfirmation: Boolean = false,
)

data class FeedbackUiState(
    val isOpen: Boolean = false,
    val message: String = "",
    val kind: FeedbackKind = FeedbackKind.OTHER,
    val speciesId: String? = null,
    val speciesName: String? = null,
    val outcome: FeedbackOutcome? = null,
    val isSending: Boolean = false,
)

enum class AccountSettingsDialog { NONE, LOGOUT, DELETE, PRIVACY, SUPPORT }

data class AccountSettingsUiState(
    val identity: AccountIdentity? = null,
    val pendingDeletion: PendingAccountDeletion? = null,
    val isWorking: Boolean = false,
    val dialog: AccountSettingsDialog = AccountSettingsDialog.NONE,
    val failure: AccountControlFailure? = null,
    val safeDetail: String? = null,
    val safeMessage: AccountSafeMessage? = null,
    val safeMessageArgument: String? = null,
    val requiresDeletionReauthentication: Boolean = false,
) {
    val showDeletionReauthenticationAction: Boolean
        get() = pendingDeletion?.phase == AccountDeletionPhase.CLOUD_PENDING && requiresDeletionReauthentication
}

private fun HomeUiState.withFreshOnboarding(): HomeUiState {
    val fresh = HomeUiState()
    return copy(
        step = fresh.step,
        profile = fresh.profile,
        aquariumName = fresh.aquariumName,
        volumeInput = fresh.volumeInput,
        volumeUnit = fresh.volumeUnit,
        parameters = fresh.parameters,
        practiceValues = fresh.practiceValues,
        destination = fresh.destination,
        showRhythmSettings = false,
        showParameterSettings = false,
        showCalculators = false,
        pro = pro.copy(showPaywall = false),
    )
}

enum class AccountSafeMessage {
    SIGN_OUT_FAILED,
    DELETION_RESUME_FAILED,
    AUTHENTICATION_LINK_FAILED,
    DELETION_AUTHENTICATION_IN_BROWSER,
    DELETION_LINK_SENT,
    DELETION_AUTHENTICATION_CANCELLED,
    DELETION_LINK_EXPIRED,
    DELETION_LINK_MISMATCH,

    /** Shown with the expected e-mail as [AccountSettingsUiState.safeMessageArgument]. */
    DELETION_WRONG_ACCOUNT,
    DELETION_WRONG_ACCOUNT_UNKNOWN,
}

internal enum class AuthenticationCallbackTarget { ACCOUNT_ACTIVATION, ACCOUNT_DELETION }

internal suspend fun resolveAuthenticationCallbackTarget(
    loadPendingDeletion: suspend () -> PendingAccountDeletion?,
): AuthenticationCallbackTarget =
    if (loadPendingDeletion()?.phase == AccountDeletionPhase.CLOUD_PENDING) {
        AuthenticationCallbackTarget.ACCOUNT_DELETION
    } else {
        AuthenticationCallbackTarget.ACCOUNT_ACTIVATION
    }

data class ParameterEditorState(
    val parameter: BuiltInParameter,
    val isActive: Boolean,
    val unit: String,
    val precision: String,
    val indicativeMinimum: String,
    val indicativeMaximum: String,
) {
    fun toDraft(position: Int): ParameterDefinitionDraft? {
        val parsedPrecision = precision.toIntOrNull() ?: return null
        val minimum = indicativeMinimum.toOptionalDecimal() ?: return null
        val maximum = indicativeMaximum.toOptionalDecimal() ?: return null
        if (unit.isBlank() || parsedPrecision !in 0..3) return null
        if (minimum.value != null && maximum.value != null && minimum.value > maximum.value) return null
        return ParameterDefinitionDraft(
            parameter = parameter,
            isActive = isActive,
            position = position,
            unit = unit.trim(),
            precision = parsedPrecision,
            indicativeMinimum = minimum.value,
            indicativeMaximum = maximum.value,
        )
    }

    companion object {
        fun from(draft: ParameterDefinitionDraft) = ParameterEditorState(
            parameter = draft.parameter,
            isActive = draft.isActive,
            unit = draft.unit,
            precision = draft.precision.toString(),
            indicativeMinimum = draft.indicativeMinimum.displayInput(),
            indicativeMaximum = draft.indicativeMaximum.displayInput(),
        )
    }
}

data class HomeUiState(
    val isLoading: Boolean = true,
    /** Signed in from the welcome screen: the account's Aquariums are being downloaded, the onboarding waits. */
    val isRestoringAccount: Boolean = false,
    val setup: AquariumSetup? = null,
    val aquariums: List<Aquarium> = emptyList(),
    val archivedAquariums: List<Aquarium> = emptyList(),
    val aquariumEditor: AquariumEditorUiState? = null,
    val step: OnboardingStep = OnboardingStep.WELCOME,
    val profile: AquariumProfile = AquariumProfile.ESTABLISHED,
    val aquariumName: String = "",
    val volumeInput: String = "",
    val volumeUnit: VolumeUnit = VolumeUnit.LITERS,
    val parameters: List<ParameterEditorState> = OnboardingPresets
        .parametersFor(AquariumProfile.ESTABLISHED)
        .map(ParameterEditorState::from),
    val practiceValues: Map<BuiltInParameter, String> = emptyMap(),
    val isSaving: Boolean = false,
    val showAquariumValidationError: Boolean = false,
    val showParameterValidationError: Boolean = false,
    val rapidSession: RapidSessionUiState? = null,
    val latestSession: RecordedSession? = null,
    /** Advice for the new out-of-range values of the Session just saved; shown once, then dismissed. */
    val pistesAfterSave: List<DatedPisteAdvice> = emptyList(),
    val latestReadings: List<LatestReading> = emptyList(),
    /** Present inhabitant groups of the displayed Aquarium. */
    val inhabitants: List<Inhabitant> = emptyList(),
    /** False until [inhabitants] holds the displayed Aquarium's list, so an empty list is not mistaken for « no inhabitants ». */
    val inhabitantsLoaded: Boolean = false,
    /** Present inhabitant groups of every Aquarium (for the thumbnails), keyed by Aquarium id; none for an empty one. */
    val inhabitantsByAquarium: Map<String, List<Inhabitant>> = emptyMap(),
    /** Tests of the displayed Aquarium due today or overdue, earliest first. */
    val dueTests: List<DueTest> = emptyList(),
    /** The day the date-dependent home was last computed for: a new day recomposes it (see [HomeViewModel.refreshForToday]). */
    val computedForDay: TaskDate? = null,
    /** Weeks of regular care for the whole account; 0 hides the line. */
    val maintenanceSeries: Int = 0,
    /** The displayed Aquarium's Sunday summary, on Sunday and Monday only. */
    val weeklySummary: WeeklySummary? = null,
    val showRhythmSettings: Boolean = false,
    val showParameterSettings: Boolean = false,
    val showCalculators: Boolean = false,
    /** Id of the Session after which the « looks cycled » card was set aside for the displayed Aquarium, if any. */
    val cycledDismissedSessionId: String? = null,
    /** False until the dismissals of the displayed Aquarium were read, so a dismissed card never flashes. */
    val cycledDismissalsLoaded: Boolean = false,
    val accountInvitationPrompt: AccountInvitationPrompt = AccountInvitationPrompt.NONE,
    /** The one-time « Votre avis compte » dialog; never shown over another prompt. */
    val reviewDiscoveryVisible: Boolean = false,
    val account: AccountUiState = AccountUiState(),
    val sessionDetail: RecordedSession? = null,
    /** The setup of [sessionDetail]'s Aquarium when it is not the current one (History lists every Aquarium). */
    val sessionDetailSetup: AquariumSetup? = null,
    val sessionDetailReturnsToTimeline: Boolean = false,
    val showDeleteConfirmation: Boolean = false,
    val destination: MainDestination = MainDestination.TANK,
    val timeline: TimelineUiState = TimelineUiState(),
    val trends: TrendsUiState = TrendsUiState(),
    val pro: ProUiState = ProUiState(),
    val syncState: SyncState = SyncState(SyncStatus.SYNCED, 0),
    val tasks: TaskUiState = TaskUiState(),
    val portableData: PortableDataUiState = PortableDataUiState(),
    val feedback: FeedbackUiState = FeedbackUiState(),
    val accountSettings: AccountSettingsUiState = AccountSettingsUiState(),
    val photo: PhotoUiState = PhotoUiState.None,
    val addInhabitant: AddInhabitantUiState? = null,
)

/** The account's own Pro: the number of Aquariums, the paywall and the « Pro » status read this. */
val HomeUiState.accountProActive: Boolean get() = pro.purchaseStatus == ProPurchaseStatus.ACTIVE

/**
 * Whether Pro applies to the Aquarium [aquariumId] (see [proApplies]): the account's Pro, or a shared Aquarium whose
 * owner is Pro. History beyond 90 days, advanced analyses and the weekly summary details read this.
 */
fun HomeUiState.proAppliesTo(aquariumId: String?): Boolean = proApplies(
    aquariums.firstOrNull { it.id == aquariumId } ?: setup?.aquarium?.takeIf { it.id == aquariumId },
    accountProActive,
)

/** Whether Pro applies to the Aquarium on screen. */
val HomeUiState.proAppliesToShownAquarium: Boolean get() = proAppliesTo(setup?.aquarium?.id)

/** The photo flow of one Aquarium: the one shown when [HomeViewModel.openPhoto] was called, even if the home moves on. */
sealed interface PhotoUiState {
    data object None : PhotoUiState

    sealed interface Targeted : PhotoUiState { val aquariumId: String }

    data class SourceSheet(override val aquariumId: String) : Targeted
    data class Processing(override val aquariumId: String) : Targeted
    data class Crop(override val aquariumId: String, val image: ImageBitmap) : Targeted
    data class Viewer(override val aquariumId: String, val photoId: String) : Targeted
    data class ConfirmRemove(override val aquariumId: String) : Targeted
    data class Unreadable(override val aquariumId: String) : Targeted
    data class SaveFailed(override val aquariumId: String) : Targeted
}

data class AquariumEditorUiState(
    val aquariumId: String? = null,
    val name: String = "",
    val volume: String = "",
    val volumeUnit: VolumeUnit = VolumeUnit.LITERS,
    val isSaving: Boolean = false,
    val showValidationError: Boolean = false,
)

data class RapidSessionUiState(
    val context: RapidSessionContext? = null,
    val idempotencyKey: String,
    val aquariumId: String,
    val occurredAtEpochMillis: Long,
    val editingSessionId: String? = null,
    val measurementInputs: Map<String, String> = emptyMap(),
    val actions: Map<MaintenanceActionType, MaintenanceActionInput> = emptyMap(),
    val editingAction: MaintenanceActionType? = null,
    val showObservation: Boolean = false,
    val observation: String = "",
    val showIncident: Boolean = false,
    val incident: String = "",
    val isSaving: Boolean = false,
    val saveError: Boolean = false,
    /** Suspicious values found by the last save attempt, by parameter definition id; never blocks saving. */
    val pendingConcerns: Map<String, MeasurementConcern> = emptyMap(),
    /** Closing was asked while something is typed: the person confirms before it is thrown away. */
    val confirmDiscard: Boolean = false,
) {
    val hasContent: Boolean
        get() = measurementInputs.values.any(String::isNotBlank) ||
            actions.isNotEmpty() || observation.isNotBlank() || incident.isNotBlank()

    val allMeasurementsValid: Boolean
        get() = context?.activeParameters?.all { definition ->
            evaluateMeasurement(measurementInputs[definition.id].orEmpty(), definition).isValid
        } ?: false

    val allActionQuantitiesValid: Boolean get() = actions.values.all { isValidActionQuantity(it.quantity) }

    val canSave: Boolean get() = hasContent && allMeasurementsValid && allActionQuantitiesValid && !isSaving
}

/** Blank (no quantity), or a finite decimal that is not negative. */
internal fun isValidActionQuantity(input: String): Boolean =
    input.isBlank() || parseDecimalInput(input)?.let { it.isFinite() && it >= 0.0 } == true

private data class RapidSessionDraftSnapshot(
    val idempotencyKey: String,
    val aquariumId: String,
    val occurredAtEpochMillis: Long,
    val editingSessionId: String?,
    val measurementInputs: Map<String, String>,
    val actions: List<MaintenanceActionDraftSnapshot>,
    val editingAction: String?,
    val showObservation: Boolean,
    val observation: String,
    val showIncident: Boolean,
    val incident: String,
) : Serializable

private data class MaintenanceActionDraftSnapshot(
    val type: String,
    val quantity: String,
    val unit: String,
    val product: String,
) : Serializable

class HomeViewModel(
    private val aquariumRepository: AquariumRepository,
    private val taskReminderScheduler: TaskReminderScheduler = NoOpTaskReminderScheduler,
    private val accountCoordinator: AccountActivationCoordinator? = null,
    private val accountControlCoordinator: AccountControlCoordinator? = null,
    private val proPurchaseCoordinator: ProPurchaseCoordinator? = null,
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
    private val currentTimeZoneId: () -> String = { ZoneId.systemDefault().id },
    private val generateInteractionId: () -> String = { UUID.randomUUID().toString() },
    private val onSyncRetryRequested: () -> Unit = {},
    private val productTelemetry: ProductTelemetry = DisabledProductTelemetry,
    private val crashReporter: CrashReporter = DisabledCrashReporter,
    feedbackGateway: FeedbackGateway = DisabledFeedbackGateway,
    private val reviewCoordinator: ReviewCoordinator? = null,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val loadSpecies: suspend () -> List<Species> = ::loadEncyclopedia,
    /** The separator of the regional format locale, used when a stored decimal is put back into a field. */
    private val decimalSeparator: () -> Char = ::regionalDecimalSeparator,
) : ViewModel() {
    private val feedbackCoordinator = FeedbackCoordinator(feedbackGateway)
    private val taskCompleter = TaskCompleter(
        aquariumRepository, taskReminderScheduler, ::recordProductEvent, currentTimeMillis, ::today, generateInteractionId,
    )
    private val mutableUiState = MutableStateFlow(
        HomeUiState(
            rapidSession = savedStateHandle
                .get<RapidSessionDraftSnapshot>(rapidSessionDraftKey)
                ?.toUiState(),
            // The picker or camera may outlive the process: its result then lands in a new view model.
            photo = savedStateHandle.get<String>(photoTargetKey)?.let(PhotoUiState::SourceSheet) ?: PhotoUiState.None,
        ),
    )
    val uiState: StateFlow<HomeUiState> = mutableUiState.asStateFlow()
    private var timelineJob: Job? = null
    private var trendsJob: Job? = null
    private var weeklyJob: Job? = null
    private var lastObservedSyncState: SyncState? = null
    // shortcut: thumbnails keep the full-size (≤ 1200 px) bitmap, fine for a few Aquariums; add a downscaled copy if lists grow.
    private val photoCache = ConcurrentHashMap<String, ImageBitmap>()

    init {
        taskReminderScheduler.scheduleWeeklySummary()
        viewModelScope.launch {
            aquariumRepository.observeAquariums().collect { aquariums ->
                val coveredBefore = mutableUiState.value.proAppliesToShownAquarium
                mutableUiState.update { state ->
                    // An Aquarium that is gone (archived, removed by a sync) ends its photo flow.
                    val target = (state.photo as? PhotoUiState.Targeted)?.aquariumId
                    val photo = if (target != null && aquariums.none { it.id == target }) PhotoUiState.None else state.photo
                    state.copy(aquariums = aquariums, photo = photo)
                }
                // A sync gave or took the owner's Pro on the shown Aquarium: the graphs follow, as on a purchase.
                val state = mutableUiState.value
                if (state.proAppliesToShownAquarium != coveredBefore && state.destination == MainDestination.TRENDS) {
                    observeTrends()
                }
                savePhotoTarget()
                photoCache.keys.retainAll(aquariums.mapNotNull { it.photoId }.toSet())
            }
        }
        viewModelScope.launch {
            aquariumRepository.observeAquariums(includeArchived = true).collect { all ->
                mutableUiState.update { it.copy(archivedAquariums = all.filter(Aquarium::isArchived)) }
            }
        }
        viewModelScope.launch {
            // Once for the session: the list thumbnails and the home pager draw every Aquarium's own inhabitants.
            aquariumRepository.observePresentInhabitantsByAquarium().collect { byAquarium ->
                mutableUiState.update { it.copy(inhabitantsByAquarium = byAquarium) }
            }
        }
        viewModelScope.launch {
            aquariumRepository.observeCurrentSetup().collectLatest { setup ->
                mutableUiState.update { previous ->
                    // The last Aquarium is gone (local copy removed, account deleted): the onboarding starts again from
                    // its first screen, not from the step and the answers of the Aquarium that was just removed.
                    val it = if (setup == null && previous.setup != null) previous.withFreshOnboarding() else previous
                    it.copy(
                        isLoading = false,
                        setup = setup,
                        isSaving = false,
                        latestSession = if (setup == null) null else it.latestSession,
                        latestReadings = if (setup?.aquarium?.id == it.setup?.aquarium?.id) it.latestReadings else emptyList(),
                        inhabitants = if (setup?.aquarium?.id == it.setup?.aquarium?.id) it.inhabitants else emptyList(),
                        inhabitantsLoaded = setup?.aquarium?.id == it.setup?.aquarium?.id && it.inhabitantsLoaded,
                        // The add flow belongs to the Aquarium it was opened on.
                        addInhabitant = it.addInhabitant?.takeIf { add -> add.aquariumId == setup?.aquarium?.id },
                        dueTests = if (setup?.aquarium?.id == it.setup?.aquarium?.id) it.dueTests else emptyList(),
                        weeklySummary = it.weeklySummary.takeIf { _ -> setup?.aquarium?.id == it.setup?.aquarium?.id },
                        cycledDismissedSessionId = if (setup?.aquarium?.id == it.setup?.aquarium?.id) it.cycledDismissedSessionId else null,
                        cycledDismissalsLoaded = setup?.aquarium?.id == it.setup?.aquarium?.id && it.cycledDismissalsLoaded,
                    )
                }
                if (setup != null) {
                    restoreRapidSessionContext(setup)
                    // coroutineScope keeps both collectors under collectLatest, so switching Aquarium cancels them.
                    coroutineScope {
                        launch {
                            aquariumRepository.observeLatestReadings(setup.aquarium.id).collect { readings ->
                                mutableUiState.update { it.copy(latestReadings = readings) }
                            }
                        }
                        launch {
                            aquariumRepository.observeInhabitants(setup.aquarium.id).collect { inhabitants ->
                                mutableUiState.update { it.copy(inhabitants = inhabitants, inhabitantsLoaded = true) }
                            }
                        }
                        launch {
                            aquariumRepository.observeDismissals(setup.aquarium.id).collect { dismissals ->
                                mutableUiState.update { it.copy(cycledDismissedSessionId = dismissals[CYCLED_PROPOSAL], cycledDismissalsLoaded = true) }
                            }
                        }
                        launch {
                            // The setup re-emits when a rhythm changes, so this also follows the rhythm settings.
                            // An added inhabitant also schedules follow-up tests, so its history is followed too.
                            combine(
                                aquariumRepository.observeReadingSamples(setup.aquarium.id, currentTimeZoneId()),
                                aquariumRepository.observeInhabitantHistory(setup.aquarium.id),
                            ) { samples, inhabitants -> samples to inhabitants }.collect { (samples, inhabitants) ->
                                val added = inhabitants.addedDays(currentTimeZoneId())
                                mutableUiState.update { it.copy(dueTests = dueTests(setup, samples, today(), added)) }
                                refreshWeekly()
                                // A failing read or alarm must not end this collector: the home keeps following the readings.
                                runCatching {
                                    taskReminderScheduler.scheduleDueTests(
                                        aquariumRepository.dueTestSummary(today(), currentTimeZoneId()).nextDueDate,
                                    )
                                }
                            }
                        }
                        aquariumRepository.observeLatestSession(setup.aquarium.id).collect { latest ->
                            mutableUiState.update { state ->
                                state.copy(
                                    latestSession = latest,
                                    sessionDetail = if (state.sessionDetail?.session?.id == latest?.session?.id) {
                                        latest
                                    } else {
                                        state.sessionDetail
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            aquariumRepository.observePendingTaskOccurrences().collectLatest { occurrences ->
                taskReminderScheduler.reconcile(occurrences)
                mutableUiState.update { state ->
                    state.copy(tasks = state.tasks.copy(pendingOccurrences = occurrences))
                }
                refreshWeekly()
            }
        }
        viewModelScope.launch {
            aquariumRepository.observeTaskRepeats().collectLatest { repeats ->
                mutableUiState.update { state -> state.copy(tasks = state.tasks.copy(repeatByTaskId = repeats)) }
            }
        }
        viewModelScope.launch {
            aquariumRepository.observeResolvedTaskOccurrences().collectLatest { occurrences ->
                mutableUiState.update { state ->
                    state.copy(
                        timeline = state.timeline.copy(resolvedTaskOccurrences = occurrences),
                    )
                }
            }
        }
        if (accountCoordinator != null) {
            viewModelScope.launch {
                when {
                    accountCoordinator.hasPendingMigration() -> {
                        updateAccount { it.copy(step = AccountStep.ERROR, error = AccountError.MIGRATION) }
                    }
                    accountCoordinator.shouldInviteToAccount() -> {
                        mutableUiState.update {
                            it.copy(accountInvitationPrompt = AccountInvitationPrompt.REMINDER)
                        }
                    }
                }
            }
        }
        if (accountControlCoordinator != null) {
            refreshAccountSettings()
        }
        if (proPurchaseCoordinator != null) {
            // Known before the server answers, so a Pro user is not sent to the paywall in the first seconds.
            if (proPurchaseCoordinator.restoreCachedEntitlement() != null) updatePro(ProPurchaseStatus.ACTIVE)
            viewModelScope.launch { refreshProEntitlement() }
            viewModelScope.launch {
                proPurchaseCoordinator.purchaseUpdates.collect { update ->
                    mutableUiState.update { state ->
                        state.copy(pro = state.pro.copy(purchaseStatus = ProPurchaseStatus.VERIFYING, message = null))
                    }
                    val outcome = proPurchaseCoordinator.resolve(update)
                    if (outcome is ProPurchaseOutcome.Entitled) outcome.entitlement.analyticsProductOrNull()?.let {
                        recordProductEvent(ProductEvent.PurchaseConfirmed(it))
                    }
                    handleProOutcome(outcome, continuation = null)
                }
            }
        }
        (aquariumRepository as? SyncLocalDataSource)?.let { syncLocalData ->
            viewModelScope.launch {
                syncLocalData.observeSyncState().collect { syncState ->
                    val previous = lastObservedSyncState
                    if (previous != null && previous != syncState) {
                        when (syncState.status) {
                            SyncStatus.SYNCED -> if (previous.status != SyncStatus.SYNCED) {
                                recordProductEvent(ProductEvent.SyncFinished(SyncOutcome.SUCCEEDED))
                            }
                            SyncStatus.FAILED -> {
                                val category = syncState.failure?.category.toAnalyticsCategory()
                                recordProductEvent(ProductEvent.SyncFinished(SyncOutcome.FAILED, category))
                                runCatching {
                                    crashReporter.record(
                                        TechnicalFailure(
                                            kind = TechnicalFailureKind.NON_FATAL,
                                            component = TechnicalComponent.SYNC,
                                            syncCategory = category,
                                        ),
                                    )
                                }
                            }
                            SyncStatus.PENDING -> Unit
                        }
                    }
                    lastObservedSyncState = syncState
                    mutableUiState.update { it.copy(syncState = syncState) }
                }
            }
        }
    }

    fun startOnboarding() {
        recordProductEvent(ProductEvent.Onboarding(OnboardingMilestone.STARTED))
        moveTo(OnboardingStep.PROFILE)
    }

    fun retrySynchronization() {
        val syncLocalData = aquariumRepository as? SyncLocalDataSource ?: return
        viewModelScope.launch {
            syncLocalData.retrySyncNow()
            onSyncRetryRequested()
        }
    }

    fun selectAquarium(aquariumId: String) {
        dismissPistes()
        viewModelScope.launch {
            aquariumRepository.selectAquarium(aquariumId)
            activateAquariumContext(aquariumId)
        }
    }

    /**
     * Brings the app to [aquariumId] (when it is a live Aquarium) on its home, then opens entry for MEASURE or the
     * paywall for PRO (unless Pro is already active). Never while a view that may hold input is open (entry draft,
     * account, rhythm settings, Aquarium editor), and MEASURE never opens on another Aquarium than the one asked for.
     */
    fun openFromWidget(aquariumId: String?, target: WidgetTarget) {
        viewModelScope.launch {
            val loaded = withTimeoutOrNull(WIDGET_WAIT_MILLIS) {
                uiState.first { !it.isLoading && (it.setup == null || it.aquariums.isNotEmpty()) }
            } ?: return@launch
            // No Aquarium yet: onboarding is not complete.
            val current = loaded.setup ?: return@launch
            if (loaded.holdsInput()) return@launch
            val known = aquariumId != null && loaded.aquariums.any { it.id == aquariumId }
            if (target == WidgetTarget.MEASURE && aquariumId != null && !known) return@launch
            if (known && aquariumId != current.aquarium.id) {
                selectAquarium(aquariumId!!)
                withTimeoutOrNull(WIDGET_WAIT_MILLIS) { uiState.first { it.setup?.aquarium?.id == aquariumId } } ?: return@launch
                if (uiState.value.holdsInput()) return@launch
            }
            // A stale invitation tapped where Pro now applies (the account's, or the shared Aquarium's) just brings the app forward.
            val proActive = uiState.value.proAppliesToShownAquarium
            // Read-only views lose nothing: close them so the Aquarium home, entry or paywall is what shows.
            closeTasks()
            closeSessionDetails()
            if (target != WidgetTarget.PRO || proActive) selectDestination(MainDestination.TANK)
            when (target) {
                WidgetTarget.HOME -> Unit
                WidgetTarget.MEASURE -> openRapidSession()
                WidgetTarget.PRO -> if (!proActive) showProPaywall(PaywallSource.PRO_FEATURE)
            }
        }
    }

    /** An open view that may hold typed input: a widget tap only brings the app forward. */
    private fun HomeUiState.holdsInput() =
        rapidSession != null || account.step != AccountStep.HIDDEN || showRhythmSettings || showParameterSettings ||
            showCalculators || aquariumEditor != null || addInhabitant != null

    fun openCreateAquarium() {
        val state = mutableUiState.value
        if (state.aquariums.size >= FREE_AQUARIUM_LIMIT && !state.accountProActive) {
            openProPaywall()
            return
        }
        mutableUiState.update { it.copy(aquariumEditor = AquariumEditorUiState()) }
    }

    fun openEditAquarium() {
        val aquarium = mutableUiState.value.setup?.aquarium ?: return
        mutableUiState.update {
            it.copy(
                aquariumEditor = AquariumEditorUiState(
                    aquariumId = aquarium.id,
                    name = aquarium.name,
                    volume = aquarium.volume.displayInput(decimalSeparator()),
                    volumeUnit = aquarium.volumeUnit,
                ),
            )
        }
    }

    fun dismissAquariumEditor() {
        mutableUiState.update { it.copy(aquariumEditor = null) }
    }

    fun updateAquariumEditorName(value: String) = updateAquariumEditor {
        it.copy(name = value, showValidationError = false)
    }

    fun updateAquariumEditorVolume(value: String) = updateAquariumEditor {
        it.copy(volume = value, showValidationError = false)
    }

    fun updateAquariumEditorUnit(value: VolumeUnit) = updateAquariumEditor {
        it.copy(volumeUnit = value, showValidationError = false)
    }

    fun saveAquariumEditor() {
        val editor = mutableUiState.value.aquariumEditor ?: return
        val volume = editor.volume.toDecimalOrNull()
        if (editor.name.isBlank() || volume == null || volume <= 0.0 || !volume.isFinite()) {
            updateAquariumEditor { it.copy(showValidationError = true) }
            return
        }
        updateAquariumEditor { it.copy(isSaving = true, showValidationError = false) }
        viewModelScope.launch {
            runCatching {
                val aquariumId = editor.aquariumId
                if (aquariumId == null) {
                    val access = if (mutableUiState.value.accountProActive) {
                        AquariumCreationAccess.PRO
                    } else {
                        AquariumCreationAccess.FREE
                    }
                    aquariumRepository.createConfiguredAquarium(
                        name = editor.name,
                        volume = volume,
                        volumeUnit = editor.volumeUnit,
                        profile = AquariumProfile.ESTABLISHED,
                        parameters = OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
                        access = access,
                    ).aquarium.id.also { aquariumRepository.selectAquarium(it) }
                } else {
                    val existing = requireNotNull(mutableUiState.value.aquariums.firstOrNull { it.id == aquariumId })
                    aquariumRepository.updateAquarium(
                        existing.copy(
                            name = editor.name,
                            volume = volume,
                            volumeUnit = editor.volumeUnit,
                        ),
                    )
                    aquariumId
                }
            }.onSuccess {
                mutableUiState.update { state -> state.copy(aquariumEditor = null) }
            }.onFailure {
                updateAquariumEditor { current ->
                    current.copy(isSaving = false, showValidationError = true)
                }
            }
        }
    }

    fun archiveCurrentAquarium() {
        val state = mutableUiState.value
        val aquarium = state.setup?.aquarium ?: return
        // Free too: archiving one of two Aquariums is how a Free user makes room for another.
        if (state.aquariums.size <= 1) return
        viewModelScope.launch {
            aquariumRepository.archiveAquarium(aquarium.id)
            aquariumRepository.observeCurrentAquarium().first()?.let(::activateAquariumContext)
        }
    }

    /** Free at its limit is shown the offer instead: nothing is restored until a place is free. */
    fun unarchiveAquarium(aquariumId: String) {
        val state = mutableUiState.value
        val proActive = state.accountProActive
        if (!proActive && state.aquariums.size >= FREE_AQUARIUM_LIMIT) {
            openProPaywall()
            return
        }
        viewModelScope.launch {
            runCatching {
                aquariumRepository.unarchiveAquarium(
                    aquariumId,
                    if (proActive) AquariumCreationAccess.PRO else AquariumCreationAccess.FREE,
                )
            }
        }
    }

    fun startPortableDataOperation() {
        mutableUiState.update { it.copy(portableData = PortableDataUiState(isWorking = true)) }
    }

    fun requestPortableImport() {
        mutableUiState.update { state ->
            state.copy(
                portableData = state.portableData.copy(showImportConfirmation = true),
            )
        }
    }

    fun dismissPortableImportConfirmation() {
        mutableUiState.update { state ->
            state.copy(
                portableData = state.portableData.copy(showImportConfirmation = false),
            )
        }
    }

    fun cancelPortableDataOperation() {
        mutableUiState.update { it.copy(portableData = PortableDataUiState()) }
    }

    fun completePortableExport() {
        recordProductEvent(ProductEvent.ExportCompleted)
        mutableUiState.update {
            it.copy(portableData = PortableDataUiState(message = PortableDataMessage.EXPORT_READY))
        }
    }

    fun completePortableImport(result: PortableImportResult) {
        val portableData = when (result) {
            is PortableImportResult.Imported -> {
                PortableDataUiState(message = PortableDataMessage.IMPORT_COMPLETE)
            }
            is PortableImportResult.Rejected -> {
                PortableDataUiState(importProblem = result.problem)
            }
        }
        mutableUiState.update { it.copy(portableData = portableData) }
    }

    fun failPortableDataAccess() {
        mutableUiState.update {
            it.copy(portableData = PortableDataUiState(message = PortableDataMessage.STORAGE_ERROR))
        }
    }

    fun openFeedback(
        kind: FeedbackKind = FeedbackKind.OTHER,
        speciesId: String? = null,
        speciesName: String? = null,
    ) {
        mutableUiState.update {
            // The message of a dialog closed by mistake is still there.
            it.copy(
                feedback = FeedbackUiState(
                    isOpen = true, kind = kind, speciesId = speciesId, speciesName = speciesName, message = it.feedback.message,
                ),
            )
        }
    }

    fun selectFeedbackKind(kind: FeedbackKind) {
        mutableUiState.update { it.copy(feedback = it.feedback.copy(kind = kind, outcome = null)) }
    }

    fun dismissFeedback() {
        mutableUiState.update { it.copy(feedback = FeedbackUiState(message = it.feedback.message)) }
        maybeAskForReview()
    }

    fun updateFeedback(value: String) {
        mutableUiState.update { state ->
            state.copy(
                feedback = state.feedback.copy(
                    message = value.take(2_000),
                    outcome = null,
                ),
            )
        }
    }

    fun submitFeedback(language: String) {
        val current = mutableUiState.value.feedback
        if (current.message.isBlank() || current.isSending) return
        val feedback = VoluntaryFeedback(current.message, current.kind, current.speciesId, language)
        mutableUiState.update { it.copy(feedback = it.feedback.copy(isSending = true, outcome = null)) }
        viewModelScope.launch {
            val outcome = runCatching { feedbackCoordinator.submit(feedback) }.getOrDefault(FeedbackOutcome.FAILED)
            mutableUiState.update { state ->
                state.copy(
                    feedback = state.feedback.copy(
                        message = if (outcome == FeedbackOutcome.SENT) "" else state.feedback.message,
                        outcome = outcome,
                        isSending = false,
                    ),
                )
            }
        }
    }

    fun showAccountSettingsDialog(dialog: AccountSettingsDialog) {
        mutableUiState.update { state ->
            state.copy(accountSettings = state.accountSettings.copy(dialog = dialog))
        }
    }

    fun dismissAccountSettingsDialog() = showAccountSettingsDialog(AccountSettingsDialog.NONE)

    fun logout(localCopyDecision: LocalCopyDecision) {
        val coordinator = accountControlCoordinator ?: return
        mutableUiState.update { state ->
            state.copy(accountSettings = state.accountSettings.copy(isWorking = true, dialog = AccountSettingsDialog.NONE))
        }
        viewModelScope.launch {
            runCatching { coordinator.logout(localCopyDecision) }
                .onSuccess { result ->
                    if (result is AccountControlResult.SignOutIncomplete) {
                        mutableUiState.update { state ->
                            state.copy(
                                accountSettings = state.accountSettings.copy(
                                    isWorking = false,
                                    failure = result.failure,
                                    safeDetail = result.safeDetail,
                                    safeMessage = null,
                                ),
                            )
                        }
                    } else {
                        proPurchaseCoordinator?.forgetEntitlement()
                        refreshAccountSettingsState()
                    }
                }
                .onFailure {
                    mutableUiState.update { state ->
                        state.copy(
                            accountSettings = state.accountSettings.copy(
                                isWorking = false,
                                failure = AccountControlFailure.LOCAL_DATA,
                                safeMessage = AccountSafeMessage.SIGN_OUT_FAILED,
                            ),
                        )
                    }
                }
        }
    }

    fun deleteAccount() {
        val coordinator = accountControlCoordinator ?: return
        mutableUiState.update { state ->
            state.copy(accountSettings = state.accountSettings.copy(isWorking = true, dialog = AccountSettingsDialog.NONE))
        }
        viewModelScope.launch {
            val result = runCatching { coordinator.deleteAccount() }.getOrElse {
                mutableUiState.update { state ->
                    state.copy(
                        accountSettings = state.accountSettings.copy(
                            isWorking = false,
                            failure = AccountControlFailure.LOCAL_DATA,
                            safeMessage = AccountSafeMessage.DELETION_RESUME_FAILED,
                        ),
                    )
                }
                return@launch
            }
            when (result) {
                AccountControlResult.Deleted -> {
                    proPurchaseCoordinator?.forgetEntitlement()
                    refreshAccountSettingsState()
                }
                is AccountControlResult.SignOutIncomplete -> Unit
                is AccountControlResult.DeletionIncomplete -> {
                    val pending = coordinator.pendingDeletion()
                    val requiresReauthentication = coordinator.deletionRequiresReauthentication()
                    mutableUiState.update { state ->
                        state.copy(
                            accountSettings = state.accountSettings.copy(
                                pendingDeletion = pending,
                                isWorking = false,
                                failure = result.failure,
                                safeDetail = result.safeDetail,
                                safeMessage = null,
                                requiresDeletionReauthentication = requiresReauthentication,
                            ),
                        )
                    }
                }
                is AccountControlResult.SignedOut -> Unit
            }
        }
    }

    fun retryAccountDeletion() = deleteAccount()

    fun reauthenticateAccountDeletionWithGoogle() = launchDeletionReauthentication {
        requireNotNull(accountControlCoordinator).reauthenticateDeletionWithGoogle()
    }

    fun requestDeletionMagicLink() = launchDeletionReauthentication {
        requireNotNull(accountControlCoordinator).requestDeletionMagicLink()
    }

    private fun launchDeletionReauthentication(
        action: suspend () -> AccountDeletionReauthenticationResult,
    ) {
        if (accountControlCoordinator == null) return
        mutableUiState.update { state ->
            state.copy(accountSettings = state.accountSettings.copy(isWorking = true, safeDetail = null, safeMessage = null))
        }
        viewModelScope.launch {
            handleDeletionReauthentication(
                runCatching { action() }.getOrElse {
                    AccountDeletionReauthenticationResult.Failed("Account authentication could not be completed.")
                },
            )
        }
    }

    private suspend fun handleDeletionReauthentication(result: AccountDeletionReauthenticationResult) {
        when (result) {
            is AccountDeletionReauthenticationResult.Resumed -> when (val deletion = result.deletionResult) {
                AccountControlResult.Deleted -> {
                    proPurchaseCoordinator?.forgetEntitlement()
                    refreshAccountSettingsState()
                }
                is AccountControlResult.DeletionIncomplete -> {
                    val coordinator = requireNotNull(accountControlCoordinator)
                    val pending = coordinator.pendingDeletion()
                    val requiresReauthentication = coordinator.deletionRequiresReauthentication()
                    mutableUiState.update { state ->
                        state.copy(
                            accountSettings = state.accountSettings.copy(
                                pendingDeletion = pending,
                                isWorking = false,
                                failure = deletion.failure,
                                safeDetail = deletion.safeDetail,
                                safeMessage = null,
                                requiresDeletionReauthentication = requiresReauthentication,
                            ),
                        )
                    }
                }
                is AccountControlResult.SignedOut,
                is AccountControlResult.SignOutIncomplete,
                -> updateDeletionAuthenticationMessage(AccountSafeMessage.DELETION_RESUME_FAILED)
            }
            AccountDeletionReauthenticationResult.AwaitingAuthentication ->
                updateDeletionAuthenticationMessage(AccountSafeMessage.DELETION_AUTHENTICATION_IN_BROWSER)
            AccountDeletionReauthenticationResult.MagicLinkSent ->
                updateDeletionAuthenticationMessage(AccountSafeMessage.DELETION_LINK_SENT)
            AccountDeletionReauthenticationResult.Cancelled ->
                updateDeletionAuthenticationMessage(AccountSafeMessage.DELETION_AUTHENTICATION_CANCELLED)
            AccountDeletionReauthenticationResult.ExpiredLink ->
                updateDeletionAuthenticationMessage(AccountSafeMessage.DELETION_LINK_EXPIRED)
            AccountDeletionReauthenticationResult.IgnoredCallback ->
                updateDeletionAuthenticationMessage(AccountSafeMessage.DELETION_LINK_MISMATCH)
            is AccountDeletionReauthenticationResult.WrongAccount -> result.expectedEmail
                ?.let { updateDeletionAuthenticationMessage(AccountSafeMessage.DELETION_WRONG_ACCOUNT, it) }
                ?: updateDeletionAuthenticationMessage(AccountSafeMessage.DELETION_WRONG_ACCOUNT_UNKNOWN)
            // The detail is a technical English sentence: the person gets the localized one.
            is AccountDeletionReauthenticationResult.Failed ->
                updateDeletionAuthenticationMessage(AccountSafeMessage.DELETION_RESUME_FAILED)
        }
    }

    private fun updateDeletionAuthenticationMessage(message: AccountSafeMessage, argument: String? = null) {
        mutableUiState.update { state ->
            state.copy(
                accountSettings = state.accountSettings.copy(
                    isWorking = false,
                    safeDetail = null,
                    safeMessage = message,
                    safeMessageArgument = argument,
                ),
            )
        }
    }

    private fun refreshAccountSettings() {
        viewModelScope.launch { refreshAccountSettingsState() }
    }

    private suspend fun refreshAccountSettingsState() {
        val coordinator = accountControlCoordinator ?: return
        val identity = coordinator.identity()
        val pending = coordinator.pendingDeletion()
        val requiresReauthentication = coordinator.deletionRequiresReauthentication()
        mutableUiState.update { state ->
            state.copy(
                accountSettings = AccountSettingsUiState(
                    identity = identity,
                    pendingDeletion = pending,
                    requiresDeletionReauthentication = requiresReauthentication,
                ),
            )
        }
    }

    fun selectProfile(profile: AquariumProfile) {
        recordProductEvent(ProductEvent.Onboarding(OnboardingMilestone.PROFILE_SELECTED))
        mutableUiState.update {
            it.copy(
                profile = profile,
                parameters = OnboardingPresets.parametersFor(profile).map(ParameterEditorState::from),
                practiceValues = emptyMap(),
            )
        }
    }

    fun continueToAquarium() = moveTo(OnboardingStep.AQUARIUM)

    fun updateAquariumName(name: String) {
        mutableUiState.update { it.copy(aquariumName = name, showAquariumValidationError = false) }
    }

    fun updateVolume(volume: String) {
        mutableUiState.update { it.copy(volumeInput = volume, showAquariumValidationError = false) }
    }

    fun selectVolumeUnit(unit: VolumeUnit) {
        mutableUiState.update { it.copy(volumeUnit = unit) }
    }

    fun continueToParameters() {
        val state = mutableUiState.value
        val volume = state.volumeInput.toDecimalOrNull()
        if (state.aquariumName.isBlank() || volume == null || volume <= 0.0 || !volume.isFinite()) {
            mutableUiState.update { it.copy(showAquariumValidationError = true) }
            return
        }
        moveTo(OnboardingStep.PARAMETERS)
    }

    fun setParameterActive(parameter: BuiltInParameter, isActive: Boolean) =
        updateParameter(parameter) { it.copy(isActive = isActive) }

    fun updateParameterUnit(parameter: BuiltInParameter, unit: String) =
        updateParameter(parameter) { it.copy(unit = unit) }

    fun updateParameterPrecision(parameter: BuiltInParameter, precision: String) =
        updateParameter(parameter) { it.copy(precision = precision) }

    fun updateParameterMinimum(parameter: BuiltInParameter, minimum: String) =
        updateParameter(parameter) { it.copy(indicativeMinimum = minimum) }

    fun updateParameterMaximum(parameter: BuiltInParameter, maximum: String) =
        updateParameter(parameter) { it.copy(indicativeMaximum = maximum) }

    fun moveParameter(parameter: BuiltInParameter, offset: Int) {
        mutableUiState.update { state ->
            val currentIndex = state.parameters.indexOfFirst { it.parameter == parameter }
            val targetIndex = (currentIndex + offset).coerceIn(state.parameters.indices)
            if (currentIndex == -1 || currentIndex == targetIndex) state else {
                val reordered = state.parameters.toMutableList().apply {
                    add(targetIndex, removeAt(currentIndex))
                }
                state.copy(parameters = reordered, showParameterValidationError = false)
            }
        }
    }

    fun continueToPractice() {
        val parameters = configuredParameters() ?: run {
            mutableUiState.update { it.copy(showParameterValidationError = true) }
            return
        }
        if (parameters.none(ParameterDefinitionDraft::isActive)) {
            mutableUiState.update { it.copy(showParameterValidationError = true) }
            return
        }
        moveTo(OnboardingStep.PRACTICE)
    }

    fun updatePracticeValue(parameter: BuiltInParameter, value: String) {
        mutableUiState.update {
            it.copy(practiceValues = it.practiceValues + (parameter to value))
        }
    }

    fun continueToPaywall() {
        recordProductEvent(ProductEvent.Onboarding(OnboardingMilestone.PRACTICE_COMPLETED))
        recordProductEvent(ProductEvent.PaywallViewed(PaywallSource.ONBOARDING))
        moveTo(OnboardingStep.PAYWALL)
        mutableUiState.update {
            it.copy(pro = it.pro.copy(showPaywall = true, openedFromOnboarding = true))
        }
        loadProOffer()
    }

    /** System Back in the onboarding: the step before, its answers kept. The paywall goes back to the practice. */
    fun backInOnboarding() {
        mutableUiState.update { state ->
            if (state.setup != null || state.isSaving) return@update state
            when (state.step) {
                OnboardingStep.WELCOME -> state
                OnboardingStep.PROFILE -> state.copy(step = OnboardingStep.WELCOME)
                OnboardingStep.AQUARIUM -> state.copy(step = OnboardingStep.PROFILE, showAquariumValidationError = false)
                OnboardingStep.PARAMETERS -> state.copy(step = OnboardingStep.AQUARIUM, showParameterValidationError = false)
                OnboardingStep.PRACTICE -> state.copy(step = OnboardingStep.PARAMETERS)
                OnboardingStep.PAYWALL -> state.copy(
                    step = OnboardingStep.PRACTICE,
                    pro = state.pro.copy(showPaywall = false, openedFromOnboarding = false),
                )
            }
        }
    }

    fun openProPaywall() = showProPaywall(PaywallSource.SETTINGS)

    private fun showProPaywall(source: PaywallSource) {
        recordProductEvent(ProductEvent.PaywallViewed(source))
        mutableUiState.update {
            it.copy(pro = it.pro.copy(showPaywall = true, openedFromOnboarding = false))
        }
        loadProOffer()
    }

    fun closeProPaywall() {
        if (mutableUiState.value.setup == null) return
        mutableUiState.update {
            it.copy(pro = it.pro.copy(showPaywall = false, openedFromOnboarding = false))
        }
    }

    fun loadProOffer() {
        val coordinator = proPurchaseCoordinator ?: run {
            mutableUiState.update {
                it.copy(pro = it.pro.copy(isLoadingOffer = false, purchaseStatus = ProPurchaseStatus.ERROR, message = ProMessage.PLAY_UNAVAILABLE))
            }
            return
        }
        mutableUiState.update { it.copy(pro = it.pro.copy(isLoadingOffer = true, message = null)) }
        viewModelScope.launch {
            val lifetimeOffer = runCatching { coordinator.loadLifetimeOffer() }
            val annualOffer = runCatching { coordinator.loadOffer() }.getOrNull()
            lifetimeOffer
                .onSuccess { offer ->
                    mutableUiState.update { state ->
                        state.copy(
                            pro = state.pro.copy(
                                isLoadingOffer = false,
                                offer = annualOffer,
                                lifetimeOffer = offer,
                                purchaseStatus = if (state.pro.purchaseStatus == ProPurchaseStatus.ACTIVE) {
                                    ProPurchaseStatus.ACTIVE
                                } else {
                                    ProPurchaseStatus.IDLE
                                },
                            ),
                        )
                    }
                }
                .onFailure {
                    mutableUiState.update { state ->
                        state.copy(
                            pro = state.pro.copy(
                                isLoadingOffer = false,
                                purchaseStatus = if (state.pro.purchaseStatus == ProPurchaseStatus.ACTIVE) {
                                    ProPurchaseStatus.ACTIVE
                                } else {
                                    ProPurchaseStatus.ERROR
                                },
                                message = ProMessage.PLAY_UNAVAILABLE,
                            ),
                        )
                    }
                }
        }
    }

    fun startProPurchase() {
        val coordinator = proPurchaseCoordinator ?: return
        if (
            mutableUiState.value.pro.purchaseStatus in setOf(
                ProPurchaseStatus.AWAITING_PLAY_CONFIRMATION,
                ProPurchaseStatus.PENDING,
                ProPurchaseStatus.VERIFYING,
                ProPurchaseStatus.ACTIVE,
            )
        ) return
        updatePro(ProPurchaseStatus.VERIFYING)
        viewModelScope.launch {
            handleProOutcome(
                coordinator.startPurchase(),
                continuation = ProAuthenticationContinuation.START_PURCHASE,
            )
        }
    }

    fun startLifetimeProPurchase() {
        val coordinator = proPurchaseCoordinator ?: return
        if (
            mutableUiState.value.pro.purchaseStatus in setOf(
                ProPurchaseStatus.AWAITING_PLAY_CONFIRMATION,
                ProPurchaseStatus.PENDING,
                ProPurchaseStatus.VERIFYING,
                ProPurchaseStatus.ACTIVE,
            )
        ) return
        updatePro(ProPurchaseStatus.VERIFYING)
        viewModelScope.launch {
            handleProOutcome(
                coordinator.startLifetimePurchase(),
                continuation = ProAuthenticationContinuation.START_LIFETIME_PURCHASE,
            )
        }
    }

    fun restoreProPurchase() {
        val coordinator = proPurchaseCoordinator ?: return
        if (mutableUiState.value.pro.purchaseStatus == ProPurchaseStatus.VERIFYING) return
        updatePro(ProPurchaseStatus.VERIFYING)
        viewModelScope.launch {
            handleProOutcome(
                coordinator.restorePurchase(),
                continuation = ProAuthenticationContinuation.RESTORE_PURCHASE,
            )
        }
    }

    fun finishForFree() {
        viewModelScope.launch { persistOnboardingAquarium(keepPaywallOpen = false) }
    }

    /** Opens entry for the current Aquarium, [firstParameterIds] (the due tests) listed first. */
    fun openRapidSession(firstParameterIds: List<String> = emptyList()) {
        val setup = mutableUiState.value.setup ?: return
        dismissPistes()
        val draft = RapidSessionUiState(
            idempotencyKey = generateInteractionId(),
            aquariumId = setup.aquarium.id,
            occurredAtEpochMillis = currentTimeMillis(),
        )
        setRapidSession(draft)
        viewModelScope.launch {
            val context = aquariumRepository.loadRapidSessionContext(setup.aquarium.id)
            mutableUiState.update { state ->
                val current = state.rapidSession
                if (current?.idempotencyKey != draft.idempotencyKey) state else {
                    val hydrated = current.copy(
                        // A stable sort: requested parameters first, each group keeps its position order.
                        context = context.copy(activeParameters = context.activeParameters.sortedBy { it.id !in firstParameterIds }),
                        measurementInputs = context.measurementInputs,
                    )
                    savedStateHandle[rapidSessionDraftKey] = hydrated.toSnapshot()
                    state.copy(rapidSession = hydrated)
                }
            }
        }
    }

    fun openTasks() {
        dismissPistes()
        val today = LocalDate.now(ZoneId.of(currentTimeZoneId()))
        mutableUiState.update { state ->
            state.copy(
                tasks = state.tasks.copy(
                    isOpen = true,
                    dueDate = state.tasks.dueDate.ifBlank { today.toString() },
                    batteryOptimizationActive = taskReminderScheduler.isBatteryOptimizationActive(),
                ),
            )
        }
    }

    fun closeTasks() {
        mutableUiState.update { it.copy(tasks = it.tasks.copy(isOpen = false)) }
    }

    fun updateTaskTitle(value: String) = updateTasks { it.copy(title = value, showValidationError = false) }

    fun updateTaskDueDate(value: String) = updateTasks { it.copy(dueDate = value, showValidationError = false) }

    fun updateTaskTime(value: String) = updateTasks { it.copy(time = value, showValidationError = false) }

    fun selectTaskRecurrence(value: TaskRecurrence) = updateTasks {
        it.copy(
            recurrence = value,
            countsFrom = if (it.countsFromChosen) it.countsFrom else defaultCountsFrom(value),
            showValidationError = false,
        )
    }

    /** The N of « every N days », kept within [TASK_INTERVAL_DAYS]. */
    fun updateTaskIntervalDays(value: Int) = updateTasks {
        it.copy(intervalDays = value.coerceIn(TASK_INTERVAL_DAYS), showValidationError = false)
    }

    fun selectTaskCountsFrom(value: TaskCountsFrom) = updateTasks {
        it.copy(countsFrom = value, countsFromChosen = true, showValidationError = false)
    }

    fun selectTaskLinkedAction(type: MaintenanceActionType?, suggestedTitle: String) = updateTasks {
        it.copy(
            linkedAction = type,
            title = if (type != null && it.title.isBlank()) suggestedTitle else it.title,
            showValidationError = false,
        )
    }

    /** A blank form: nothing of the Task created or edited before is carried over. */
    fun startNewTask() = updateTasks {
        it.copy(
            title = "", time = "", recurrence = TaskRecurrence.ONCE, intervalDays = DEFAULT_TASK_INTERVAL_DAYS,
            countsFrom = TaskCountsFrom.DUE_DATE, countsFromChosen = false, linkedAction = null, editingOccurrenceId = null,
            dueDate = LocalDate.now(ZoneId.of(currentTimeZoneId())).toString(), showValidationError = false,
        )
    }

    /** The form filled with the Task as it is, through its pending [occurrence]. */
    fun editTask(occurrence: TaskOccurrence) = updateTasks {
        it.copy(
            title = occurrence.title,
            dueDate = LocalDate.of(occurrence.dueDate.year, occurrence.dueDate.month, occurrence.dueDate.day).toString(),
            time = occurrence.minuteOfDay?.let { minute -> "%02d:%02d".format(minute / 60, minute % 60) }.orEmpty(),
            recurrence = it.repeatByTaskId[occurrence.taskId]?.recurrence ?: TaskRecurrence.ONCE,
            intervalDays = it.repeatByTaskId[occurrence.taskId]?.intervalDays ?: DEFAULT_TASK_INTERVAL_DAYS,
            countsFrom = it.repeatByTaskId[occurrence.taskId]?.countsFrom ?: TaskCountsFrom.DUE_DATE,
            // The Task's own choice is kept when its recurrence changes.
            countsFromChosen = true,
            linkedAction = occurrence.maintenanceActionType,
            editingOccurrenceId = occurrence.id,
            showValidationError = false,
        )
    }

    private fun saveEditedTask(occurrenceId: String, form: TaskUiState, date: LocalDate, time: LocalTime?) {
        updateTasks { it.copy(isSaving = true, showValidationError = false) }
        viewModelScope.launch {
            runCatching {
                aquariumRepository.updateTask(
                    TaskEditInput(
                        occurrenceId = occurrenceId,
                        title = form.title,
                        recurrence = form.recurrence,
                        dueDate = TaskDate(date.year, date.monthValue, date.dayOfMonth),
                        minuteOfDay = time?.let { it.hour * 60 + it.minute },
                        timeZoneId = currentTimeZoneId(),
                        maintenanceActionType = form.linkedAction,
                        intervalDays = form.intervalDaysToSave,
                        countsFrom = form.countsFrom,
                    ),
                )
            }.onSuccess { updated ->
                taskReminderScheduler.schedule(updated.occurrence)
                updateTasks {
                    it.copy(
                        title = "", time = "", linkedAction = null, editingOccurrenceId = null, isSaving = false,
                        showValidationError = false, savedCount = it.savedCount + 1,
                    )
                }
            }.onFailure {
                updateTasks { it.copy(isSaving = false, showValidationError = true) }
            }
        }
    }

    fun createTask() {
        val aquariumId = mutableUiState.value.setup?.aquarium?.id ?: return
        val form = mutableUiState.value.tasks
        val date = runCatching { LocalDate.parse(form.dueDate.trim()) }.getOrNull()
        val time = form.time.trim().takeIf(String::isNotEmpty)?.let {
            runCatching { LocalTime.parse(it) }.getOrNull()
        }
        if (form.title.isBlank() || date == null || (form.time.isNotBlank() && time == null)) {
            updateTasks { it.copy(showValidationError = true) }
            return
        }
        form.editingOccurrenceId?.let { return saveEditedTask(it, form, date, time) }
        updateTasks { it.copy(isSaving = true, showValidationError = false) }
        viewModelScope.launch {
            runCatching {
                aquariumRepository.createTask(
                    TaskInput(
                        aquariumId = aquariumId,
                        title = form.title,
                        recurrence = form.recurrence,
                        firstDueDate = TaskDate(date.year, date.monthValue, date.dayOfMonth),
                        minuteOfDay = time?.let { it.hour * 60 + it.minute },
                        timeZoneId = currentTimeZoneId(),
                        maintenanceActionType = form.linkedAction,
                        intervalDays = form.intervalDaysToSave,
                        countsFrom = form.countsFrom,
                    ),
                )
            }.onSuccess { created ->
                taskReminderScheduler.schedule(created.occurrence)
                recordProductEvent(ProductEvent.TaskUsed(TaskUsage.CREATED))
                updateTasks {
                    it.copy(title = "", time = "", linkedAction = null, isSaving = false, showValidationError = false, savedCount = it.savedCount + 1)
                }
            }.onFailure {
                updateTasks { it.copy(isSaving = false, showValidationError = true) }
            }
        }
    }

    /** The pending-Occurrences flow then cancels the reminder through [TaskReminderScheduler.reconcile]. */
    fun deleteTask(occurrence: TaskOccurrence) {
        viewModelScope.launch {
            runCatching { aquariumRepository.deleteTask(occurrence.taskId) }
                .onSuccess { taskReminderScheduler.cancel(occurrence.id) }
        }
    }

    fun resolveTask(occurrence: TaskOccurrence, resolution: TaskResolution) {
        viewModelScope.launch {
            when (resolution) {
                TaskResolution.COMPLETED -> runCatching { taskCompleter.complete(occurrence) }
                TaskResolution.POSTPONED -> runCatching { taskCompleter.postponeOneDay(occurrence) }
                TaskResolution.IGNORED -> skipTask(occurrence)
            }
        }
    }

    /** Skipped: no next date shift, the Task comes back on its usual rhythm. */
    private suspend fun skipTask(occurrence: TaskOccurrence) {
        runCatching {
            aquariumRepository.resolveTaskOccurrence(
                TaskResolutionInput(
                    occurrenceId = occurrence.id,
                    resolution = TaskResolution.IGNORED,
                    resolvedAtEpochMillis = currentTimeMillis(),
                ),
            )
        }.onSuccess { result ->
            taskReminderScheduler.cancel(occurrence.id)
            result.nextOccurrence?.let(taskReminderScheduler::schedule)
            recordProductEvent(ProductEvent.TaskUsed(TaskUsage.SKIPPED))
        }
    }

    /**
     * A linked Tâche records its action (usual quantity) in a Session, then is resolved, even when not due yet.
     * [onFailed] lets the row re-enable its checkbox.
     */
    fun completeTask(occurrence: TaskOccurrence, onFailed: () -> Unit = {}) {
        if (occurrence.maintenanceActionType == null) return resolveTask(occurrence, TaskResolution.COMPLETED)
        viewModelScope.launch {
            runCatching {
                val recorded = taskCompleter.complete(occurrence)
                // A Tâche of another Aquarium (from the agenda) must not replace the displayed one's latest Session.
                if (recorded != null) {
                    mutableUiState.update { if (it.setup?.aquarium?.id == occurrence.aquariumId) it.copy(latestSession = recorded) else it }
                }
            }.onFailure { onFailed() }
        }
    }

    /** The profile follows the Aquarium; parameters and ranges stay as they are, the rhythm follows the new profile. */
    fun switchToEstablished() {
        val aquarium = mutableUiState.value.setup?.aquarium ?: return
        viewModelScope.launch { aquariumRepository.updateAquarium(aquarium.copy(profile = AquariumProfile.ESTABLISHED)) }
    }

    /** Hides the « looks cycled » card until a newer Session is recorded. */
    fun dismissCycledProposal() {
        val state = mutableUiState.value
        val aquariumId = state.setup?.aquarium?.id ?: return
        val sessionId = state.latestSession?.session?.id ?: return
        viewModelScope.launch { aquariumRepository.dismiss(aquariumId, CYCLED_PROPOSAL, sessionId) }
    }

    /** The vignette: the viewer when the shown Aquarium has a photo, otherwise the choice of a source. */
    fun openPhoto() {
        val aquarium = mutableUiState.value.setup?.aquarium ?: return
        val photoId = aquarium.photoId
        setPhoto(if (photoId != null) PhotoUiState.Viewer(aquarium.id, photoId) else PhotoUiState.SourceSheet(aquarium.id))
    }

    fun choosePhotoSource() {
        val target = (mutableUiState.value.photo as? PhotoUiState.Targeted)?.aquariumId ?: return
        setPhoto(PhotoUiState.SourceSheet(target))
    }

    /** null when the picker or the camera was cancelled. */
    fun onPhotoPicked(bytes: ByteArray?) {
        val target = (mutableUiState.value.photo as? PhotoUiState.SourceSheet)?.aquariumId ?: return
        if (bytes == null) return setPhoto(PhotoUiState.None)
        val processing = PhotoUiState.Processing(target)
        setPhoto(processing)
        viewModelScope.launch {
            val image = normalizePhoto(bytes)
            replacePhoto(processing, image?.let { PhotoUiState.Crop(target, it) } ?: PhotoUiState.Unreadable(target))
        }
    }

    fun confirmCrop(crop: SquareCrop) {
        val current = mutableUiState.value.photo as? PhotoUiState.Crop ?: return
        saveAquariumPhoto(current.aquariumId) { encodeAquariumPhoto(current.image, crop) }
    }

    fun cancelPhoto() = setPhoto(PhotoUiState.None)

    fun askRemovePhoto() {
        val viewer = mutableUiState.value.photo as? PhotoUiState.Viewer ?: return
        setPhoto(PhotoUiState.ConfirmRemove(viewer.aquariumId))
    }

    fun removePhoto() {
        val confirm = mutableUiState.value.photo as? PhotoUiState.ConfirmRemove ?: return
        saveAquariumPhoto(confirm.aquariumId) { null }
    }

    /** Decoded once per photo id; only the photos of current Aquariums stay in memory. */
    @OptIn(ExperimentalResourceApi::class)
    suspend fun aquariumPhoto(photoId: String): ImageBitmap? {
        cachedAquariumPhoto(photoId)?.let { return it }
        val bytes = aquariumRepository.readAquariumPhoto(photoId) ?: return null
        val image = withContext(Dispatchers.Default) { runCatching { bytes.decodeToImageBitmap() }.getOrNull() } ?: return null
        if (mutableUiState.value.aquariums.any { it.photoId == photoId }) photoCache[photoId] = image
        return image
    }

    private fun saveAquariumPhoto(aquariumId: String, jpeg: suspend () -> ByteArray?) {
        val processing = PhotoUiState.Processing(aquariumId)
        setPhoto(processing)
        viewModelScope.launch {
            val saved = runCatching { aquariumRepository.setAquariumPhoto(aquariumId, jpeg()) }
            replacePhoto(processing, if (saved.isSuccess) PhotoUiState.None else PhotoUiState.SaveFailed(aquariumId))
        }
    }

    /** The photo already decoded, without waiting: lets a thumbnail show it on its first frame. */
    fun cachedAquariumPhoto(photoId: String): ImageBitmap? = photoCache[photoId]

    private fun setPhoto(photo: PhotoUiState) {
        mutableUiState.update { it.copy(photo = photo) }
        savePhotoTarget()
    }

    // Leaves the state alone when the user moved on (cancelled, or started over) while the work ran.
    private fun replacePhoto(expected: PhotoUiState, next: PhotoUiState) {
        mutableUiState.update { if (it.photo == expected) it.copy(photo = next) else it }
        savePhotoTarget()
    }

    /** Only the source sheet waits on another app (picker, camera); every other step is dropped with the process. */
    private fun savePhotoTarget() {
        savedStateHandle[photoTargetKey] = (mutableUiState.value.photo as? PhotoUiState.SourceSheet)?.aquariumId
    }

    /** Opens « Ajouter un habitant » for the displayed Aquarium. */
    fun openAddInhabitant() {
        val setup = mutableUiState.value.setup ?: return
        mutableUiState.update { it.copy(addInhabitant = AddInhabitantUiState(setup.aquarium.id)) }
        viewModelScope.launch {
            // An unreadable encyclopedia leaves an empty search; the custom form still works.
            val species = try { loadSpecies() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            updateAddInhabitant { it.copy(species = species.orEmpty(), loadFailed = species == null) }
        }
    }

    /** From a fiche or the custom form back to the search; from the search, closes. */
    fun backInAddInhabitant() = mutableUiState.update { state ->
        val add = state.addInhabitant ?: return@update state
        state.copy(
            addInhabitant = if (add.ficheSpeciesId != null || add.custom) {
                add.copy(ficheSpeciesId = null, custom = false, saveFailed = false)
            } else {
                null
            },
        )
    }

    fun updateSpeciesQuery(query: String) = updateAddInhabitant { it.copy(query = query) }

    fun selectSpeciesKind(kind: SpeciesKind?) = updateAddInhabitant { it.copy(kind = kind) }

    fun openSpeciesFiche(speciesId: String) = updateAddInhabitant { add ->
        val species = add.species?.firstOrNull { it.id == speciesId } ?: return@updateAddInhabitant add
        add.copy(ficheSpeciesId = species.id, count = species.minGroup, saveFailed = false)
    }

    fun openCustomInhabitant() = updateAddInhabitant {
        it.copy(custom = true, count = 1, customName = "", customFamily = null, showCustomError = false, saveFailed = false)
    }

    fun changeInhabitantCount(count: Int) = updateAddInhabitant { it.copy(count = count.coerceAtLeast(1)) }

    fun updateCustomInhabitantName(name: String) = updateAddInhabitant { it.copy(customName = name, showCustomError = false) }

    fun selectCustomInhabitantFamily(family: DrawingFamily) =
        updateAddInhabitant { it.copy(customFamily = family, showCustomError = false) }

    /** Adds the fiche's species or the custom one, whatever its verdict (the fiche never forbids), then shows the home. */
    fun confirmAddInhabitant() {
        val add = mutableUiState.value.addInhabitant ?: return
        if (add.isSaving) return
        val species = add.ficheSpecies
        val customName = add.customName.trim()
        val family = species?.family ?: add.customFamily
        if (family == null || species == null && (!add.custom || customName.isEmpty())) {
            updateAddInhabitant { it.copy(showCustomError = true) }
            return
        }
        updateAddInhabitant { it.copy(isSaving = true, saveFailed = false) }
        viewModelScope.launch {
            try {
                aquariumRepository.addInhabitant(add.aquariumId, species?.id, customName.takeIf { species == null }, family, add.count)
                mutableUiState.update { it.copy(addInhabitant = null, destination = MainDestination.TANK) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                updateAddInhabitant { it.copy(isSaving = false, saveFailed = true) }
            }
        }
    }

    /** Removes [count] animals of a present group; a stale group (already changed on another device) or a failed write calls [onFailed]. */
    fun removeInhabitants(inhabitantId: String, count: Int, onFailed: () -> Unit) {
        viewModelScope.launch {
            try {
                aquariumRepository.removeInhabitants(inhabitantId, count)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                onFailed()
            }
        }
    }

    private fun updateAddInhabitant(transform: (AddInhabitantUiState) -> AddInhabitantUiState) =
        mutableUiState.update { state -> state.addInhabitant?.let { state.copy(addInhabitant = transform(it)) } ?: state }

    fun openRhythmSettings() = mutableUiState.update { it.copy(showRhythmSettings = true) }

    fun openCalculators() = mutableUiState.update { it.copy(showCalculators = true) }

    fun closeCalculators() = mutableUiState.update { it.copy(showCalculators = false) }

    /** The editor shared with onboarding, filled with the current Aquarium's Parameters as they are stored. */
    fun openParameterSettings() {
        val setup = mutableUiState.value.setup ?: return
        mutableUiState.update { state ->
            state.copy(
                showParameterSettings = true,
                showParameterValidationError = false,
                parameters = setup.parameters.sortedBy(ParameterDefinition::position).map { definition ->
                    ParameterEditorState.from(
                        ParameterDefinitionDraft(
                            parameter = definition.parameter,
                            isActive = definition.isActive,
                            position = definition.position,
                            unit = definition.unit,
                            precision = definition.precision,
                            indicativeMinimum = definition.indicativeMinimum,
                            indicativeMaximum = definition.indicativeMaximum,
                        ),
                    )
                },
            )
        }
    }

    /** Saves what changed, then leaves. An invalid row, or no active Parameter, keeps the screen open with its error. */
    fun closeParameterSettings() {
        val setup = mutableUiState.value.setup
        if (setup == null) {
            mutableUiState.update { it.copy(showParameterSettings = false) }
            return
        }
        val drafts = configuredParameters()?.takeIf { it.any(ParameterDefinitionDraft::isActive) } ?: run {
            mutableUiState.update { it.copy(showParameterValidationError = true) }
            return
        }
        val stored = setup.parameters.associateBy(ParameterDefinition::parameter)
        viewModelScope.launch {
            runCatching {
                drafts.forEach { draft ->
                    val current = stored[draft.parameter] ?: return@forEach
                    val updated = current.copy(
                        isActive = draft.isActive,
                        position = draft.position,
                        unit = draft.unit,
                        precision = draft.precision,
                        indicativeMinimum = draft.indicativeMinimum,
                        indicativeMaximum = draft.indicativeMaximum,
                    )
                    if (updated != current) aquariumRepository.updateParameterDefinition(updated)
                }
            }.onSuccess {
                mutableUiState.update { it.copy(showParameterSettings = false) }
            }.onFailure {
                mutableUiState.update { it.copy(showParameterValidationError = true) }
            }
        }
    }

    fun closeRhythmSettings() = mutableUiState.update { it.copy(showRhythmSettings = false) }

    /** null follows the profile default; [NEVER_INTERVAL_DAYS] never reminds. */
    fun updateAnalysisInterval(parameterDefinitionId: String, days: Int?) {
        viewModelScope.launch { aquariumRepository.updateAnalysisInterval(parameterDefinitionId, days) }
    }

    /**
     * Back in the foreground (after a notification tap, say), the day may have changed since the collectors last ran:
     * due tests, the series, the Sunday summary and every « today » on the home are computed again.
     */
    fun refreshForToday() {
        val day = today()
        mutableUiState.update { it.copy(computedForDay = day) }
        refreshWeekly()
        val setup = mutableUiState.value.setup ?: return
        viewModelScope.launch {
            runCatching {
                dueTests(
                    setup,
                    aquariumRepository.observeReadingSamples(setup.aquarium.id, currentTimeZoneId()).first(),
                    day,
                    aquariumRepository.addedDays(setup.aquarium.id, currentTimeZoneId()),
                )
            }.onSuccess { due ->
                mutableUiState.update { if (it.setup?.aquarium?.id == setup.aquarium.id) it.copy(dueTests = due) else it }
            }
        }
    }

    /**
     * Series and Sunday summary in their own job, latest call wins: the collectors that call it are never delayed,
     * and a failure (an invalid imported zone, say) leaves the previous values instead of stopping them.
     */
    private fun refreshWeekly() {
        weeklyJob?.cancel()
        weeklyJob = viewModelScope.launch {
            runCatching {
                val today = today()
                val zoneId = currentTimeZoneId()
                val histories = aquariumRepository.aquariumHistories(zoneId)
                val series = weeklySeries(histories, today, ZoneId.of(zoneId))
                val shownId = mutableUiState.value.setup?.aquarium?.id
                val summary = summaryWeekStart(today)?.let { start ->
                    histories.firstOrNull { it.setup.aquarium.id == shownId }?.let { weeklySummary(it, start, series) }
                }
                Triple(series, shownId, summary)
            }.onSuccess { (series, shownId, summary) ->
                mutableUiState.update {
                    it.copy(maintenanceSeries = series, weeklySummary = summary.takeIf { _ -> it.setup?.aquarium?.id == shownId })
                }
            }
        }
    }

    fun today(): TaskDate = dayOf(currentTimeMillis())

    /** The local day of [epochMillis] in the clock's time zone. */
    fun dayOf(epochMillis: Long): TaskDate = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.of(currentTimeZoneId())).toLocalDate()
        .let { TaskDate(it.year, it.monthValue, it.dayOfMonth) }

    /** Back or « × »: an untouched Session closes at once, one with something typed asks first. */
    fun closeRapidSession() {
        val draft = mutableUiState.value.rapidSession
        if (draft != null && draft.hasContent && !draft.isSaving && !draft.confirmDiscard) {
            mutableUiState.update { it.copy(rapidSession = it.rapidSession?.copy(confirmDiscard = true)) }
        } else {
            setRapidSession(null)
        }
    }

    fun keepRapidSession() = mutableUiState.update { it.copy(rapidSession = it.rapidSession?.copy(confirmDiscard = false)) }

    fun discardRapidSession() = setRapidSession(null)

    fun openSessionDetails() {
        mutableUiState.update { state ->
            state.copy(
                pistesAfterSave = emptyList(),
                sessionDetail = state.latestSession,
                sessionDetailSetup = null,
                sessionDetailReturnsToTimeline = false,
            )
        }
    }

    fun closeSessionDetails() {
        mutableUiState.update {
            it.copy(
                sessionDetail = null,
                sessionDetailSetup = null,
                sessionDetailReturnsToTimeline = false,
                showDeleteConfirmation = false,
            )
        }
    }

    fun editSession() {
        val recorded = mutableUiState.value.sessionDetail ?: return
        val setup = mutableUiState.value.setup ?: return
        val draft = RapidSessionUiState(
            idempotencyKey = recorded.session.id,
            aquariumId = recorded.session.aquariumId,
            occurredAtEpochMillis = recorded.session.occurredAtEpochMillis,
            editingSessionId = recorded.session.id,
        )
        setRapidSession(draft)
        viewModelScope.launch {
            val context = aquariumRepository.loadRapidSessionContext(recorded.session.aquariumId)
            val observations = recorded.events.associateBy { it.type }
            mutableUiState.update { state ->
                val current = state.rapidSession
                if (current?.editingSessionId != recorded.session.id) state else {
                    val hydrated = current.copy(
                        context = context,
                        measurementInputs = context.measurementInputs + recorded.measurements.associate {
                            it.parameterDefinitionId to it.value.displayInput(decimalSeparator())
                        },
                        actions = recorded.maintenanceActions.associate { action ->
                            action.type to MaintenanceActionInput(
                                type = action.type,
                                quantity = action.quantity.displayInput(decimalSeparator()),
                                unit = action.unit.orEmpty(),
                                product = action.product.orEmpty(),
                            )
                        },
                        showObservation = EventType.OBSERVATION in observations,
                        observation = observations[EventType.OBSERVATION]?.note.orEmpty(),
                        showIncident = EventType.INCIDENT in observations,
                        incident = observations[EventType.INCIDENT]?.note.orEmpty(),
                    )
                    savedStateHandle[rapidSessionDraftKey] = hydrated.toSnapshot()
                    state.copy(rapidSession = hydrated)
                }
            }
        }
    }

    fun requestSessionDeletion() {
        mutableUiState.update { it.copy(showDeleteConfirmation = true) }
    }

    fun cancelSessionDeletion() {
        mutableUiState.update { it.copy(showDeleteConfirmation = false) }
    }

    fun confirmSessionDeletion() {
        val sessionId = mutableUiState.value.sessionDetail?.session?.id ?: return
        mutableUiState.update { it.copy(showDeleteConfirmation = false) }
        viewModelScope.launch {
            aquariumRepository.deleteSession(sessionId)
            mutableUiState.update { it.copy(sessionDetail = null, sessionDetailSetup = null) }
        }
    }

    fun selectDestination(destination: MainDestination) {
        mutableUiState.update { it.copy(destination = destination, pistesAfterSave = emptyList()) }
        when (destination) {
            MainDestination.HISTORY -> if (timelineJob == null) observeTimeline()
            MainDestination.TRENDS -> {
                recordProductEvent(ProductEvent.GraphViewed(mutableUiState.value.trends.period.toGraphPeriod()))
                observeTrends()
            }
            else -> Unit
        }
    }

    fun selectTimelinePeriod(period: TimelinePeriod) = updateTimelineFilter {
        it.copy(period = period)
    }

    fun selectTimelineAquarium(aquariumId: String?) = updateTimelineFilter {
        it.copy(aquariumId = aquariumId)
    }

    fun selectTimelineParameter(parameterDefinitionId: String?) = updateTimelineFilter {
        it.copy(parameterDefinitionId = parameterDefinitionId)
    }

    fun selectTimelineAction(type: MaintenanceActionType?) = updateTimelineFilter {
        it.copy(maintenanceActionType = type)
    }

    fun selectTrendPeriod(period: TrendPeriod) {
        recordProductEvent(ProductEvent.GraphViewed(period.toGraphPeriod()))
        mutableUiState.update { state ->
            state.copy(trends = state.trends.copy(period = period, advancedEnabled = false))
        }
        observeTrends()
    }

    fun selectTrendParameter(parameterDefinitionId: String?) {
        mutableUiState.update { state ->
            state.copy(
                trends = state.trends.copy(selectedParameterDefinitionId = parameterDefinitionId),
            )
        }
    }

    fun showCompleteProHistory() {
        if (!mutableUiState.value.proAppliesToShownAquarium) {
            openProPaywall()
            return
        }
        mutableUiState.update { state ->
            state.copy(
                trends = state.trends.copy(
                    advancedEnabled = true,
                    customStartDate = "",
                    customEndDate = "",
                    customDateError = false,
                ),
            )
        }
        observeTrends()
    }

    fun updateTrendCustomStart(value: String) = mutableUiState.update { state ->
        state.copy(trends = state.trends.copy(customStartDate = value, customDateError = false))
    }

    fun updateTrendCustomEnd(value: String) = mutableUiState.update { state ->
        state.copy(trends = state.trends.copy(customEndDate = value, customDateError = false))
    }

    fun applyTrendCustomPeriod() {
        val trends = mutableUiState.value.trends
        val window = trends.customWindowOrNull()
        if (!mutableUiState.value.proAppliesToShownAquarium || window == null) {
            mutableUiState.update { state ->
                state.copy(trends = state.trends.copy(customDateError = true))
            }
            return
        }
        mutableUiState.update { state ->
            state.copy(trends = state.trends.copy(advancedEnabled = true, customDateError = false))
        }
        observeTrends()
    }

    fun selectTrendIntervention(sessionId: String) {
        mutableUiState.update { state ->
            val analysis = state.trends.advancedAnalysis?.snapshot?.let { snapshot ->
                AdvancedTrendAnalysis.create(snapshot, sessionId)
            }
            state.copy(
                trends = state.trends.copy(
                    selectedInterventionSessionId = sessionId,
                    advancedAnalysis = analysis,
                ),
            )
        }
    }

    fun retryTrends() = observeTrends()

    fun openTimelineSession(sessionId: String) {
        mutableUiState.update { state ->
            val entry = state.timeline.entries.firstOrNull { it.session.id == sessionId }
                ?: return@update state
            state.copy(
                sessionDetail = RecordedSession(
                    session = entry.session,
                    measurements = entry.measurements.map { it.measurement },
                    maintenanceActions = entry.maintenanceActions,
                    events = entry.events,
                ),
                sessionDetailSetup = null,
                sessionDetailReturnsToTimeline = true,
            )
        }
        // A Session of another Aquarium is read and edited against that Aquarium's name and Parameters.
        val state = mutableUiState.value
        val aquariumId = state.sessionDetail?.session?.takeIf { it.id == sessionId }?.aquariumId ?: return
        if (aquariumId == state.setup?.aquarium?.id) return
        viewModelScope.launch {
            val setup = aquariumRepository.loadSetup(aquariumId) ?: return@launch
            mutableUiState.update {
                if (it.sessionDetail?.session?.id == sessionId) it.copy(sessionDetailSetup = setup) else it
            }
        }
    }

    fun toggleTimelineFilters() {
        mutableUiState.update { state ->
            state.copy(timeline = state.timeline.copy(filtersExpanded = !state.timeline.filtersExpanded))
        }
    }

    fun retryTimeline() = observeTimeline()

    /** A Session never lies in the future: a step past now stops at now. */
    fun shiftSessionTimeByMinutes(minutes: Int) = updateRapidSession {
        it.copy(occurredAtEpochMillis = (it.occurredAtEpochMillis + minutes * 60_000L).coerceAtMost(currentTimeMillis()))
    }

    /** When the Session took place, as a day and a time in the device's time zone. */
    fun sessionDateTime(epochMillis: Long): LocalDateTime =
        Instant.ofEpochMilli(epochMillis).atZone(ZoneId.of(currentTimeZoneId())).toLocalDateTime()

    /** The last day a Session may be dated: today, in the device's time zone. */
    fun latestSessionDate(): LocalDate = sessionDateTime(currentTimeMillis()).toLocalDate()

    /** Dates the Session at [date] and [time] (a past test written down later); a moment past now stops at now. */
    fun setSessionDateTime(date: LocalDate, time: LocalTime) = updateRapidSession {
        val chosen = date.atTime(time).atZone(ZoneId.of(currentTimeZoneId())).toInstant().toEpochMilli()
        it.copy(occurredAtEpochMillis = chosen.coerceAtMost(currentTimeMillis()))
    }

    fun updateMeasurement(parameterDefinitionId: String, value: String) = updateRapidSession {
        it.copy(
            measurementInputs = it.measurementInputs + (parameterDefinitionId to value),
            saveError = false,
        )
    }

    fun toggleMaintenanceAction(type: MaintenanceActionType) = updateRapidSession { state ->
        if (type in state.actions) {
            state.copy(actions = state.actions - type, editingAction = null)
        } else {
            state.copy(
                actions = state.actions + (type to defaultMaintenanceInput(type, state.context?.lastMaintenanceActions?.get(type))),
                saveError = false,
            )
        }
    }

    fun editMaintenanceAction(type: MaintenanceActionType) = updateRapidSession {
        it.copy(editingAction = if (it.editingAction == type) null else type)
    }

    fun updateMaintenanceQuantity(type: MaintenanceActionType, value: String) = updateAction(type) {
        it.copy(quantity = value)
    }

    fun updateMaintenanceUnit(type: MaintenanceActionType, value: String) = updateAction(type) {
        it.copy(unit = value)
    }

    fun updateMaintenanceProduct(type: MaintenanceActionType, value: String) = updateAction(type) {
        it.copy(product = value)
    }

    fun toggleObservation() = updateRapidSession { it.copy(showObservation = !it.showObservation) }

    fun updateObservation(value: String) = updateRapidSession { it.copy(observation = value, saveError = false) }

    fun toggleIncident() = updateRapidSession { it.copy(showIncident = !it.showIncident) }

    fun updateIncident(value: String) = updateRapidSession { it.copy(incident = value, saveError = false) }

    fun applySuggestion(parameterDefinitionId: String) = updateRapidSession { state ->
        val definition = state.context?.activeParameters?.firstOrNull { it.id == parameterDefinitionId }
        val suggestion = (state.pendingConcerns[parameterDefinitionId] as? MeasurementConcern.Implausible)?.suggestion
        if (definition == null || suggestion == null) return@updateRapidSession state
        val scale = 10.0.pow(definition.precision)
        state.copy(
            measurementInputs = state.measurementInputs + (parameterDefinitionId to (round(suggestion * scale) / scale).displayInput(decimalSeparator())),
            pendingConcerns = state.pendingConcerns - parameterDefinitionId,
            saveError = false,
        )
    }

    fun dismissConcerns() = updateRapidSession { it.copy(pendingConcerns = emptyMap()) }

    /**
     * Editing skips the big-jump check: the context cannot tell which reading is the edited Session's own.
     * A Session dated before the last reading skips it too: the jump is measured from an earlier reading, to the Session's time.
     */
    private fun RapidSessionUiState.concerns(): Map<String, MeasurementConcern> {
        val context = context ?: return emptyMap()
        return context.activeParameters.mapNotNull { definition ->
            val value = evaluateMeasurement(measurementInputs[definition.id].orEmpty(), definition).value
                ?: return@mapNotNull null
            val lastAt = context.lastMeasurementTimes[definition.id]
            val concern = checkMeasurement(
                definition,
                value,
                context.lastMeasurements[definition.id].takeIf { editingSessionId == null && lastAt != null && lastAt <= occurredAtEpochMillis },
                lastAt,
                occurredAtEpochMillis,
            )
            concern?.let { definition.id to it }
        }.toMap()
    }

    fun saveRapidSession(confirmed: Boolean = false) {
        val draft = mutableUiState.value.rapidSession ?: return
        if (!draft.canSave) return
        if (!confirmed) {
            val concerns = draft.concerns()
            if (concerns.isNotEmpty()) {
                updateRapidSession { it.copy(pendingConcerns = concerns) }
                return
            }
        }
        // An edit only resolves the actions it adds, not the ones the Session already had.
        val previousTypes = mutableUiState.value.sessionDetail?.takeIf { draft.editingSessionId == it.session.id }
            ?.maintenanceActions?.map { it.type }?.toSet().orEmpty()
        val isFirstSession = draft.editingSessionId == null && mutableUiState.value.latestSession == null
        val latestBefore = mutableUiState.value.latestSession
        mutableUiState.update { it.copy(rapidSession = draft.copy(isSaving = true, saveError = false, pendingConcerns = emptyMap())) }
        viewModelScope.launch {
            runCatching {
                if (draft.editingSessionId == null) {
                    aquariumRepository.saveRapidSession(
                        RapidSessionInput(
                            aquariumId = draft.aquariumId,
                            occurredAtEpochMillis = draft.occurredAtEpochMillis,
                            idempotencyKey = draft.idempotencyKey,
                            measurementInputs = draft.measurementInputs,
                            maintenanceActions = draft.actions.values.toList(),
                            observation = draft.observation,
                            incident = draft.incident,
                        ),
                    )
                } else {
                    aquariumRepository.updateSession(
                        SessionEditInput(
                            sessionId = draft.editingSessionId,
                            aquariumId = draft.aquariumId,
                            occurredAtEpochMillis = draft.occurredAtEpochMillis,
                            measurementInputs = draft.measurementInputs,
                            maintenanceActions = draft.actions.values.toList(),
                            observation = draft.observation,
                            incident = draft.incident,
                        ),
                    )
                }
            }.onSuccess { recorded ->
                savedStateHandle[rapidSessionDraftKey] = null
                // A Session dated before the latest one (a past test written down later) is not the latest.
                val isLatest = latestBefore == null ||
                    latestBefore.session.aquariumId != recorded.session.aquariumId ||
                    latestBefore.session.id == recorded.session.id ||
                    recorded.session.occurredAtEpochMillis >= latestBefore.session.occurredAtEpochMillis
                mutableUiState.update {
                    it.copy(
                        rapidSession = null,
                        latestSession = if (isLatest) recorded else it.latestSession,
                        sessionDetail = if (draft.editingSessionId == null) null else recorded,
                    )
                }
                if (
                    draft.editingSessionId == null &&
                    accountCoordinator?.shouldInviteToAccount() == true
                ) {
                    mutableUiState.update {
                        it.copy(accountInvitationPrompt = AccountInvitationPrompt.AFTER_SESSION_CONFIRMATION)
                    }
                }
                val isNewSession = draft.editingSessionId == null
                // Advice reads the water as it is now: an older Session written down later gets none.
                val pistesAdvices = if (isNewSession && isLatest) showPistesAfterSave(recorded) else null
                // An action done on a past day ticks only the Tâches due by that day.
                runCatching { taskCompleter.completeLinked(recorded, previousTypes, doneOn = dayOf(recorded.session.occurredAtEpochMillis)) }
                recordProductEvent(
                    ProductEvent.SessionSaved(
                        if (draft.editingSessionId == null) SessionUsage.CREATED else SessionUsage.EDITED,
                    ),
                )
                if (isFirstSession) recordProductEvent(ProductEvent.FirstSessionSaved)
                if (isNewSession) {
                    // Calm: no advice for this Session (unknown counts as not calm) and not a cycling tank.
                    val cycling = mutableUiState.value.setup?.aquarium?.profile == AquariumProfile.CYCLING
                    val calm = pistesAdvices?.isEmpty() == true && !cycling
                    lastNewSessionCalm = calm
                    reviewCoordinator?.onNewSessionSaved(calm)
                    maybeAskForReview()
                }
            }.onFailure {
                updateRapidSession { it.copy(isSaving = false, saveError = true) }
            }
        }
    }

    /** Shows the advices for a new Session and returns them; null when they cannot be computed. */
    private fun showPistesAfterSave(recorded: RecordedSession): List<DatedPisteAdvice>? {
        val state = mutableUiState.value
        val setup = state.setup?.takeIf { it.aquarium.id == recorded.session.aquariumId } ?: return null
        // A water change in this very Session already answers the overdue one.
        val overdue = recorded.maintenanceActions.none { it.type == MaintenanceActionType.WATER_CHANGE } &&
            overdueLinkedAction(state.tasks.pendingOccurrences, setup.aquarium.id, MaintenanceActionType.WATER_CHANGE, today())
        val advices = pistesAdvices(
            setup.parameters,
            recorded.measurements.map { ReadingSample(it.parameterDefinitionId, it.value, dayOf(recorded.session.occurredAtEpochMillis)) },
            setup.aquarium.profile,
            overdue,
        )
        mutableUiState.update { it.copy(pistesAfterSave = advices) }
        return advices
    }

    // The pistes sheet only follows a non-calm Session, so closing it never asks for a review.
    fun dismissPistes() = mutableUiState.update { it.copy(pistesAfterSave = emptyList()) }

    /** Whether the latest new Session saved in this process was calm: a stored pending prompt may only follow such a Session. */
    private var lastNewSessionCalm = false

    /**
     * Asks for a review when one is due and nothing else is asking: the first request shows our dialog, the later
     * ones go straight to Google. Only right after a calm Session saved in this process, once nothing else asks.
     */
    fun maybeAskForReview() {
        val coordinator = reviewCoordinator ?: return
        if (!lastNewSessionCalm) return
        val state = mutableUiState.value
        if (state.reviewDiscoveryVisible || state.feedback.isOpen ||
            state.accountInvitationPrompt == AccountInvitationPrompt.AFTER_SESSION_CONFIRMATION ||
            state.pistesAfterSave.isNotEmpty()
        ) {
            return
        }
        when (coordinator.pendingPrompt()) {
            ReviewPrompt.NONE -> lastNewSessionCalm = false
            ReviewPrompt.DISCOVERY -> {
                lastNewSessionCalm = false
                mutableUiState.update { it.copy(reviewDiscoveryVisible = true) }
            }
            // Google's window must not open over the account screens.
            ReviewPrompt.DIRECT -> if (state.account.step == AccountStep.HIDDEN) {
                lastNewSessionCalm = false
                coordinator.requestDirect()
            }
        }
    }

    /**
     * Answers the first-time dialog. « Laisser un avis » opens the store page when [openStorePage] exists (Google advises
     * against triggering the In-App Review API from a button); otherwise it falls back to the gateway.
     */
    fun answerReviewDiscovery(leaveReview: Boolean, openStorePage: (() -> Unit)? = null) {
        mutableUiState.update { it.copy(reviewDiscoveryVisible = false) }
        val viaStore = leaveReview && openStorePage != null
        reviewCoordinator?.onDiscoveryAnswered(leaveReview && !viaStore)
        if (viaStore) openStorePage?.invoke()
    }

    fun continueAfterSessionConfirmation() {
        val coordinator = accountCoordinator ?: return
        val prompt = mutableUiState.value.accountInvitationPrompt
        if (prompt == AccountInvitationPrompt.NONE) return
        mutableUiState.update { it.copy(accountInvitationPrompt = AccountInvitationPrompt.NONE) }
        viewModelScope.launch {
            runCatching { coordinator.markInvitationOffered() }
                .onSuccess {
                    mutableUiState.update {
                        it.copy(account = AccountUiState(AccountStep.INVITATION))
                    }
                    maybeAskForReview()
                }
                .onFailure {
                    mutableUiState.update { it.copy(accountInvitationPrompt = prompt) }
                }
        }
    }

    fun openAccountMethods() = updateAccount { it.copy(step = AccountStep.METHODS, error = null) }

    fun dismissAccount() {
        updateAccount { AccountUiState() }
        maybeAskForReview()
    }

    fun openMagicEmail() = updateAccount { it.copy(step = AccountStep.MAGIC_EMAIL, error = null) }

    fun updateAccountEmail(value: String) = updateAccount { it.copy(email = value, error = null) }

    fun signInWithGoogle() = launchAccountAction(AccountError.AUTHENTICATION) {
        requireNotNull(accountCoordinator).signInWithGoogle()
    }

    fun requestMagicLink() {
        val email = mutableUiState.value.account.email
        launchAccountAction(AccountError.AUTHENTICATION) {
            requireNotNull(accountCoordinator).requestMagicLink(email)
        }
    }

    fun completeAccountCallback(callbackUrl: String) {
        viewModelScope.launch {
            val target = runCatching {
                resolveAuthenticationCallbackTarget { accountControlCoordinator?.pendingDeletion() }
            }.getOrElse {
                mutableUiState.update { state ->
                    state.copy(
                        accountSettings = state.accountSettings.copy(
                            isWorking = false,
                            failure = AccountControlFailure.LOCAL_DATA,
                            safeMessage = AccountSafeMessage.AUTHENTICATION_LINK_FAILED,
                        ),
                    )
                }
                return@launch
            }
            when (target) {
                AuthenticationCallbackTarget.ACCOUNT_DELETION -> launchDeletionReauthentication {
                    requireNotNull(accountControlCoordinator).completeDeletionReauthentication(callbackUrl)
                }
                AuthenticationCallbackTarget.ACCOUNT_ACTIVATION -> launchAccountAction(AccountError.AUTHENTICATION) {
                    requireNotNull(accountCoordinator).completeMagicLink(callbackUrl)
                }
            }
        }
    }

    /** Whether this build can sign in: the welcome screen then offers it to someone who already has an account. */
    val canSignIn: Boolean get() = accountCoordinator != null

    /**
     * Signing in before any Aquarium exists: the first synchronization brings the account's own. Until it lands (or a
     * moment passes for an empty account or no network) the onboarding stays hidden, so no second Aquarium is created.
     */
    private fun awaitAccountAquariums() {
        mutableUiState.update { it.copy(isRestoringAccount = true) }
        viewModelScope.launch {
            withTimeoutOrNull(ACCOUNT_RESTORE_TIMEOUT_MILLIS) { uiState.first { it.setup != null } }
            mutableUiState.update { it.copy(isRestoringAccount = false) }
        }
    }

    fun retryAccountMigration() = launchAccountAction(AccountError.MIGRATION) {
        requireNotNull(accountCoordinator).resumePendingMigration()
    }

    private fun launchAccountAction(
        failure: AccountError,
        action: suspend () -> AccountActivationResult,
    ) {
        if (accountCoordinator == null) return
        updateAccount { it.copy(step = AccountStep.WORKING, error = null) }
        viewModelScope.launch {
            handleAccountResult(
                result = runCatching { action() }.getOrElse { AccountActivationResult.Failed("failed") },
                failure = failure,
            )
        }
    }

    private fun handleAccountResult(result: AccountActivationResult, failure: AccountError) {
        updateAccount { current ->
            when (result) {
                AccountActivationResult.Activated -> AccountUiState()
                AccountActivationResult.AwaitingAuthentication -> current.copy(step = AccountStep.WAITING_BROWSER)
                AccountActivationResult.Cancelled -> current.copy(step = AccountStep.METHODS, error = null)
                AccountActivationResult.ExpiredLink -> current.copy(step = AccountStep.ERROR, error = AccountError.EXPIRED_LINK)
                AccountActivationResult.MagicLinkSent -> current.copy(step = AccountStep.MAGIC_SENT)
                AccountActivationResult.IgnoredCallback -> AccountUiState()
                AccountActivationResult.ReauthenticationRequired -> AccountUiState(AccountStep.METHODS)
                is AccountActivationResult.Failed -> current.copy(step = AccountStep.ERROR, error = failure)
                is AccountActivationResult.MigrationFailed -> current.copy(
                    step = AccountStep.ERROR,
                    error = AccountError.MIGRATION,
                )
            }
        }
        if (result == AccountActivationResult.Activated) {
            refreshAccountSettings()
            if (mutableUiState.value.setup == null) awaitAccountAquariums()
            val continuation = mutableUiState.value.pro.actionAfterAuthentication
            viewModelScope.launch {
                refreshProEntitlement()
                resumeProAuthenticationContinuation(
                    continuation = continuation,
                    startAnnualPurchase = ::startProPurchase,
                    startLifetimePurchase = ::startLifetimeProPurchase,
                    restorePurchase = ::restoreProPurchase,
                )
            }
        }
    }

    private suspend fun handleProOutcome(
        outcome: ProPurchaseOutcome,
        continuation: ProAuthenticationContinuation?,
    ) {
        when (outcome) {
            ProPurchaseOutcome.AwaitingPlayConfirmation -> updatePro(ProPurchaseStatus.AWAITING_PLAY_CONFIRMATION)
            ProPurchaseOutcome.Pending -> updatePro(ProPurchaseStatus.PENDING, ProMessage.PURCHASE_PENDING)
            ProPurchaseOutcome.Cancelled -> updatePro(ProPurchaseStatus.CANCELLED, ProMessage.PURCHASE_CANCELLED)
            ProPurchaseOutcome.NotEntitled -> updatePro(ProPurchaseStatus.IDLE)
            ProPurchaseOutcome.AuthenticationRequired -> {
                // « Sign in again » only speaks to someone who has an account on this device.
                val message = if (hasAccountOnDevice()) ProMessage.AUTHENTICATION_REQUIRED else ProMessage.ACCOUNT_NEEDED
                mutableUiState.update { state ->
                    state.copy(
                        pro = state.pro.copy(
                            purchaseStatus = ProPurchaseStatus.ERROR,
                            message = message,
                            actionAfterAuthentication = continuation,
                        ),
                    )
                }
                if (accountCoordinator != null && persistOnboardingAquarium(keepPaywallOpen = true)) {
                    updateAccount { it.copy(step = AccountStep.METHODS, error = null, forPro = true) }
                }
            }
            is ProPurchaseOutcome.Entitled -> {
                outcome.entitlement.analyticsProductOrNull()?.let {
                    recordProductEvent(ProductEvent.EntitlementConfirmed(active = true, product = it))
                }
                updatePro(ProPurchaseStatus.ACTIVE, ProMessage.ACTIVE)
            }
            is ProPurchaseOutcome.Failed -> updatePro(ProPurchaseStatus.ERROR, ProMessage.VERIFICATION_FAILED)
        }
    }

    private suspend fun hasAccountOnDevice(): Boolean =
        runCatching { accountControlCoordinator?.identity() != null }.getOrDefault(false)

    private suspend fun refreshProEntitlement() {
        val coordinator = proPurchaseCoordinator ?: return
        when (val outcome = coordinator.refreshEntitlement()) {
            is ProPurchaseOutcome.Entitled -> {
                outcome.entitlement.analyticsProductOrNull()?.let {
                    recordProductEvent(ProductEvent.EntitlementConfirmed(active = true, product = it))
                }
                updatePro(ProPurchaseStatus.ACTIVE, ProMessage.ACTIVE)
            }
            ProPurchaseOutcome.NotEntitled -> {
                updatePro(ProPurchaseStatus.IDLE)
            }
            // Without an account there is no Pro to refresh and nothing to say; with one, its session needs renewing.
            ProPurchaseOutcome.AuthenticationRequired -> if (hasAccountOnDevice()) {
                updatePro(ProPurchaseStatus.ERROR, ProMessage.AUTHENTICATION_REQUIRED)
            } else {
                updatePro(ProPurchaseStatus.IDLE)
            }
            is ProPurchaseOutcome.Failed -> updatePro(
                ProPurchaseStatus.ERROR,
                ProMessage.VERIFICATION_FAILED,
            )
            else -> Unit
        }
    }

    private fun updatePro(status: ProPurchaseStatus, message: ProMessage? = null) {
        mutableUiState.update { state ->
            state.copy(
                pro = state.pro.copy(
                    purchaseStatus = status,
                    message = message,
                    actionAfterAuthentication = null,
                ),
            )
        }
        if (mutableUiState.value.destination == MainDestination.TRENDS) observeTrends()
    }

    private suspend fun persistOnboardingAquarium(keepPaywallOpen: Boolean): Boolean {
        val state = mutableUiState.value
        if (state.setup != null) {
            if (!keepPaywallOpen) hideProPaywall()
            return true
        }
        if (state.isSaving) return false
        val volume = state.volumeInput.toDecimalOrNull() ?: return false
        val parameters = configuredParameters() ?: return false
        mutableUiState.update { it.copy(isSaving = true) }
        return runCatching {
            aquariumRepository.createConfiguredAquarium(
                name = state.aquariumName,
                volume = volume,
                volumeUnit = state.volumeUnit,
                profile = state.profile,
                parameters = parameters,
            )
        }.fold(
            onSuccess = {
                recordProductEvent(ProductEvent.Onboarding(OnboardingMilestone.COMPLETED))
                if (!keepPaywallOpen) hideProPaywall()
                true
            },
            onFailure = {
                mutableUiState.update { current ->
                    current.copy(
                        isSaving = false,
                        pro = current.pro.copy(
                            purchaseStatus = ProPurchaseStatus.ERROR,
                            message = ProMessage.SAVE_FAILED,
                        ),
                    )
                }
                false
            },
        )
    }

    private fun hideProPaywall() {
        mutableUiState.update { current ->
            current.copy(
                pro = current.pro.copy(
                    showPaywall = false,
                    openedFromOnboarding = false,
                ),
            )
        }
    }

    private fun updateAccount(transform: (AccountUiState) -> AccountUiState) {
        mutableUiState.update { it.copy(account = transform(it.account)) }
    }

    private fun updateAction(
        type: MaintenanceActionType,
        transform: (MaintenanceActionInput) -> MaintenanceActionInput,
    ) = updateRapidSession { state ->
        val action = state.actions[type] ?: return@updateRapidSession state
        state.copy(actions = state.actions + (type to transform(action)), saveError = false)
    }

    private fun updateRapidSession(transform: (RapidSessionUiState) -> RapidSessionUiState) {
        mutableUiState.update { state ->
            state.rapidSession?.let {
                val updated = transform(it)
                savedStateHandle[rapidSessionDraftKey] = updated.toSnapshot()
                state.copy(rapidSession = updated)
            } ?: state
        }
    }

    private fun setRapidSession(draft: RapidSessionUiState?) {
        savedStateHandle[rapidSessionDraftKey] = draft?.toSnapshot()
        mutableUiState.update { it.copy(rapidSession = draft) }
    }

    private suspend fun restoreRapidSessionContext(setup: AquariumSetup) {
        val draft = mutableUiState.value.rapidSession ?: return
        if (draft.context != null || draft.aquariumId != setup.aquarium.id) return
        val context = aquariumRepository.loadRapidSessionContext(setup.aquarium.id)
        mutableUiState.update { state ->
            val current = state.rapidSession
            if (current == null || current.idempotencyKey != draft.idempotencyKey) state else {
                val hydrated = current.copy(
                    context = context,
                    measurementInputs = context.measurementInputs + current.measurementInputs,
                )
                savedStateHandle[rapidSessionDraftKey] = hydrated.toSnapshot()
                state.copy(rapidSession = hydrated)
            }
        }
    }

    private fun updateTimelineFilter(transform: (TimelineUiState) -> TimelineUiState) {
        mutableUiState.update { state ->
            state.copy(timeline = transform(state.timeline))
        }
        observeTimeline()
    }

    private fun updateTasks(transform: (TaskUiState) -> TaskUiState) {
        mutableUiState.update { it.copy(tasks = transform(it.tasks)) }
    }

    private fun updateAquariumEditor(transform: (AquariumEditorUiState) -> AquariumEditorUiState) {
        mutableUiState.update { state ->
            state.aquariumEditor?.let { state.copy(aquariumEditor = transform(it)) } ?: state
        }
    }

    private fun activateAquariumContext(aquarium: Aquarium) = activateAquariumContext(aquarium.id)

    private fun activateAquariumContext(aquariumId: String) {
        mutableUiState.update { state ->
            state.copy(
                // The Parameter filter is an id of the previous Aquarium: kept, it would match nothing and blank History.
                timeline = state.timeline.copy(aquariumId = aquariumId, parameterDefinitionId = null),
                trends = state.trends.copy(selectedParameterDefinitionId = null),
            )
        }
        // A timeline observer left on the previous Aquarium (we may be on TANK or MORE) must not survive the switch.
        timelineJob?.cancel()
        timelineJob = null
        when (mutableUiState.value.destination) {
            MainDestination.HISTORY -> observeTimeline()
            MainDestination.TRENDS -> observeTrends(aquariumId)
            else -> Unit
        }
    }

    private fun observeTimeline() {
        timelineJob?.cancel()
        val timeline = mutableUiState.value.timeline
        val since = timeline.period.days?.let { days ->
            currentTimeMillis() - days * 24L * 60L * 60L * 1_000L
        }
        mutableUiState.update { state ->
            state.copy(
                timeline = state.timeline.copy(
                    isLoading = true,
                    hasRecoverableError = false,
                    // The previous filter's inhabitant lines must not show while the new ones load.
                    inhabitantChanges = emptyList(),
                ),
            )
        }
        timelineJob = viewModelScope.launch {
            launch {
                // Inhabitant lines are extra: a failing read must not turn the Chronologie into an error.
                aquariumRepository.observeInhabitantTimeline(
                    TimelineFilter(sinceEpochMillisInclusive = since, aquariumId = timeline.aquariumId),
                ).catch { }.collect { changes ->
                    mutableUiState.update { state ->
                        state.copy(timeline = state.timeline.copy(inhabitantChanges = changes))
                    }
                }
            }
            aquariumRepository.observeTimeline(
                TimelineFilter(
                    sinceEpochMillisInclusive = since,
                    aquariumId = timeline.aquariumId,
                    parameterDefinitionId = timeline.parameterDefinitionId,
                    maintenanceActionType = timeline.maintenanceActionType,
                ),
            ).catch {
                mutableUiState.update { state ->
                    state.copy(
                        timeline = state.timeline.copy(
                            isLoading = false,
                            hasRecoverableError = true,
                        ),
                    )
                }
            }.collect { entries ->
                mutableUiState.update { state ->
                    state.copy(
                        timeline = state.timeline.copy(
                            isLoading = false,
                            entries = entries,
                            hasRecoverableError = false,
                        ),
                    )
                }
            }
        }
    }

    private fun observeTrends(aquariumId: String? = null) {
        val selectedAquariumId = aquariumId ?: mutableUiState.value.setup?.aquarium?.id ?: return
        trendsJob?.cancel()
        val period = mutableUiState.value.trends.period
        mutableUiState.update { state ->
            state.copy(
                trends = state.trends.copy(
                    isLoading = true,
                    hasRecoverableError = false,
                ),
            )
        }
        trendsJob = viewModelScope.launch {
            val trendsState = mutableUiState.value.trends
            val isProAdvanced = mutableUiState.value.proAppliesTo(selectedAquariumId) && trendsState.advancedEnabled
            if (isProAdvanced) {
                aquariumRepository.observeAdvancedTrends(
                    aquariumId = selectedAquariumId,
                    customWindow = trendsState.customWindowOrNull(),
                ).catch {
                    mutableUiState.update { state ->
                        state.copy(trends = state.trends.copy(isLoading = false, hasRecoverableError = true))
                    }
                }.collect { advanced ->
                    val selectedIntervention = mutableUiState.value.trends.selectedInterventionSessionId
                        ?.takeIf { id -> advanced.events.any { it.sessionId == id } }
                    val analysis = AdvancedTrendAnalysis.create(advanced, selectedIntervention)
                    mutableUiState.update { state ->
                        val selected = state.trends.selectedParameterDefinitionId
                            ?.takeIf { id -> advanced.series.any { it.definition.id == id } }
                        state.copy(
                            trends = state.trends.copy(
                                isLoading = false,
                                snapshot = advanced.asTrendSnapshot(period),
                                selectedParameterDefinitionId = selected,
                                selectedInterventionSessionId = selectedIntervention,
                                advancedAnalysis = analysis,
                                hasRecoverableError = false,
                            ),
                        )
                    }
                }
                return@launch
            }
            aquariumRepository.observeFreeTrends(selectedAquariumId, period)
                .catch {
                    mutableUiState.update { state ->
                        state.copy(
                            trends = state.trends.copy(
                                isLoading = false,
                                hasRecoverableError = true,
                            ),
                        )
                    }
                }
                .collect { snapshot ->
                    mutableUiState.update { state ->
                        val selected = state.trends.selectedParameterDefinitionId
                            ?.takeIf { id -> snapshot.series.any { it.definition.id == id } }
                        state.copy(
                            trends = state.trends.copy(
                                isLoading = false,
                                snapshot = snapshot,
                                advancedEnabled = false,
                                advancedAnalysis = null,
                                selectedInterventionSessionId = null,
                                selectedParameterDefinitionId = selected,
                                hasRecoverableError = false,
                            ),
                        )
                    }
                }
        }
    }

    private fun TrendsUiState.customWindowOrNull(): TrendWindow? {
        if (customStartDate.isBlank() && customEndDate.isBlank()) return null
        return runCatching {
            val zone = ZoneId.of(currentTimeZoneId())
            val start = LocalDate.parse(customStartDate).atStartOfDay(zone).toInstant().toEpochMilli()
            val end = LocalDate.parse(customEndDate).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1L
            TrendWindow(start, end)
        }.getOrNull()
    }

    private fun moveTo(step: OnboardingStep) {
        mutableUiState.update { it.copy(step = step) }
    }

    private fun recordProductEvent(event: ProductEvent) {
        runCatching { productTelemetry.record(event) }
    }

    private fun updateParameter(
        parameter: BuiltInParameter,
        transform: (ParameterEditorState) -> ParameterEditorState,
    ) {
        mutableUiState.update { state ->
            state.copy(
                parameters = state.parameters.map {
                    if (it.parameter == parameter) transform(it) else it
                },
                showParameterValidationError = false,
            )
        }
    }

    private fun configuredParameters(): List<ParameterDefinitionDraft>? =
        mutableUiState.value.parameters.mapIndexed { index, parameter ->
            parameter.toDraft(index) ?: return null
        }

    companion object {
        private const val ACCOUNT_RESTORE_TIMEOUT_MILLIS = 20_000L
        private const val rapidSessionDraftKey = "rapid-session-draft"
        internal const val photoTargetKey = "photo-target"

        fun factory(
            repository: AquariumRepository,
            taskReminderScheduler: TaskReminderScheduler = NoOpTaskReminderScheduler,
            accountCoordinator: AccountActivationCoordinator? = null,
            accountControlCoordinator: AccountControlCoordinator? = null,
            proPurchaseCoordinator: ProPurchaseCoordinator? = null,
            productTelemetry: ProductTelemetry = DisabledProductTelemetry,
            crashReporter: CrashReporter = DisabledCrashReporter,
            feedbackGateway: FeedbackGateway = DisabledFeedbackGateway,
            reviewCoordinator: ReviewCoordinator? = null,
            onSyncRetryRequested: () -> Unit = {},
            currentTimeMillis: () -> Long = System::currentTimeMillis,
            currentTimeZoneId: () -> String = { ZoneId.systemDefault().id },
        ): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    HomeViewModel(
                        aquariumRepository = repository,
                        taskReminderScheduler = taskReminderScheduler,
                        accountCoordinator = accountCoordinator,
                        accountControlCoordinator = accountControlCoordinator,
                        proPurchaseCoordinator = proPurchaseCoordinator,
                        productTelemetry = productTelemetry,
                        crashReporter = crashReporter,
                        feedbackGateway = feedbackGateway,
                        reviewCoordinator = reviewCoordinator,
                        onSyncRetryRequested = onSyncRetryRequested,
                        currentTimeMillis = currentTimeMillis,
                        currentTimeZoneId = currentTimeZoneId,
                        savedStateHandle = createSavedStateHandle(),
                    )
                }
            }
    }
}

internal fun ProEntitlement.analyticsProductOrNull(): ProProduct? = when (productId) {
    ANNUAL_PRO_PRODUCT_ID -> ProProduct.ANNUAL
    LIFETIME_PRO_PRODUCT_ID -> ProProduct.LIFETIME
    else -> null
}

private const val CYCLED_PROPOSAL = "cycled"

private object NoOpTaskReminderScheduler : TaskReminderScheduler {
    override fun schedule(occurrence: TaskOccurrence) = Unit
    override fun cancel(occurrenceId: String) = Unit
    override fun reconcile(occurrences: List<TaskOccurrence>) = Unit
    override fun scheduleDueTests(at: TaskDate?) = Unit
    override fun scheduleWeeklySummary() = Unit
    override fun isBatteryOptimizationActive(): Boolean = false
}

private fun RapidSessionUiState.toSnapshot() = RapidSessionDraftSnapshot(
    idempotencyKey = idempotencyKey,
    aquariumId = aquariumId,
    occurredAtEpochMillis = occurredAtEpochMillis,
    editingSessionId = editingSessionId,
    measurementInputs = measurementInputs,
    actions = actions.values.map {
        MaintenanceActionDraftSnapshot(
            type = it.type.name,
            quantity = it.quantity,
            unit = it.unit,
            product = it.product,
        )
    },
    editingAction = editingAction?.name,
    showObservation = showObservation,
    observation = observation,
    showIncident = showIncident,
    incident = incident,
)

private fun RapidSessionDraftSnapshot.toUiState(): RapidSessionUiState {
    val restoredActions = actions.mapNotNull { snapshot ->
        runCatching { MaintenanceActionType.valueOf(snapshot.type) }.getOrNull()?.let { type ->
            type to MaintenanceActionInput(
                type = type,
                quantity = snapshot.quantity,
                unit = snapshot.unit,
                product = snapshot.product,
            )
        }
    }.toMap()
    return RapidSessionUiState(
        idempotencyKey = idempotencyKey,
        aquariumId = aquariumId,
        occurredAtEpochMillis = occurredAtEpochMillis,
        editingSessionId = editingSessionId,
        measurementInputs = measurementInputs,
        actions = restoredActions,
        editingAction = editingAction?.let { name ->
            runCatching { MaintenanceActionType.valueOf(name) }.getOrNull()
        },
        showObservation = showObservation,
        observation = observation,
        showIncident = showIncident,
        incident = incident,
    )
}

private data class OptionalDecimal(val value: Double?)

private fun String.toOptionalDecimal(): OptionalDecimal? =
    if (isBlank()) OptionalDecimal(null) else toDecimalOrNull()?.let(::OptionalDecimal)

private fun String.toDecimalOrNull(): Double? = parseDecimalInput(this)

/** A stored decimal back in a field, written with [decimalSeparator] as the person types it (« 7,8 » in French). */
internal fun Double?.displayInput(decimalSeparator: Char = regionalDecimalSeparator()): String = when {
    this == null -> ""
    this % 1.0 == 0.0 -> toLong().toString()
    else -> toString().replace('.', decimalSeparator)
}

/** The decimal separator of the regional format locale, the same locale [LocalizedFormatters] uses. */
internal fun regionalDecimalSeparator(): Char =
    java.text.DecimalFormatSymbols.getInstance(java.util.Locale.getDefault(java.util.Locale.Category.FORMAT)).decimalSeparator

/** The usual quantity of an action: the last recorded one, else the built-in default. */
fun defaultMaintenanceInput(type: MaintenanceActionType, last: MaintenanceAction?): MaintenanceActionInput =
    if (last != null) {
        MaintenanceActionInput(type, last.quantity.displayInput(), last.unit.orEmpty(), last.product.orEmpty())
    } else {
        when (type) {
            MaintenanceActionType.WATER_CHANGE -> MaintenanceActionInput(type, "20", "%")
            MaintenanceActionType.FERTILIZATION -> MaintenanceActionInput(type, "1", "mL")
            else -> MaintenanceActionInput(type)
        }
    }

private fun TrendPeriod.toGraphPeriod(): GraphPeriod = when (this) {
    TrendPeriod.SEVEN_DAYS -> GraphPeriod.DAYS_7
    TrendPeriod.THIRTY_DAYS -> GraphPeriod.DAYS_30
    TrendPeriod.NINETY_DAYS -> GraphPeriod.DAYS_90
}

private fun SyncFailureCategory?.toAnalyticsCategory(): AnalyticsSyncFailureCategory = when (this) {
    SyncFailureCategory.NETWORK -> AnalyticsSyncFailureCategory.NETWORK
    SyncFailureCategory.CONFLICT -> AnalyticsSyncFailureCategory.CONFLICT
    SyncFailureCategory.SERVER -> AnalyticsSyncFailureCategory.SERVER
    SyncFailureCategory.UNKNOWN, null -> AnalyticsSyncFailureCategory.UNKNOWN
}
