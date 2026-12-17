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
        override suspend fun previewInvitation(session: SyncSession, token: String) = InvitationAnswer(InvitationStatus.INVALID)
        override suspend fun leave(session: SyncSession, aquariumId: String) { left = true }
        override suspend fun removeMember(session: SyncSession, aquariumId: String, accountId: String) = Unit
    }
    private val tokens = object : InvitationTokenStorage {
        override suspend fun ownedToken(aquariumId: String): String? = null
        override suspend fun saveOwnedToken(aquariumId: String, token: String?) = Unit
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
        assertEquals(emptyList(), events)
    }

    @Test
    fun `a build that does not offer sharing makes no link`() {
        val viewModel = viewModel(canInvite = false)
        viewModel.open(salon)
        assertEquals(SharingStep.NO_INVITATION, viewModel.uiState.value.step)
        assertEquals(emptyList(), events)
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
    private val link = SharingUiState(SharingStep.INVITATION, salon, ActiveInvitation(TOKEN, 1_767_225_600_000L))

    private fun sheet(
        state: SharingUiState,
        actions: SharingActions = SharingActions(),
        participants: List<AquariumParticipant> = everyone,
        own: String = "max",
        canInvite: Boolean = true,
        test: ComposeUiTest.() -> Unit,
    ) {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.FRENCH)
        try {
            runComposeUiTest {
                setContent {
                    AquaLogTheme {
                        Box(Modifier.size(412.dp, 915.dp)) { SharingContent(state, participants, own, canInvite, actions) }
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

    @Test
    fun `a build that does not offer sharing lets the owner remove, not invite`() {
        sheet(SharingUiState(SharingStep.NO_INVITATION, salon), canInvite = false) {
            onNodeWithText("Créer un lien").assertDoesNotExist()
            onNodeWithContentDescription("Retirer Léa").assertExists()
        }
    }
}
