package com.maximerollin.aqualog.sharing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.maximerollin.aqualog.currentLocalizedFormatters
import com.maximerollin.aqualog.resources.*
import com.maximerollin.aqualog.shared.ActiveInvitation
import com.maximerollin.aqualog.shared.ActivityNotificationSettings
import com.maximerollin.aqualog.shared.AquariumParticipant
import com.maximerollin.aqualog.shared.InvitationLink
import com.maximerollin.aqualog.ui.theme.CarnetSectionTitle
import com.maximerollin.aqualog.ui.theme.FilledField
import org.jetbrains.compose.resources.stringResource

/** What the sharing sheet asks for; every default does nothing, for tests. */
internal class SharingActions(
    val onCreateAccount: () -> Unit = {},
    val onNameChange: (String) -> Unit = {},
    val onSaveName: () -> Unit = {},
    val onSendLink: (String) -> Unit = {},
    val onCreateInvitation: () -> Unit = {},
    val onRevokeInvitation: () -> Unit = {},
    val onRemoveMember: (accountId: String) -> Unit = {},
    val onLeave: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onAcceptInvitation: () -> Unit = {},
    val onRecover: () -> Unit = {},
    val onOpenPaywall: () -> Unit = {},
    /** Shows the Aquarium joined, or one already shared. */
    val onOpenAquarium: (aquariumId: String) -> Unit = {},
    val onDismiss: () -> Unit = {},
    val onSessionNotifications: (Boolean) -> Unit = {},
    val onInhabitantNotifications: (Boolean) -> Unit = {},
    val onTaskNotifications: (Boolean) -> Unit = {},
    val onOneTaskNotifications: (taskId: String, on: Boolean) -> Unit = { _, _ -> },
)

/** A Tâche of the Aquarium whose completion can be muted on its own. */
internal data class NotifiableTask(val id: String, val title: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SharingSheet(
    state: SharingUiState,
    participants: List<AquariumParticipant>,
    ownAccountId: String?,
    canInvite: Boolean,
    actions: SharingActions,
    onDismiss: () -> Unit,
    tasks: List<NotifiableTask> = emptyList(),
) {
    // Opened in full: half a QR code cannot be scanned.
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SharingContent(state, participants, ownAccountId, canInvite, actions, tasks)
    }
}

