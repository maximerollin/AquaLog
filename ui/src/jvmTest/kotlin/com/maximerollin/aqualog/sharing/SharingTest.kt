package com.maximerollin.aqualog.sharing

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.maximerollin.aqualog.shared.ActiveInvitation
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import com.maximerollin.aqualog.shared.ActivityNotificationCategory
import com.maximerollin.aqualog.shared.ActivityNotificationSettings
import com.maximerollin.aqualog.shared.Aquarium
import com.maximerollin.aqualog.shared.AquariumParticipant
import com.maximerollin.aqualog.shared.AquariumRepository
import com.maximerollin.aqualog.shared.AquariumSharingCoordinator
import com.maximerollin.aqualog.shared.AquariumSharingGateway
import com.maximerollin.aqualog.shared.InvitationAnswer
import com.maximerollin.aqualog.shared.InvitationLink
import com.maximerollin.aqualog.shared.InvitationStatus
import com.maximerollin.aqualog.shared.InvitationTokenStorage
import com.maximerollin.aqualog.shared.ProductEvent
import com.maximerollin.aqualog.shared.ProductTelemetry
import com.maximerollin.aqualog.shared.RoomAquariumRepository
import com.maximerollin.aqualog.shared.RecoveryStatus
import com.maximerollin.aqualog.shared.SyncNetworkException
import com.maximerollin.aqualog.shared.SyncRunResult
import com.maximerollin.aqualog.shared.SyncSession
import com.maximerollin.aqualog.shared.SyncSessionProvider
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.createAquaLogDatabase
import com.maximerollin.aqualog.shared.createJvmDatabaseBuilder
import com.maximerollin.aqualog.ui.theme.AquaLogTheme
import java.nio.file.Files
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout

private const val TOKEN = "abcdefghijklmnopqrstuvwxyz_-0123"
private val salon = Aquarium("salon", "Salon", 120.0, VolumeUnit.LITERS, 0L)
private val waitingSalon = salon.copy(isMember = true, awaitingRecovery = true)

