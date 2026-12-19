package com.maximerollin.aqualog.shared

import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val TOKEN = "abcdefghijklmnopqrstuvwxyz_-0123"

class InvitationLinkTest {
    @Test
    fun `the link keeps the token after the hash, on the site's page for the language`() {
        assertEquals("https://aquagenda-website.vercel.app/join/#$TOKEN", InvitationLink.of(TOKEN, "fr"))
        assertEquals("https://aquagenda-website.vercel.app/de/join/#$TOKEN", InvitationLink.of(TOKEN, "de"))
        assertEquals("https://aquagenda-website.vercel.app/en/join/#$TOKEN", InvitationLink.of(TOKEN, "nl"))
    }

    @Test
    fun `every link the app makes is read back`() {
        listOf("fr", "en", "de", "it", "es", "nl").forEach {
            assertEquals(TOKEN, InvitationLink.tokenIn(InvitationLink.of(TOKEN, it)), it)
        }
        assertEquals(TOKEN, InvitationLink.tokenIn(" https://aquagenda-website.vercel.app/join#$TOKEN\n"))
    }

    @Test
    fun `a cut invitation is still an invitation, without a token`() {
        listOf("/join/", "/fr/join/", "/join/#", "/join/#short", "/join/#$TOKEN.").forEach { path ->
            assertNull(InvitationLink.tokenIn("https://aquagenda-website.vercel.app$path"), path)
        }
        assertTrue(InvitationLink.isInvitation("https://aquagenda-website.vercel.app/join/"))
        assertTrue(InvitationLink.isInvitation("https://aquagenda-website.vercel.app/es/join/#short"))
    }

    @Test
    fun `another page, site or scheme is not an invitation`() {
        listOf(
            "https://aquagenda-website.vercel.app/privacy/#$TOKEN",
            "https://aquagenda-website.vercel.app.evil.example/join/#$TOKEN",
            "https://evil.example/join/#$TOKEN",
            "http://aquagenda-website.vercel.app/join/#$TOKEN",
            "https://aquagenda-website.vercel.app/join/?t=$TOKEN",
            "aqualog://auth/callback?code=1",
            TOKEN,
        ).forEach {
            assertFalse(InvitationLink.isInvitation(it), it)
            assertNull(InvitationLink.tokenIn(it), it)
        }
    }
}

class AquariumSharingCoordinatorTest {
    private class FakeGateway : AquariumSharingGateway {
        val calls = mutableListOf<String>()
        var name: String? = "Max"
        var googleName: String? = null
        var preview = InvitationAnswer(InvitationStatus.INVALID)
        val creations = ArrayDeque<InvitationAnswer>()
        var failure: Exception? = null
        var rejectedToken: String? = null

        private fun <T> answer(call: String, session: SyncSession, value: () -> T): T {
            calls += call
            failure?.let { throw it }
            if (session.accessToken == rejectedToken) throw CloudAuthenticationExpiredException()
            return value()
        }

        override suspend fun displayName(session: SyncSession) = answer("name", session) { name }
        override suspend fun suggestedName(session: SyncSession) = answer("google", session) { googleName }
        override suspend fun saveDisplayName(session: SyncSession, name: String) = answer("save:$name", session) { this.name = name }
        override suspend fun createInvitation(session: SyncSession, aquariumId: String) =
            answer("create", session) { creations.removeFirst() }
        override suspend fun revokeInvitation(session: SyncSession, aquariumId: String) = answer("revoke", session) { }
        override suspend fun previewInvitation(session: SyncSession, token: String) = answer("preview:$token", session) { preview }
        override suspend fun acceptInvitation(session: SyncSession, token: String) = answer("accept:$token", session) { preview }
        override suspend fun leave(session: SyncSession, aquariumId: String) = answer("leave", session) { }
        override suspend fun removeMember(session: SyncSession, aquariumId: String, accountId: String) =
            answer("remove:$accountId", session) { }
        var recovery = RecoveryStatus.RECOVERED
        override suspend fun recoverAquarium(session: SyncSession, aquariumId: String) =
            answer("recover:$aquariumId", session) { recovery }
        var notifications = ActivityNotificationSettings()
        override suspend fun activityNotifications(session: SyncSession, aquariumId: String) =
            answer("notifications:$aquariumId", session) { notifications }
        override suspend fun saveActivityNotifications(session: SyncSession, aquariumId: String, settings: ActivityNotificationSettings) =
            answer("save notifications:$aquariumId", session) { notifications = settings }
    }