@Composable
internal fun SharingContent(
    state: SharingUiState,
    participants: List<AquariumParticipant>,
    ownAccountId: String?,
    canInvite: Boolean,
    actions: SharingActions,
    tasks: List<NotifiableTask> = emptyList(),
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal = 20.dp).padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val aquarium = state.aquarium
        CarnetSectionTitle(
            when {
                state.isJoining && state.step != SharingStep.NAME -> stringResource(Res.string.join_title)
                aquarium == null -> stringResource(Res.string.sharing_name_title)
                state.isNotifications && state.step != SharingStep.ACCOUNT ->
                    stringResource(Res.string.activity_settings_title, aquarium.name)
                state.step == SharingStep.RECOVERY -> stringResource(Res.string.recovery_title, aquarium.name)
                aquarium.isMember -> stringResource(Res.string.sharing_participants)
                else -> stringResource(Res.string.share_aquarium_named, aquarium.name)
            },
        )
        when (state.step) {
            SharingStep.CLOSED -> Unit
            SharingStep.LOADING -> if (state.error == null) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            SharingStep.ACCOUNT -> {
                Text(stringResource(if (state.isJoining) Res.string.join_account_needed else Res.string.sharing_account_needed))
                Button(actions.onCreateAccount, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(Res.string.sharing_account_action))
                }
            }
            SharingStep.NAME -> NameStep(state, actions)
            SharingStep.INVITATION -> if (aquarium != null && state.invitation != null) {
                InvitationStep(aquarium.name, state.invitation, state.isWorking, actions)
            }
            SharingStep.NO_INVITATION -> if (canInvite) {
                Text(stringResource(Res.string.sharing_no_link))
                Button(actions.onCreateInvitation, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !state.isWorking) {
                    Text(stringResource(Res.string.sharing_create_link))
                }
            }
            SharingStep.FULL -> Text(stringResource(Res.string.sharing_full))
            SharingStep.MEMBER -> Text(stringResource(Res.string.sharing_member_explanation))
            SharingStep.JOIN -> {
                val name = state.joinAquariumName.orEmpty()
                Text(
                    state.joinOwnerName?.let { stringResource(Res.string.join_invited_by, it, name) }
                        ?: stringResource(Res.string.join_invited, name),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(stringResource(Res.string.join_explanation))
                Button(actions.onAcceptInvitation, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !state.isWorking) {
                    Text(stringResource(Res.string.join_accept))
                }
                TextButton(actions.onDismiss, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(Res.string.not_now)) }
            }
            SharingStep.JOIN_LIMIT -> {
                Text(stringResource(Res.string.join_limit, state.joinAquariumName.orEmpty()))
                Button(actions.onOpenPaywall, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(Res.string.more_pro_banner_action))
                }
                TextButton(actions.onDismiss, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(Res.string.not_now)) }
            }
            SharingStep.JOIN_REFUSED -> {
                Text(refusalText(state.refusal, state.joinAquariumName.orEmpty()))
                val known = state.joinAquariumId?.takeIf { state.refusal == JoinRefusal.ALREADY_MEMBER }
                if (known != null) OpenAquarium { actions.onOpenAquarium(known) } else CloseAction(actions.onDismiss)
            }
            SharingStep.RECOVERY -> {
                Text(stringResource(Res.string.recovery_explanation))
                Button(actions.onRecover, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !state.isWorking) {
                    Text(stringResource(Res.string.recovery_action))
                }
                TextButton(actions.onDismiss, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(Res.string.not_now)) }
            }
            SharingStep.RECOVERED -> {
                Text(
                    stringResource(Res.string.recovery_done, aquarium?.name.orEmpty()),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                CloseAction(actions.onDismiss)
            }
            SharingStep.RECOVERY_TAKEN -> {
                Text(
                    stringResource(Res.string.recovery_taken, aquarium?.name.orEmpty()),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                CloseAction(actions.onDismiss)
            }
            SharingStep.NOTIFICATIONS -> state.notifications?.let { settings ->
                NotificationsStep(settings, tasks, enabled = !state.isWorking, actions)
            }
            SharingStep.JOINED -> {
                Text(
                    stringResource(Res.string.join_done, state.joinAquariumName.orEmpty()),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                state.joinAquariumId?.let { id -> OpenAquarium { actions.onOpenAquarium(id) } }
            }
        }
        state.error?.let { error ->
            Text(
                stringResource(if (error == SharingError.OFFLINE) Res.string.sharing_error_offline else Res.string.sharing_error_failed),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
            )
            // Elsewhere the button that failed is still there.
            if (state.step == SharingStep.LOADING) {
                Button(actions.onRetry, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(Res.string.retry)) }
            }
        }
        if (aquarium != null && state.step in StepsWithParticipants && participants.size > 1) {
            Participants(participants, ownAccountId, isOwner = !aquarium.isMember, state.isWorking, actions)
        }
        if (state.step in LeavingSteps && aquarium != null) LeaveAction(aquarium.name, state.isWorking, actions.onLeave)
    }
}

private val StepsWithParticipants =
    setOf(SharingStep.INVITATION, SharingStep.NO_INVITATION, SharingStep.FULL, SharingStep.MEMBER, SharingStep.RECOVERY)

/** Declining to recover an Aquarium is leaving it. */
private val LeavingSteps = setOf(SharingStep.MEMBER, SharingStep.RECOVERY)

@Composable
private fun NotificationsStep(
    settings: ActivityNotificationSettings,
    tasks: List<NotifiableTask>,
    enabled: Boolean,
    actions: SharingActions,
) {
    Text(stringResource(Res.string.activity_settings_explanation))
    Column {
        SwitchRow(stringResource(Res.string.activity_settings_sessions), settings.sessions, enabled, actions.onSessionNotifications)
        SwitchRow(stringResource(Res.string.activity_settings_inhabitants), settings.inhabitants, enabled, actions.onInhabitantNotifications)
        SwitchRow(stringResource(Res.string.activity_settings_tasks), settings.tasks, enabled, actions.onTaskNotifications)
    }
    // Muting one Tâche only matters while the others still notify.
    if (settings.tasks && tasks.isNotEmpty()) {
        Text(
            stringResource(Res.string.activity_settings_each_task),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column {
            tasks.forEach { task ->
                SwitchRow(task.title, task.id !in settings.mutedTaskIds, enabled) { actions.onOneTaskNotifications(task.id, it) }
            }
        }
    }
}

/** The whole row toggles, and reads as one switch. */
@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun refusalText(refusal: JoinRefusal?, aquariumName: String): String = when (refusal) {
    JoinRefusal.EXPIRED -> stringResource(Res.string.join_expired)
    JoinRefusal.FULL -> stringResource(Res.string.join_full)
    JoinRefusal.OWN_AQUARIUM -> stringResource(Res.string.join_own)
    JoinRefusal.ALREADY_MEMBER -> stringResource(Res.string.join_already, aquariumName)
    JoinRefusal.NOT_AN_INVITATION -> stringResource(Res.string.join_not_invitation)
    JoinRefusal.SCANNER_UNAVAILABLE -> stringResource(Res.string.join_scanner_unavailable)
    JoinRefusal.INVALID, null -> stringResource(Res.string.join_invalid)
}

@Composable
private fun OpenAquarium(onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(Res.string.join_open)) }

