package com.maximerollin.aqualog

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maximerollin.aqualog.sharing.SharingActions
import com.maximerollin.aqualog.sharing.NotifiableTask
import com.maximerollin.aqualog.sharing.SharingSheet
import com.maximerollin.aqualog.sharing.SharingStep
import com.maximerollin.aqualog.sharing.SharingViewModel

/**
 * Links configured by the host app and how to open them. A page counts as configured only when it is an `https://` URL, the
 * support address only when it is a plain e-mail address; anything else, blank included, is not configured.
 */
class ExternalLinks(
    val privacyUrl: String = "",
    val termsUrl: String = "",
    val supportEmail: String = "",
    /** The app's version, said in the subject of a support e-mail. */
    val appVersion: String = "",
    /** The build number, shown with [appVersion] at the foot of More. */
    val appBuild: String = "",
    val open: (String) -> Unit = {},
) {
    /** Opens the privacy policy, or null when no page is configured. */
    val openPrivacy: (() -> Unit)? get() = opener(privacyUrl)

    /** Opens the terms of use, or null when no page is configured. */
    val openTerms: (() -> Unit)? get() = opener(termsUrl)

    /** The support address, or null when none is configured. */
    val configuredSupportEmail: String? get() = supportEmail.takeIf(SupportEmail::matches)

    private fun opener(url: String): (() -> Unit)? = if (url.startsWith("https://")) ({ open(url) }) else null
}

private val SupportEmail = Regex("""[^\s@?&#%]+@[^\s@?&#%]+""")

/** The `mailto:` URI of a support e-mail to [email] whose subject is [subject]; the body is left empty for the user. */
internal fun supportMailto(email: String, subject: String): String = "mailto:$email?subject=${subject.percentEncoded()}"

private fun String.percentEncoded(): String = buildString {
    this@percentEncoded.encodeToByteArray().forEach { byte ->
        val char = byte.toInt().toChar()
        if (byte >= 0 && (char.isLetterOrDigit() || char in "-._~")) {
            append(char)
        } else {
            append('%').append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
        }
    }
}

@Composable
fun AquaLogApp(
    viewModel: HomeViewModel,
    onExportData: () -> Unit,
    onImportData: () -> Unit,
    externalLinks: ExternalLinks,
    rateApp: (() -> Unit)? = null,
    onExportSpreadsheet: () -> Unit = {},
    /** Null in a build without accounts. */
    sharingViewModel: SharingViewModel? = null,
    /** Opens the system's share sheet with a message holding an invitation link. */
    onShareText: (String) -> Unit = {},
    /** Opens the QR code reader; null where there is none. */
    onScanInvitation: (() -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // A notification tap brings back a home computed on an earlier day.
    LifecycleStartEffect(viewModel) {
        viewModel.refreshForToday()
        onStopOrDispose { }
    }
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
    ) { contentPadding ->
        AquaLogContent(
            state = uiState,
            viewModel = viewModel,
            onExportData = onExportData,
            onExportSpreadsheet = onExportSpreadsheet,
            onImportData = onImportData,
            externalLinks = externalLinks,
            rateApp = rateApp,
            contentPadding = contentPadding,
            sharing = sharingViewModel?.let { sharing ->
                remember(sharing, onScanInvitation) {
                    SharingEntry(
                        sharing.canInvite, sharing::open, sharing::editName, onScanInvitation?.takeIf { sharing.canInvite },
                        openNotifications = sharing::openNotifications,
                    )
                }
            },
        )
    }
    if (sharingViewModel != null) SharingHost(uiState, viewModel, sharingViewModel, onShareText)
}

/** The sharing sheet over whatever is shown. It steps aside for the account screens and comes back once signed in. */
@Composable
private fun SharingHost(
    home: HomeUiState,
    homeViewModel: HomeViewModel,
    sharingViewModel: SharingViewModel,
    onShareText: (String) -> Unit,
) {
    val sharing by sharingViewModel.uiState.collectAsStateWithLifecycle()
    val accountId = home.accountSettings.identity?.accountId
    LaunchedEffect(accountId) {
        if (accountId != null && sharing.step == SharingStep.ACCOUNT) sharingViewModel.retry()
    }
    // An Aquarium whose owner deleted their account is offered for recovery at each start until someone answers.
    val waiting = home.aquariums.firstOrNull { it.awaitingRecovery }
    LaunchedEffect(waiting, sharing.step == SharingStep.CLOSED) { waiting?.let(sharingViewModel::offerRecovery) }
    // Pro lifts the limit that stopped the invitation.
    LaunchedEffect(home.accountProActive) {
        if (home.accountProActive && sharing.step == SharingStep.JOIN_LIMIT) sharingViewModel.retry()
    }
    if (sharing.step == SharingStep.CLOSED || home.account.step != AccountStep.HIDDEN || home.pro.showPaywall) return
    SharingSheet(
        state = sharing,
        participants = home.participants[sharing.aquarium?.id].orEmpty(),
        ownAccountId = accountId,
        canInvite = sharingViewModel.canInvite,
        actions = SharingActions(
            onCreateAccount = homeViewModel::openAccountMethods,
            onNameChange = sharingViewModel::updateName,
            onSaveName = sharingViewModel::saveName,
            onSendLink = onShareText,
            onCreateInvitation = sharingViewModel::createInvitation,
            onRevokeInvitation = sharingViewModel::revokeInvitation,
            onRemoveMember = sharingViewModel::removeMember,
            onLeave = sharingViewModel::leave,
            onRetry = sharingViewModel::retry,
            onAcceptInvitation = sharingViewModel::acceptInvitation,
            onRecover = sharingViewModel::recover,
            onOpenPaywall = homeViewModel::openInvitationPaywall,
            onOpenAquarium = { id ->
                sharingViewModel.close()
                homeViewModel.showJoinedAquarium(id)
            },
            onDismiss = sharingViewModel::close,
            onSessionNotifications = sharingViewModel::setSessionNotifications,
            onInhabitantNotifications = sharingViewModel::setInhabitantNotifications,
            onTaskNotifications = sharingViewModel::setTaskNotifications,
            onOneTaskNotifications = sharingViewModel::setTaskNotifications,
        ),
        onDismiss = sharingViewModel::close,
        // Each Tâche once, by its pending Occurrence: a one-off already done will not notify again.
        tasks = home.tasks.pendingOccurrences.filter { it.aquariumId == sharing.aquarium?.id }
            .distinctBy { it.taskId }
            .map { NotifiableTask(it.taskId, it.title) },
    )
}