    private class Fixture(signedIn: Boolean = true) {
        val gateway = FakeGateway()
        val stored = mutableMapOf<String, String>()
        var pending: String? = null
        val tokens = object : InvitationTokenStorage {
            override suspend fun ownedToken(aquariumId: String) = stored[aquariumId]
            override suspend fun saveOwnedToken(aquariumId: String, token: String?) {
                if (token == null) stored.remove(aquariumId) else stored[aquariumId] = token
            }
            override suspend fun pendingToken() = pending
            override suspend fun savePendingToken(token: String?) { pending = token }
        }
        val database = createAquaLogDatabase(
            createJvmDatabaseBuilder(Files.createTempDirectory("aqualog-sharing").resolve("a.db").toString()),
        )
        val repository = RoomAquariumRepository(database, { "id" }, { 1L })
        var renewed: SyncSession? = SyncSession("max", "renewed")
        private val sessions = object : SyncSessionProvider {
            override suspend fun currentSession() = if (signedIn) SyncSession("max", "access") else null
            override suspend fun refreshSession(expiredSession: SyncSession) = renewed
        }
        val sharing = AquariumSharingCoordinator(gateway, sessions, tokens, repository) {
            gateway.calls += "sync"
            SyncRunResult.Synchronized(0)
        }
    }

    private fun created(token: String) = InvitationAnswer(InvitationStatus.CREATED, token = token, expiresAtEpochMillis = 5L)

    @Test
    fun `recovering sends what is pending first and pulls the new owner after`() = runTest {
        val f = Fixture()
        assertEquals(SharingResult.Success(RecoveryStatus.RECOVERED), f.sharing.recover("salon"))
        assertEquals(listOf("sync", "recover:salon", "sync"), f.gateway.calls)

        f.gateway.calls.clear()
        f.gateway.recovery = RecoveryStatus.TAKEN
        assertEquals(SharingResult.Success(RecoveryStatus.TAKEN), f.sharing.recover("salon"))
        f.gateway.failure = SyncNetworkException("offline")
        assertEquals(SharingResult.Offline, f.sharing.recover("salon"))
        f.database.close()
    }

    @Test
    fun `an unknown recovery answer from a later server recovers nothing`() {
        assertEquals(RecoveryStatus.TAKEN, RecoveryStatus.fromWireValue("taken"))
        assertEquals(RecoveryStatus.UNAVAILABLE, RecoveryStatus.fromWireValue("something new"))
    }

    @Test
    fun `a link shown before is shown again while it works`() = runTest {
        val f = Fixture()
        f.gateway.creations += created("first")
        assertEquals(SharingResult.Success(created("first")), f.sharing.openInvitation("salon"))
        assertEquals(mapOf("salon" to "first"), f.stored)

        f.gateway.preview = InvitationAnswer(InvitationStatus.OWNER, aquariumId = "salon", expiresAtEpochMillis = 5L)
        val again = f.sharing.openInvitation("salon") as SharingResult.Success
        assertEquals("first", again.value.token)
        assertEquals(InvitationStatus.CREATED, again.value.status)
        assertEquals(listOf("create", "preview:first"), f.gateway.calls)
        f.database.close()
    }

    @Test
    fun `a link that expired or was replaced elsewhere gives way to a new one`() = runTest {
        listOf(InvitationStatus.EXPIRED, InvitationStatus.INVALID).forEach { status ->
            val f = Fixture()
            f.stored["salon"] = "old"
            f.gateway.preview = InvitationAnswer(status)
            f.gateway.creations += created("new")
            assertEquals("new", (f.sharing.openInvitation("salon") as SharingResult.Success).value.token)
            assertEquals("new", f.stored["salon"])
            f.database.close()
        }
    }

    @Test
    fun `an Aquarium the server does not have yet is sent first`() = runTest {
        val f = Fixture()
        f.gateway.creations += InvitationAnswer(InvitationStatus.UNAVAILABLE)
        f.gateway.creations += created("first")
        assertEquals(SharingResult.Success(created("first")), f.sharing.createInvitation("salon"))
        assertEquals(listOf("create", "sync", "create"), f.gateway.calls)
        f.database.close()
    }