class QrCodeTest {
    /** Reads the drawn modules back with a real decoder, with the quiet border the white card gives. */
    @Test
    fun `the code reads back as the exact link`() {
        val link = InvitationLink.of(TOKEN, "fr")
        val modules = qrModules(link)
        val scale = 4
        val border = 4 * scale
        val side = modules.size * scale + 2 * border
        val source = object : LuminanceSource(side, side) {
            private fun luminance(x: Int, y: Int): Byte {
                val (column, row) = (x - border).floorDiv(scale) to (y - border).floorDiv(scale)
                return if (modules.getOrNull(row)?.getOrNull(column) == true) 0 else -1
            }
            override fun getRow(y: Int, row: ByteArray?) = ByteArray(side) { luminance(it, y) }
            override fun getMatrix() = ByteArray(side * side) { luminance(it % side, it / side) }
        }
        assertEquals(link, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SharingViewModelTest {
    private val events = mutableListOf<ProductEvent>()
    private val gateway = object : AquariumSharingGateway {
        var signedIn = true
        var name: String? = "Max"
        var status = InvitationStatus.CREATED
        var offline = false
        var left = false
        override suspend fun displayName(session: SyncSession) = name
        override suspend fun suggestedName(session: SyncSession) = "Maxime"
        override suspend fun saveDisplayName(session: SyncSession, name: String) { this.name = name }
        override suspend fun createInvitation(session: SyncSession, aquariumId: String): InvitationAnswer {
            if (offline) throw SyncNetworkException()
            if (name == null) return InvitationAnswer(InvitationStatus.NAME_REQUIRED)
            return if (status == InvitationStatus.CREATED) {
                InvitationAnswer(status, token = TOKEN, expiresAtEpochMillis = 5L)
            } else {
                InvitationAnswer(status)
            }
        }
        override suspend fun revokeInvitation(session: SyncSession, aquariumId: String) = Unit
        var invitation = InvitationAnswer(InvitationStatus.READY, aquariumId = "salon", aquariumName = "Salon", ownerName = "Max")
        override suspend fun previewInvitation(session: SyncSession, token: String) = invitation
        override suspend fun acceptInvitation(session: SyncSession, token: String): InvitationAnswer = when {
            offline -> throw SyncNetworkException()
            name == null -> invitation.copy(status = InvitationStatus.NAME_REQUIRED)
            invitation.status == InvitationStatus.READY -> invitation.copy(status = InvitationStatus.JOINED)
            else -> invitation
        }
        override suspend fun leave(session: SyncSession, aquariumId: String) { left = true }
        override suspend fun removeMember(session: SyncSession, aquariumId: String, accountId: String) = Unit
        var recovery = RecoveryStatus.RECOVERED
        override suspend fun recoverAquarium(session: SyncSession, aquariumId: String): RecoveryStatus {
            if (offline) throw SyncNetworkException()
            return recovery
        }
        var notifications = ActivityNotificationSettings(tasks = true, mutedTaskIds = setOf("gone"))
        val savedNotifications = mutableListOf<ActivityNotificationSettings>()
        override suspend fun activityNotifications(session: SyncSession, aquariumId: String): ActivityNotificationSettings {
            if (offline) throw SyncNetworkException()
            return notifications
        }
        override suspend fun saveActivityNotifications(session: SyncSession, aquariumId: String, settings: ActivityNotificationSettings) {
            if (offline) throw SyncNetworkException()
            savedNotifications += settings
            notifications = settings
        }
    }
    private val tokens = object : InvitationTokenStorage {
        override suspend fun ownedToken(aquariumId: String): String? = null
        override suspend fun saveOwnedToken(aquariumId: String, token: String?) = Unit
        var pending: String? = null
        override suspend fun pendingToken() = pending
        override suspend fun savePendingToken(token: String?) { pending = token }
    }
    private val database = createAquaLogDatabase(
        createJvmDatabaseBuilder(Files.createTempDirectory("aqualog-sharing-ui").resolve("a.db").toString()),
    )
    private val repository: AquariumRepository = RoomAquariumRepository(database, { "id" }, { 1L })

    private fun viewModel(canInvite: Boolean = true) = SharingViewModel(
        AquariumSharingCoordinator(
            gateway,
            object : SyncSessionProvider {
                override suspend fun currentSession() = if (gateway.signedIn) SyncSession("max", "access") else null
            },
            tokens,
            repository,
        ) { SyncRunResult.Synchronized(0) },
        canInvite,
        object : ProductTelemetry {
            override fun record(event: ProductEvent) { events += event }
        },
    )

    @BeforeTest
    fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun reset() {
        Dispatchers.resetMain()
        database.close()
    }

    @Test
    fun `an owner with a name sees their link at once`() {
        val viewModel = viewModel()
        viewModel.open(salon)
        assertEquals(SharingStep.INVITATION, viewModel.uiState.value.step)
        assertEquals(ActiveInvitation(TOKEN, 5L), viewModel.uiState.value.invitation)
        assertEquals(listOf<ProductEvent>(ProductEvent.InvitationShown), events)

        viewModel.revokeInvitation()
        assertEquals(SharingStep.NO_INVITATION, viewModel.uiState.value.step)
        assertNull(viewModel.uiState.value.invitation)
        viewModel.createInvitation()
        viewModel.removeMember("lea")
        assertEquals(SharingStep.NO_INVITATION, viewModel.uiState.value.step)
        assertEquals(listOf(ProductEvent.InvitationShown, ProductEvent.InvitationShown, ProductEvent.MemberRemoved), events)
    }

    @Test
    fun `the first share asks for a name, proposes Google's, then shows the link`() {
        gateway.name = null
        val viewModel = viewModel()
        viewModel.open(salon)
        assertEquals(SharingStep.NAME, viewModel.uiState.value.step)
        assertEquals("Maxime", viewModel.uiState.value.nameInput)
        viewModel.updateName("   ")
        viewModel.saveName()
        assertNull(gateway.name)
        viewModel.updateName("Max")
        viewModel.saveName()
        assertEquals("Max", gateway.name)
        assertEquals(SharingStep.INVITATION, viewModel.uiState.value.step)
    }

    @Test
    fun `without an account the sheet waits for one, then goes on`() {
        gateway.signedIn = false
        val viewModel = viewModel()
        viewModel.open(salon)
        assertEquals(SharingStep.ACCOUNT, viewModel.uiState.value.step)
        gateway.signedIn = true
        viewModel.retry()
        assertEquals(SharingStep.INVITATION, viewModel.uiState.value.step)
    }

    @Test
    fun `offline says so and can be tried again`() {
        gateway.offline = true
        val viewModel = viewModel()
        viewModel.open(salon)
        assertEquals(SharingError.OFFLINE, viewModel.uiState.value.error)
        gateway.offline = false
        viewModel.retry()
        assertEquals(SharingStep.INVITATION, viewModel.uiState.value.step)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `the activity notifications load, save each change and say what was muted`() {
        val viewModel = viewModel()
        viewModel.openNotifications(salon)
        assertEquals(SharingStep.NOTIFICATIONS, viewModel.uiState.value.step)
        assertEquals(gateway.notifications, viewModel.uiState.value.notifications)

        viewModel.setSessionNotifications(false)
        viewModel.setTaskNotifications("water-change", false)
        viewModel.setTaskNotifications("water-change", true)

        assertEquals(
            listOf(
                ActivityNotificationSettings(sessions = false, mutedTaskIds = setOf("gone")),
                // A Tâche muted earlier and no longer pending here stays muted.
                ActivityNotificationSettings(sessions = false, mutedTaskIds = setOf("gone", "water-change")),
                ActivityNotificationSettings(sessions = false, mutedTaskIds = setOf("gone")),
            ),
            gateway.savedNotifications,
        )
        assertEquals(
            listOf<ProductEvent>(
                ProductEvent.ActivityNotificationsMuted(ActivityNotificationCategory.SESSIONS),
                ProductEvent.ActivityNotificationsMuted(ActivityNotificationCategory.TASK),
            ),
            events,
        )
    }

    @Test
    fun `an activity setting the server did not take goes back as it was`() {
        val viewModel = viewModel()
        viewModel.openNotifications(salon)
        gateway.offline = true

        viewModel.setInhabitantNotifications(false)

        assertEquals(true, viewModel.uiState.value.notifications?.inhabitants)
        assertEquals(SharingError.OFFLINE, viewModel.uiState.value.error)
        assertEquals(SharingStep.NOTIFICATIONS, viewModel.uiState.value.step)
        assertEquals(emptyList(), events)
    }

    @Test
    fun `activity notifications opened offline can be tried again`() {
        gateway.offline = true
        val viewModel = viewModel()
        viewModel.openNotifications(salon)
        assertEquals(SharingStep.LOADING, viewModel.uiState.value.step)
        assertEquals(SharingError.OFFLINE, viewModel.uiState.value.error)

        gateway.offline = false
        viewModel.retry()

        assertEquals(SharingStep.NOTIFICATIONS, viewModel.uiState.value.step)
    }

    @Test
    fun `a full Aquarium says so`() {
        gateway.status = InvitationStatus.FULL
        val viewModel = viewModel()
        viewModel.open(salon)
        assertEquals(SharingStep.FULL, viewModel.uiState.value.step)
        assertEquals(emptyList(), events)
    }

    @Test
    fun `a Member only sees who is there and can leave`() {
        val viewModel = viewModel()
        viewModel.open(salon.copy(isMember = true))
        assertEquals(SharingStep.MEMBER, viewModel.uiState.value.step)
        viewModel.leave()
        // Forgetting the local copy goes through the database, on its own threads.
        runBlocking { withTimeout(5_000) { viewModel.uiState.first { it.step == SharingStep.CLOSED } } }
        assertEquals(true, gateway.left)
        assertEquals(listOf<ProductEvent>(ProductEvent.MemberLeft), events)
    }

    private val waiting = salon.copy(isMember = true, awaitingRecovery = true)

    @Test
    fun `recovery is offered once per start, never over another sheet`() {
        val viewModel = viewModel()
        viewModel.openInvitation(link)
        viewModel.offerRecovery(waiting)
        assertEquals(SharingStep.JOIN, viewModel.uiState.value.step)
        viewModel.close()

        viewModel.offerRecovery(waiting)
        assertEquals(SharingStep.RECOVERY, viewModel.uiState.value.step)
        viewModel.close()
        viewModel.offerRecovery(waiting)
        assertEquals(SharingStep.CLOSED, viewModel.uiState.value.step)
        // Asked for from More, it is there again.
        viewModel.open(waiting)
        assertEquals(SharingStep.RECOVERY, viewModel.uiState.value.step)
        viewModel.offerRecovery(salon.copy(isMember = true))
        assertEquals(SharingStep.RECOVERY, viewModel.uiState.value.step)
    }

    @Test
    fun `the first Member to recover becomes the owner, a later one is told`() {
        val viewModel = viewModel()
        viewModel.offerRecovery(waiting)
        viewModel.recover()
        assertEquals(SharingStep.RECOVERED, viewModel.uiState.value.step)
        assertEquals(listOf<ProductEvent>(ProductEvent.AquariumRecovered), events)

        gateway.recovery = RecoveryStatus.TAKEN
        viewModel.open(waiting)
        viewModel.recover()
        assertEquals(SharingStep.RECOVERY_TAKEN, viewModel.uiState.value.step)

        gateway.offline = true
        viewModel.open(waiting)
        viewModel.recover()
        assertEquals(SharingStep.RECOVERY, viewModel.uiState.value.step)
        assertEquals(SharingError.OFFLINE, viewModel.uiState.value.error)
        assertEquals(listOf<ProductEvent>(ProductEvent.AquariumRecovered), events)
    }

    @Test
    fun `declining to recover is leaving`() {
        val viewModel = viewModel()
        viewModel.offerRecovery(waiting)
        viewModel.leave()
        runBlocking { withTimeout(5_000) { viewModel.uiState.first { it.step == SharingStep.CLOSED } } }
        assertEquals(true, gateway.left)
        assertEquals(listOf<ProductEvent>(ProductEvent.MemberLeft), events)
    }

    @Test
    fun `a build that does not offer sharing makes no link`() {
        val viewModel = viewModel(canInvite = false)
        viewModel.open(salon)
        assertEquals(SharingStep.NO_INVITATION, viewModel.uiState.value.step)
        assertEquals(emptyList(), events)
    }

    private val link = InvitationLink.of(TOKEN, "fr")

    @Test
    fun `opening an invitation asks before joining`() {
        val viewModel = viewModel()
        viewModel.openInvitation(link)
        val state = viewModel.uiState.value
        assertEquals(SharingStep.JOIN, state.step)
        assertEquals(listOf("salon", "Salon", "Max"), listOf(state.joinAquariumId, state.joinAquariumName, state.joinOwnerName))
        assertEquals(emptyList(), events)

        viewModel.acceptInvitation()
        assertEquals(SharingStep.JOINED, viewModel.uiState.value.step)
        assertEquals(listOf<ProductEvent>(ProductEvent.InvitationAccepted), events)
        assertNull(tokens.pending)
    }

    @Test
    fun `joining asks for a missing name, then joins without asking again`() {
        gateway.name = null
        val viewModel = viewModel()
        viewModel.openInvitation(link)
        viewModel.acceptInvitation()
        assertEquals(SharingStep.NAME, viewModel.uiState.value.step)
        viewModel.saveName()
        assertEquals("Maxime", gateway.name)
        assertEquals(SharingStep.JOINED, viewModel.uiState.value.step)
        assertEquals("Salon", viewModel.uiState.value.joinAquariumName)
    }

    @Test
    fun `an invitation opened without an account comes back after the app was closed for the e-mail`() {
        gateway.signedIn = false
        viewModel().openInvitation(link)
        assertEquals(TOKEN, tokens.pending)

        // Another process: only what was stored is left.
        val restarted = viewModel()
        assertEquals(SharingStep.ACCOUNT, restarted.uiState.value.step)
        assertEquals(true, restarted.uiState.value.isJoining)
        gateway.signedIn = true
        restarted.retry()
        assertEquals(SharingStep.JOIN, restarted.uiState.value.step)
    }

    @Test
    fun `saying no forgets the invitation`() {
        val viewModel = viewModel()
        viewModel.openInvitation(link)
        viewModel.close()
        assertNull(tokens.pending)
        assertEquals(SharingStep.CLOSED, viewModel().uiState.value.step)
    }

    @Test
    fun `at the Free limit joining waits for Pro`() {
        gateway.invitation = gateway.invitation.copy(status = InvitationStatus.AQUARIUM_LIMIT)
        val viewModel = viewModel()
        viewModel.openInvitation(link)
        assertEquals(SharingStep.JOIN_LIMIT, viewModel.uiState.value.step)
        assertEquals(TOKEN, tokens.pending)
        gateway.invitation = gateway.invitation.copy(status = InvitationStatus.READY)
        viewModel.retry()
        assertEquals(SharingStep.JOIN, viewModel.uiState.value.step)
    }

    @Test
    fun `each dead end is explained`() {
        val viewModel = viewModel()
        mapOf(
            InvitationStatus.EXPIRED to JoinRefusal.EXPIRED, InvitationStatus.INVALID to JoinRefusal.INVALID,
            InvitationStatus.FULL to JoinRefusal.FULL, InvitationStatus.OWNER to JoinRefusal.OWN_AQUARIUM,
            InvitationStatus.ALREADY_MEMBER to JoinRefusal.ALREADY_MEMBER,
        ).forEach { (status, refusal) ->
            gateway.invitation = gateway.invitation.copy(status = status)
            viewModel.openInvitation(link)
            assertEquals(SharingStep.JOIN_REFUSED to refusal, viewModel.uiState.value.let { it.step to it.refusal })
        }
        viewModel.openInvitation("https://aquagenda-website.vercel.app/join/#cut")
        assertEquals(JoinRefusal.INVALID, viewModel.uiState.value.refusal)
        viewModel.openInvitation("https://example.com/menu")
        assertEquals(JoinRefusal.NOT_AN_INVITATION, viewModel.uiState.value.refusal)
    }

    @Test
    fun `offline while joining keeps the invitation and says so`() {
        val viewModel = viewModel()
        viewModel.openInvitation(link)
        gateway.offline = true
        viewModel.acceptInvitation()
        assertEquals(SharingStep.JOIN to SharingError.OFFLINE, viewModel.uiState.value.let { it.step to it.error })
        gateway.offline = false
        viewModel.acceptInvitation()
        assertEquals(SharingStep.JOINED, viewModel.uiState.value.step)
    }

    @Test
    fun `the name alone is edited from More`() {
        val viewModel = viewModel()
        viewModel.editName()
        assertEquals("Max", viewModel.uiState.value.nameInput)
        viewModel.updateName("Maxou")
        viewModel.saveName()
        assertEquals("Maxou", gateway.name)
        assertEquals(SharingStep.CLOSED, viewModel.uiState.value.step)
    }
}

@OptIn(ExperimentalTestApi::class)
class SharingSheetSemanticsTest {
    private val everyone = listOf(
        AquariumParticipant("salon", "max", isOwner = true, "Max"),
        AquariumParticipant("salon", "lea", isOwner = false, "Léa"),
        AquariumParticipant("salon", "unnamed", isOwner = false, null),
    )
    private val link = SharingUiState(SharingStep.INVITATION, salon, invitation = ActiveInvitation(TOKEN, 1_767_225_600_000L))

    private fun sheet(
        state: SharingUiState,
        actions: SharingActions = SharingActions(),
        participants: List<AquariumParticipant> = everyone,
        own: String = "max",
        canInvite: Boolean = true,
        tasks: List<NotifiableTask> = emptyList(),
        test: ComposeUiTest.() -> Unit,
    ) {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.FRENCH)
        try {
            runComposeUiTest {
                setContent {
                    AquaLogTheme {
                        Box(Modifier.size(412.dp, 915.dp)) { SharingContent(state, participants, own, canInvite, actions, tasks) }
                    }
                }
                test()
            }
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `the code is an image with a description, and the link is sent as text`() {
        val sent = mutableListOf<String>()
        sheet(link, SharingActions(onSendLink = sent::add)) {
            onNodeWithContentDescription("QR code pour rejoindre « Salon »")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))
            onNodeWithText("Envoyer le lien").performScrollTo().performClick()
        }
        assertEquals(1, sent.size)
        assertEquals(true, sent.single().endsWith("https://aquagenda-website.vercel.app/join/#$TOKEN"), sent.single())
    }

    @Test
    fun `turning the link off and removing someone ask first`() {
        val done = mutableListOf<String>()
        sheet(link, SharingActions(onRevokeInvitation = { done += "revoked" }, onRemoveMember = { done += it })) {
            onNodeWithText("Désactiver ce lien").performScrollTo().performClick()
            assertEquals(emptyList<String>(), done)
            onNodeWithText("Annuler").performClick()
            onNodeWithText("Désactiver ce lien").performScrollTo().performClick()
            onNodeWithText("Désactiver").performClick()
            assertEquals(listOf("revoked"), done)

            onNodeWithContentDescription("Retirer Léa").performScrollTo().performClick()
            onNodeWithText("Retirer Léa ?").assertExists()
            // The dialog's button, last: the two rows behind it have their own.
            onAllNodesWithText("Retirer").let { it[it.fetchSemanticsNodes().lastIndex] }.performClick()
            assertEquals(listOf("revoked", "lea"), done)
            onNodeWithContentDescription("Retirer Max").assertDoesNotExist()
        }
    }

    @Test
    fun `each kind of activity is a switch, and each Tâche one while Tâches notify`() {
        val changes = mutableListOf<String>()
        val actions = SharingActions(
            onSessionNotifications = { changes += "sessions $it" },
            onTaskNotifications = { changes += "tasks $it" },
            onOneTaskNotifications = { id, on -> changes += "$id $on" },
        )
        val tasks = listOf(NotifiableTask("filter", "Nettoyer le filtre"), NotifiableTask("water", "Changement d’eau"))
        val settings = ActivityNotificationSettings(mutedTaskIds = setOf("water"))
        sheet(SharingUiState(SharingStep.NOTIFICATIONS, salon, isNotifications = true, notifications = settings), actions, tasks = tasks) {
            onNodeWithText("Notifications pour Salon").assertExists()
            onNodeWithText("Sessions enregistrées").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
                .assertIsOn().performClick()
            onNodeWithText("Nettoyer le filtre").performScrollTo().assertIsOn()
            onNodeWithText("Changement d’eau").performScrollTo().assertIsOff().performClick()
            onNodeWithText("Tâches terminées").performClick()
        }
        assertEquals(listOf("sessions false", "water true", "tasks false"), changes)

        sheet(
            SharingUiState(SharingStep.NOTIFICATIONS, salon, isNotifications = true, notifications = settings.copy(tasks = false)),
            tasks = tasks,
        ) {
            onNodeWithText("Tâche par tâche").assertDoesNotExist()
            onNodeWithText("Nettoyer le filtre").assertDoesNotExist()
        }
    }

    @Test
    fun `a Member sees everyone, removes nobody and leaves after confirming`() {
        var left = 0
        sheet(
            SharingUiState(SharingStep.MEMBER, salon.copy(isMember = true)), SharingActions(onLeave = { left++ }), own = "lea",
        ) {
            onNodeWithText("Propriétaire").assertExists()
            onNodeWithText("Vous").assertExists()
            onNodeWithText("Participant").assertExists()
            onNodeWithText("Retirer").assertDoesNotExist()
            onNodeWithText("Quitter cet aquarium").performScrollTo().performClick()
            assertEquals(0, left)
            onNodeWithText("Quitter").performClick()
            assertEquals(1, left)
        }
    }

    @Test
    fun `a waiting Aquarium can be recovered, put off or left`() {
        var recovered = 0
        var left = 0
        var dismissed = 0
        sheet(
            SharingUiState(SharingStep.RECOVERY, waitingSalon),
            SharingActions(onRecover = { recovered++ }, onLeave = { left++ }, onDismiss = { dismissed++ }),
            participants = everyone.filterNot { it.isOwner },
            own = "lea",
        ) {
            onNodeWithText("« Salon » n’a plus de propriétaire").assertExists()
            onNodeWithText("Propriétaire").assertDoesNotExist()
            onNodeWithText("Récupérer l’aquarium").performClick()
            onNodeWithText("Pas maintenant").performClick()
            onNodeWithText("Quitter cet aquarium").performScrollTo().performClick()
            onNodeWithText("Quitter").performClick()
        }
        assertEquals(listOf(1, 1, 1), listOf(recovered, dismissed, left))
        sheet(SharingUiState(SharingStep.RECOVERED, waitingSalon), own = "lea") {
            onNodeWithText("Vous êtes maintenant propriétaire de « Salon ». Vous pouvez inviter et retirer des participants.").assertExists()
        }
    }

    @Test
    fun `the name cannot be blank`() {
        val typed = mutableListOf<String>()
        sheet(SharingUiState(SharingStep.NAME, salon), SharingActions(onNameChange = typed::add)) {
            onNodeWithText("Continuer").assertIsNotEnabled()
            onNode(hasSetTextAction()).performTextReplacement("Max")
        }
        assertEquals(listOf("Max"), typed)
        sheet(SharingUiState(SharingStep.NAME, salon, nameInput = "Max")) { onNodeWithText("Continuer").assertIsEnabled() }
    }

    @Test
    fun `an error offers to try again and is announced`() {
        var retried = 0
        sheet(SharingUiState(SharingStep.LOADING, salon, error = SharingError.OFFLINE), SharingActions(onRetry = { retried++ })) {
            onNodeWithText("Pas de connexion. Le partage a besoin d’internet.")
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
            onNodeWithText("Réessayer").performClick()
        }
        assertEquals(1, retried)
    }

    private val joining = SharingUiState(
        SharingStep.JOIN, isJoining = true, joinAquariumId = "salon", joinAquariumName = "Salon", joinOwnerName = "Max",
    )

    @Test
    fun `an invitation says who invites and where, and can be declined`() {
        val done = mutableListOf<String>()
        val actions = SharingActions(
            onAcceptInvitation = { done += "join" }, onDismiss = { done += "no" }, onOpenPaywall = { done += "pro" },
            onOpenAquarium = { done += it },
        )
        sheet(joining, actions, participants = emptyList()) {
            onNodeWithText("Max vous invite à suivre l’aquarium «\u00a0Salon\u00a0».").assertExists()
            onNodeWithText("Rejoindre").performClick()
            onNodeWithText("Pas maintenant").performClick()
        }
        sheet(joining.copy(step = SharingStep.JOIN_LIMIT), actions, participants = emptyList()) {
            onNodeWithText("Découvrir Pro").performClick()
        }
        sheet(joining.copy(step = SharingStep.JOINED), actions, participants = emptyList()) {
            onNodeWithText("Voir l’aquarium").performClick()
        }
        assertEquals(listOf("join", "no", "pro", "salon"), done)
    }

    @Test
    fun `every refusal has its own words and a way out`() {
        val texts = JoinRefusal.entries.map { refusal ->
            var text = ""
            sheet(joining.copy(step = SharingStep.JOIN_REFUSED, refusal = refusal), participants = emptyList()) {
                onNodeWithText(if (refusal == JoinRefusal.ALREADY_MEMBER) "Voir l’aquarium" else "Fermer").assertIsEnabled()
                text = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
                    .joinToString { node -> node.config[SemanticsProperties.Text].joinToString { it.text } }
            }
            text
        }
        assertEquals(texts.size, texts.toSet().size, texts.toString())
    }

    @Test
    fun `a build that does not offer sharing lets the owner remove, not invite`() {
        sheet(SharingUiState(SharingStep.NO_INVITATION, salon), canInvite = false) {
            onNodeWithText("Créer un lien").assertDoesNotExist()
            onNodeWithContentDescription("Retirer Léa").assertExists()
        }
    }
}