@Composable
private fun CloseAction(onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(Res.string.close)) }

@Composable
private fun NameStep(state: SharingUiState, actions: SharingActions) {
    Text(stringResource(Res.string.sharing_name_description))
    FilledField(
        value = state.nameInput,
        onValueChange = actions.onNameChange,
        label = stringResource(Res.string.sharing_name_label),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(actions.onSaveName, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = state.canSaveName) {
        Text(stringResource(if (state.aquarium == null && !state.isJoining) Res.string.sharing_name_save else Res.string.sharing_continue))
    }
}

@Composable
private fun InvitationStep(aquariumName: String, invitation: ActiveInvitation, isWorking: Boolean, actions: SharingActions) {
    val link = InvitationLink.of(invitation.token, Locale.current.language)
    val message = stringResource(Res.string.sharing_message, aquariumName, link)
    var confirmRevoke by remember { mutableStateOf(false) }
    Text(stringResource(Res.string.sharing_scan_hint))
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        QrCode(link, stringResource(Res.string.sharing_qr_description, aquariumName), Modifier.widthIn(max = 280.dp))
    }
    Text(
        stringResource(Res.string.sharing_expires, currentLocalizedFormatters().date(invitation.expiresAtEpochMillis)),
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Button({ actions.onSendLink(message) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(Res.string.sharing_send_link))
    }
    TextButton({ confirmRevoke = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !isWorking) {
        Text(stringResource(Res.string.sharing_revoke))
    }
    if (confirmRevoke) {
        Confirmation(
            title = stringResource(Res.string.sharing_revoke_title),
            text = stringResource(Res.string.sharing_revoke_description),
            confirm = stringResource(Res.string.sharing_revoke_confirm),
            onConfirm = actions.onRevokeInvitation,
            onDismiss = { confirmRevoke = false },
        )
    }
}

@Composable
private fun Participants(
    participants: List<AquariumParticipant>,
    ownAccountId: String?,
    isOwner: Boolean,
    isWorking: Boolean,
    actions: SharingActions,
) {
    var removing by remember { mutableStateOf<AquariumParticipant?>(null) }
    val unnamed = stringResource(Res.string.sharing_unnamed)
    if (isOwner) CarnetSectionTitle(stringResource(Res.string.sharing_participants))
    Column {
        participants.forEach { participant ->
            val name = participant.displayName ?: unnamed
            val detail = listOfNotNull(
                stringResource(Res.string.sharing_you).takeIf { participant.accountId == ownAccountId },
                stringResource(Res.string.sharing_owner).takeIf { participant.isOwner },
            ).joinToString(" · ")
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.bodyLarge)
                    if (detail.isNotEmpty()) {
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (isOwner && !participant.isOwner) {
                    val description = stringResource(Res.string.sharing_remove_named, name)
                    TextButton(
                        { removing = participant },
                        Modifier.semantics { contentDescription = description },
                        enabled = !isWorking,
                    ) { Text(stringResource(Res.string.sharing_remove)) }
                }
            }
        }
    }
    removing?.let { participant ->
        Confirmation(
            title = stringResource(Res.string.sharing_remove_title, participant.displayName ?: unnamed),
            text = stringResource(Res.string.sharing_remove_description),
            confirm = stringResource(Res.string.sharing_remove),
            onConfirm = { actions.onRemoveMember(participant.accountId) },
            onDismiss = { removing = null },
        )
    }
}

@Composable
private fun LeaveAction(aquariumName: String, isWorking: Boolean, onLeave: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    OutlinedButton({ confirm = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !isWorking) {
        Text(stringResource(Res.string.sharing_leave), color = MaterialTheme.colorScheme.error)
    }
    if (confirm) {
        Confirmation(
            title = stringResource(Res.string.sharing_leave_title, aquariumName),
            text = stringResource(Res.string.sharing_leave_description),
            confirm = stringResource(Res.string.sharing_leave_confirm),
            onConfirm = onLeave,
            onDismiss = { confirm = false },
        )
    }
}

@Composable
private fun Confirmation(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton({
                onDismiss()
                onConfirm()
            }) { Text(confirm) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(Res.string.cancel)) } },
    )
}