    @Test
    fun `revoking and removing forget the link`() = runTest {
        val f = Fixture()
        f.stored["salon"] = "first"
        assertEquals(SharingResult.Success(Unit), f.sharing.revokeInvitation("salon"))
        assertEquals(emptyMap(), f.stored)
        f.stored["salon"] = "second"
        assertEquals(SharingResult.Success(Unit), f.sharing.removeMember("salon", "lea"))
        assertEquals(emptyMap(), f.stored)
        assertEquals(listOf("revoke", "remove:lea", "sync"), f.gateway.calls)
        f.database.close()
    }

    @Test
    fun `an invitation is kept while something can still be done with it`() = runTest {
        val f = Fixture(signedIn = false)
        assertEquals(SharingResult.SignedOut, f.sharing.previewInvitation("link"))
        assertEquals("link", f.sharing.pendingInvitation())
        f.database.close()

        InvitationStatus.entries.forEach { status ->
            val g = Fixture()
            g.gateway.preview = InvitationAnswer(status)
            g.sharing.previewInvitation("link")
            val settled = status in setOf(
                InvitationStatus.JOINED, InvitationStatus.ALREADY_MEMBER, InvitationStatus.OWNER,
                InvitationStatus.EXPIRED, InvitationStatus.INVALID,
            )
            assertEquals(if (settled) null else "link", g.pending, status.name)
            g.database.close()
        }
    }

    @Test
    fun `joining sends own Aquariums first, then downloads the shared one`() = runTest {
        val f = Fixture()
        f.pending = "link"
        f.gateway.preview = InvitationAnswer(InvitationStatus.JOINED, aquariumId = "salon")
        f.sharing.acceptInvitation("link")
        assertEquals(listOf("sync", "accept:link", "sync"), f.gateway.calls)
        assertNull(f.pending)

        // The answer was lost on the way: the invitation stays, and asking again finds the account already in.
        f.pending = "link"
        f.gateway.failure = SyncNetworkException()
        assertEquals(SharingResult.Offline, f.sharing.acceptInvitation("link"))
        assertEquals("link", f.pending)
        f.database.close()
    }

    @Test
    fun `leaving sends what is pending first`() = runTest {
        val f = Fixture()
        f.sharing.leave("salon")
        assertEquals(listOf("sync", "leave"), f.gateway.calls)
        f.database.close()
    }

    @Test
    fun `the name starts from the saved one, else from Google's`() = runTest {
        val f = Fixture()
        assertEquals(SharingResult.Success(DisplayName("Max", null)), f.sharing.displayName())
        f.gateway.name = null
        f.gateway.googleName = "Maxime"
        assertEquals(SharingResult.Success(DisplayName(null, "Maxime")), f.sharing.displayName())
        f.sharing.saveDisplayName("  Max  ")
        assertTrue("save:Max" in f.gateway.calls)
        f.database.close()
    }

    @Test
    fun `an expired session is renewed once, then asks to sign in`() = runTest {
        val f = Fixture()
        f.gateway.rejectedToken = "access"
        assertEquals(SharingResult.Success(Unit), f.sharing.revokeInvitation("salon"))
        f.renewed = null
        assertEquals(SharingResult.SignedOut, f.sharing.revokeInvitation("salon"))
        f.renewed = SyncSession("max", "access")
        assertEquals(SharingResult.SignedOut, f.sharing.revokeInvitation("salon"))
        f.database.close()
    }

    @Test
    fun `no account, no network and a server error are told apart, and keep the link`() = runTest {
        assertEquals(SharingResult.SignedOut, Fixture(signedIn = false).sharing.openInvitation("salon"))
        val f = Fixture()
        f.stored["salon"] = "first"
        f.gateway.failure = SyncNetworkException()
        assertEquals(SharingResult.Offline, f.sharing.openInvitation("salon"))
        assertEquals(SharingResult.Offline, f.sharing.revokeInvitation("salon"))
        f.gateway.failure = SyncServerException()
        assertEquals(SharingResult.Failed, f.sharing.leave("salon"))
        assertEquals(mapOf("salon" to "first"), f.stored)
        f.database.close()
    }
}
