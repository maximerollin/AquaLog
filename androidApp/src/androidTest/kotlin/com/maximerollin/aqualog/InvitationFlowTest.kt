package com.maximerollin.aqualog

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.maximerollin.aqualog.shared.InvitationStatus
import com.maximerollin.aqualog.shared.ActivityNotificationSettings
import com.maximerollin.aqualog.shared.AquariumSharingCoordinator
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.InvitationLink
import com.maximerollin.aqualog.shared.OnboardingPresets
import com.maximerollin.aqualog.shared.RapidSessionInput
import com.maximerollin.aqualog.shared.RoomAquariumRepository
import com.maximerollin.aqualog.shared.SharingResult
import com.maximerollin.aqualog.shared.SyncCoordinator
import com.maximerollin.aqualog.shared.SyncRunResult
import com.maximerollin.aqualog.shared.SyncSession
import com.maximerollin.aqualog.shared.SyncSessionProvider
import com.maximerollin.aqualog.shared.TaskDate
import com.maximerollin.aqualog.shared.TaskInput
import com.maximerollin.aqualog.shared.TaskRecurrence
import com.maximerollin.aqualog.shared.TaskResolution
import com.maximerollin.aqualog.shared.TaskResolutionInput
import com.maximerollin.aqualog.shared.TimelineFilter
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.createAndroidDatabaseBuilder
import com.maximerollin.aqualog.shared.createAquaLogDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class InvitationFlowTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** One phone: its own database and account, on the local server. */
    private inner class Phone(configuration: SupabaseConfiguration, name: String) {
        private val suffix = UUID.randomUUID().toString()
        val session = signUp(configuration, "invitation-$name-$suffix@example.com", "Aq!$suffix")
        val database = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "invitation-$name-$suffix.db"))
        val repository = RoomAquariumRepository(database, { UUID.randomUUID().toString() }, System::currentTimeMillis)
        var signedIn = true
        val sessions = object : SyncSessionProvider {
            override suspend fun currentSession(): SyncSession? = session.takeIf { signedIn }
        }
        val sync = SyncCoordinator(repository, SupabaseSyncBackend(configuration), sessions)
        val tokens = AndroidSecureTokenStorage(context)
        val sharing = AquariumSharingCoordinator(
            SupabaseSharingGateway(configuration), sessions, tokens, repository, sync::runOnce,
        )
    }

    /** The whole way with two accounts and the real server: link, confirmation, name, download, then removal. */
    @Test
    fun anInvitationLink_joinsTheOwnersAquarium_andRemovalTakesItBack() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val owner = Phone(configuration, "owner")
        val member = Phone(configuration, "member")
        val application = context.applicationContext as TestAquaLogApplication
        val (aquariumId, link) = runBlocking {
            val setup = owner.repository.createConfiguredAquarium(
                "Salon", 120.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
            owner.repository.saveRapidSession(
                RapidSessionInput(
                    setup.aquarium.id, System.currentTimeMillis(), UUID.randomUUID().toString(),
                    mapOf(setup.parameters.first { it.isActive }.id to "24.5"),
                ),
            )
            assertTrue(owner.sharing.saveDisplayName("Max") is SharingResult.Success)
            val answer = (owner.sharing.openInvitation(setup.aquarium.id) as SharingResult.Success).value
            setup.aquarium.id to InvitationLink.of(requireNotNull(answer.token) { answer.status }, "en")
        }
        application.installRepository(member.repository, member.database)
        application.qualificationSharingCoordinator = member.sharing

        // Opened while the app is closed, as the phone's camera does.
        opened(view(link)) {
            waitFor("Max invites you to look after the Aquarium “Salon”.")
            runBlocking { assertTrue(member.repository.observeAquariums().first().isEmpty()) }
            composeRule.onNodeWithText("Join").performClick()
            waitFor("The people you share an Aquarium with see this name.")
            composeRule.onNode(hasSetTextAction()).performTextReplacement("Léa")
            composeRule.onNodeWithText("Continue").performClick()
            waitFor("You now take part in the Aquarium “Salon”.")
            composeRule.onNodeWithText("See the Aquarium").performClick()
            waitFor("measured today", substring = true)
            runBlocking {
                assertEquals(1, member.repository.observeTimeline(TimelineFilter(aquariumId = aquariumId)).first().size)
                assertTrue(requireNotNull(member.repository.loadSetup(aquariumId)).aquarium.isMember)
                assertEquals(
                    listOf("Max" to true, "Léa" to false),
                    member.repository.observeParticipants().first().getValue(aquariumId).map { it.displayName to it.isOwner },
                )
                assertNull(member.tokens.pendingToken())

                // The Member records offline while the owner removes them: the next sync ends clean.
                val parameter = requireNotNull(member.repository.loadSetup(aquariumId)).parameters.first { it.isActive }
                member.repository.saveRapidSession(
                    RapidSessionInput(aquariumId, System.currentTimeMillis(), UUID.randomUUID().toString(), mapOf(parameter.id to "25")),
                )
                assertTrue(owner.sharing.removeMember(aquariumId, member.session.accountId) is SharingResult.Success)
                val result = member.sync.runOnce()
                assertTrue(result.toString(), result is SyncRunResult.Synchronized)
                assertNull(member.repository.loadSetup(aquariumId))
                assertTrue(member.repository.pendingSyncBatch().operations.isEmpty())
            }
        }
        owner.database.close()
    }

    /** Each participant chooses what the others' activity tells them, and registers their phone for it (#102). */
    @Test
    fun eachParticipant_keepsTheirOwnActivityNotifications_onTheServer() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val owner = Phone(configuration, "owner")
        val member = Phone(configuration, "member")
        val stranger = Phone(configuration, "stranger")
        runBlocking {
            val setup = owner.repository.createConfiguredAquarium(
                "Salon", 120.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
            val aquariumId = setup.aquarium.id
            assertTrue(owner.sharing.saveDisplayName("Max") is SharingResult.Success)
            val token = requireNotNull((owner.sharing.openInvitation(aquariumId) as SharingResult.Success).value.token)
            assertTrue(member.sharing.saveDisplayName("Léa") is SharingResult.Success)
            assertEquals(InvitationStatus.JOINED, (member.sharing.acceptInvitation(token) as SharingResult.Success).value.status)

            // Never changed: everything on.
            assertEquals(SharingResult.Success(ActivityNotificationSettings()), member.sharing.activityNotifications(aquariumId))
            val muted = ActivityNotificationSettings(
                sessions = false,
                mutedTaskIds = setOf(UUID.randomUUID().toString(), UUID.randomUUID().toString()),
            )
            assertEquals(SharingResult.Success(Unit), member.sharing.saveActivityNotifications(aquariumId, muted))
            assertEquals(SharingResult.Success(muted), member.sharing.activityNotifications(aquariumId))
            assertEquals(SharingResult.Success(ActivityNotificationSettings()), owner.sharing.activityNotifications(aquariumId))
            // Only a participant has settings for an Aquarium.
            assertEquals(SharingResult.Failed, stranger.sharing.saveActivityNotifications(aquariumId, muted))

            val push = SupabasePushTokenGateway(configuration)
            push.register(member.session, "fcm-token-$aquariumId")
            push.register(owner.session, "fcm-token-$aquariumId")
            push.unregister(owner.session, "fcm-token-$aquariumId")
        }
        listOf(owner, member, stranger).forEach { it.database.close() }
    }

    /** What the Member records and does reaches the owner's Chronologie under the Member's name (#101). */
    @Test
    fun aMembersSessionAndTask_showWhoDidThem_inTheOwnersChronology() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val owner = Phone(configuration, "author-owner")
        val member = Phone(configuration, "author-member")
        val application = context.applicationContext as TestAquaLogApplication
        runBlocking {
            val setup = owner.repository.createConfiguredAquarium(
                "Salon", 120.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
            val aquariumId = setup.aquarium.id
            val parameter = setup.parameters.first { it.isActive }
            owner.repository.saveRapidSession(
                RapidSessionInput(aquariumId, System.currentTimeMillis() - 60_000, UUID.randomUUID().toString(), mapOf(parameter.id to "24.5")),
            )
            val today = java.time.LocalDate.now()
            owner.repository.createTask(
                TaskInput(
                    aquariumId, "Clean the filter", TaskRecurrence.WEEKLY, TaskDate(today.year, today.monthValue, today.dayOfMonth),
                    null, java.time.ZoneId.systemDefault().id,
                ),
            )
            assertTrue(owner.sharing.saveDisplayName("Max") is SharingResult.Success)
            assertTrue(member.sharing.saveDisplayName("Léa") is SharingResult.Success)
            val token = requireNotNull((owner.sharing.openInvitation(aquariumId) as SharingResult.Success).value.token)
            assertTrue(member.sharing.acceptInvitation(token) is SharingResult.Success)

            member.repository.saveRapidSession(
                RapidSessionInput(aquariumId, System.currentTimeMillis(), UUID.randomUUID().toString(), mapOf(parameter.id to "25.5")),
            )
            val occurrence = member.repository.observePendingTaskOccurrences().first().single()
            member.repository.resolveTaskOccurrence(
                TaskResolutionInput(occurrence.id, TaskResolution.COMPLETED, System.currentTimeMillis()),
            )
            assertTrue(member.sync.runOnce() is SyncRunResult.Synchronized)
            assertTrue(owner.sync.runOnce() is SyncRunResult.Synchronized)
            assertEquals(member.session.accountId, owner.repository.observeResolvedTaskOccurrences().first().single().resolvedBy)
            // Signed in as the owner, as account activation leaves it.
            owner.repository.beginAccountMigration(owner.session.accountId, null)
            owner.repository.completeAccountMigration(owner.session.accountId)
        }
        application.installRepository(owner.repository, owner.database)
        application.qualificationSharingCoordinator = owner.sharing

        opened(Intent(context, MainActivity::class.java)) {
            waitFor("measured today", substring = true)
            composeRule.onNode(hasLabel("History")).performClick()
            waitFor("Léa · ", substring = true)
            waitFor("You · ", substring = true)
            waitFor("Completed · Léa · ", substring = true)
        }
        member.database.close()
    }

    /** The owner erases their account: the Member is offered the Aquarium at the next start, and owns it once recovered. */
    @Test
    fun anOwnerWhoDeletesTheirAccount_leavesTheAquariumToItsMember() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val owner = Phone(configuration, "leaving-owner")
        val member = Phone(configuration, "heir")
        val application = context.applicationContext as TestAquaLogApplication
        val aquariumId = runBlocking {
            val setup = owner.repository.createConfiguredAquarium(
                "Salon", 120.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
            owner.repository.saveRapidSession(
                RapidSessionInput(
                    setup.aquarium.id, System.currentTimeMillis(), UUID.randomUUID().toString(),
                    mapOf(setup.parameters.first { it.isActive }.id to "24.5"),
                ),
            )
            assertTrue(owner.sharing.saveDisplayName("Max") is SharingResult.Success)
            assertTrue(member.sharing.saveDisplayName("Léa") is SharingResult.Success)
            val token = requireNotNull((owner.sharing.openInvitation(setup.aquarium.id) as SharingResult.Success).value.token)
            assertTrue(member.sharing.acceptInvitation(token) is SharingResult.Success)
            // What the app's account deletion asks the server first.
            SupabaseRest(configuration).request(
                "/rest/v1/rpc/delete_account_data", "POST", owner.session.accessToken,
                """{"p_operation_key":"${UUID.randomUUID()}"}""",
            )
            val result = member.sync.runOnce()
            assertTrue(result.toString(), result is SyncRunResult.Synchronized)
            val waiting = requireNotNull(member.repository.loadSetup(setup.aquarium.id)).aquarium
            assertTrue(waiting.awaitingRecovery && waiting.isMember && !waiting.proCovered)
            setup.aquarium.id
        }
        application.installRepository(member.repository, member.database)
        application.qualificationSharingCoordinator = member.sharing

        opened(Intent(context, MainActivity::class.java)) {
            waitFor("“Salon” has no owner")
            composeRule.onNodeWithText("Recover this Aquarium").performClick()
            waitFor("You now own “Salon”. You can invite and remove participants.")
            runBlocking {
                val recovered = requireNotNull(member.repository.loadSetup(aquariumId)).aquarium
                assertTrue(!recovered.isMember && !recovered.awaitingRecovery)
                assertEquals(1, member.repository.observeTimeline(TimelineFilter(aquariumId = aquariumId)).first().size)
                assertEquals(
                    listOf(member.session.accountId to true),
                    member.repository.observeParticipants().first().getValue(aquariumId).map { it.accountId to it.isOwner },
                )
            }
        }
        owner.database.close()
    }

    @Test
    fun anInvitationWithoutAnAccount_asksForOne_andIsStillThereAfterARestart() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val phone = Phone(configuration, "signed-out").apply { signedIn = false }
        val application = context.applicationContext as TestAquaLogApplication
        application.installRepository(phone.repository, phone.database)
        application.qualificationSharingCoordinator = phone.sharing
        val token = "abcdefghijklmnopqrstuvwxyz_-0123"

        opened(view(InvitationLink.of(token, "fr"))) {
            waitFor("An invitation to look after an Aquarium is waiting. Sign in or create a free account to open it.")
            assertEquals(token, runBlocking { phone.tokens.pendingToken() })
        }
        // Closed for the sign-in e-mail, then started from the launcher: the link is not given again.
        opened(Intent(context, MainActivity::class.java)) {
            waitFor("Sign in or create an account")
            phone.signedIn = true
            composeRule.onNodeWithText("Sign in or create an account").assertIsDisplayed()
        }
        // Signed in since: the server is asked, and does not know this link.
        opened(Intent(context, MainActivity::class.java)) {
            waitFor("This invitation no longer works, or its link is incomplete. Ask whoever sent it for a new one.")
            composeRule.onNodeWithText("Close").performClick()
            assertNull(runBlocking { phone.tokens.pendingToken() })
        }
    }

    @Test
    fun onlyInvitationPagesOpenTheApp() {
        fun opens(url: String) = context.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE), 0)
            .any { it.activityInfo.packageName == context.packageName }
        listOf("join/", "en/join/", "de/join/", "it/join/", "es/join/").forEach { path ->
            assertTrue(path, opens("https://${InvitationLink.HOST}/$path#token"))
        }
        listOf("", "privacy/", "terms/", "delete-account/", "en/support/").forEach { path ->
            assertTrue(path, !opens("https://${InvitationLink.HOST}/$path"))
        }
    }

    private fun view(link: String) = Intent(Intent.ACTION_VIEW, Uri.parse(link), context, MainActivity::class.java)
        .addCategory(Intent.CATEGORY_BROWSABLE)

    /**
     * Runs [test] on the activity [intent] opens, then ends it. Not an ActivityScenario: it follows an activity by its
     * intent, which the app replaces once the link is read.
     */
    private fun opened(intent: Intent, test: () -> Unit) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            test()
        } finally {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.runOnMainSync { activities().forEach(Activity::finish) }
            composeRule.waitUntil(10_000) {
                var left = 0
                instrumentation.runOnMainSync { left = activities().size }
                left == 0
            }
        }
    }

    private fun activities(): List<Activity> = ActivityLifecycleMonitorRegistry.getInstance().let { monitor ->
        Stage.entries.filter { it != Stage.DESTROYED }.flatMap(monitor::getActivitiesInStage).filterIsInstance<MainActivity>()
    }

    private fun waitFor(text: String, substring: Boolean = false) {
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithText(text, substring)[0].assertIsDisplayed()
    }
}
