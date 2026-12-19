package com.maximerollin.aqualog.shared

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityPushTest {
    private val single = mapOf(
        "type" to "activity",
        "kind" to "inhabitants_added",
        "aquarium_id" to "aquarium-1",
        "aquarium_name" to "Salon",
        "actor_name" to "Camille",
        "activities" to "1",
        "species_id" to "neocaridina-davidi",
        "custom_name" to "",
        "animals" to "12",
    )

    @Test
    fun `an activity message gives what the notification shows`() {
        assertEquals(
            ActivityPush(
                kind = ActivityKind.INHABITANTS_ADDED,
                aquariumId = "aquarium-1",
                aquariumName = "Salon",
                actorName = "Camille",
                activities = 1,
                speciesId = "neocaridina-davidi",
                animals = 12,
            ),
            parseActivityPush(single),
        )
    }

    @Test
    fun `a participant without a name and a grouped activity keep only what is known`() {
        val push = parseActivityPush(
            mapOf("type" to "activity", "kind" to "session", "aquarium_id" to "a", "aquarium_name" to "Bac", "activities" to "3"),
        )

        assertEquals(ActivityPush(ActivityKind.SESSION, "a", "Bac", actorName = null, activities = 3), push)
    }

    @Test
    fun `a message this version does not understand shows nothing`() {
        assertNull(parseActivityPush(single + ("type" to "other")))
        assertNull(parseActivityPush(single + ("kind" to "photo")))
        assertNull(parseActivityPush(single - "aquarium_id"))
        assertNull(parseActivityPush(single + ("aquarium_id" to " ")))
        assertNull(parseActivityPush(single - "aquarium_name"))
        assertNull(parseActivityPush(single + ("activities" to "0")))
        assertNull(parseActivityPush(single + ("activities" to "many")))
    }

    @Test
    fun `every kind the server sends is understood`() {
        val kinds = listOf("session", "task", "inhabitants_added", "inhabitants_removed", "recovery")

        assertEquals(kinds, kinds.mapNotNull { ActivityKind.fromWireValue(it)?.wireValue })
    }

    @Test
    fun `only what a change turns off is reported as muted`() {
        val before = ActivityNotificationSettings(tasks = false, mutedTaskIds = setOf("a"))

        assertEquals(
            listOf(ActivityNotificationCategory.SESSIONS, ActivityNotificationCategory.INHABITANTS, ActivityNotificationCategory.TASK),
            before.mutedIn(before.copy(sessions = false, inhabitants = false, mutedTaskIds = setOf("a", "b"))),
        )
        assertEquals(emptyList(), before.mutedIn(before.copy(tasks = true, mutedTaskIds = emptySet())))
        assertEquals(listOf(ActivityNotificationCategory.TASKS), ActivityNotificationSettings().mutedIn(ActivityNotificationSettings(tasks = false)))
    }

    @Test
    fun `the phone registers once per account and token`() = runTest {
        val fixture = Fixture()

        fixture.coordinator.ensureRegistered()
        fixture.coordinator.ensureRegistered()
        fixture.sessions.session = SyncSession("account-2", "access-2")
        fixture.coordinator.ensureRegistered()

        assertEquals(listOf("register account-1 token-1", "register account-2 token-1"), fixture.gateway.calls)
    }

    @Test
    fun `nothing is registered signed out or without Firebase`() = runTest {
        val signedOut = Fixture().apply { sessions.session = null }
        val withoutFirebase = Fixture().apply { source.token = null }

        signedOut.coordinator.ensureRegistered()
        withoutFirebase.coordinator.ensureRegistered()

        assertTrue(signedOut.gateway.calls.isEmpty())
        assertTrue(withoutFirebase.gateway.calls.isEmpty())
    }

    @Test
    fun `a failed registration is retried at the next sync`() = runTest {
        val fixture = Fixture().apply { gateway.failing = true }

        runCatching { fixture.coordinator.ensureRegistered() }
        fixture.gateway.failing = false
        fixture.coordinator.ensureRegistered()

        assertEquals(listOf("register account-1 token-1", "register account-1 token-1"), fixture.gateway.calls)
    }

    @Test
    fun `a renewed token is registered even when the memo still holds it`() = runTest {
        val fixture = Fixture()
        fixture.coordinator.ensureRegistered()

        fixture.source.token = "token-2"
        fixture.coordinator.tokenRenewed()

        assertEquals(listOf("register account-1 token-1", "register account-1 token-2"), fixture.gateway.calls)
    }

    @Test
    fun `signing out unregisters the phone, then forgets its token`() = runTest {
        val fixture = Fixture()
        fixture.coordinator.ensureRegistered()

        fixture.coordinator.forget(fixture.sessions.session)

        assertEquals(listOf("register account-1 token-1", "unregister account-1 token-1"), fixture.gateway.calls)
        assertTrue(fixture.source.deleted)
        assertNull(fixture.memo.value)
    }

    @Test
    fun `signing out offline still forgets the token locally without waiting long`() = runTest {
        val fixture = Fixture()
        fixture.coordinator.ensureRegistered()
        fixture.gateway.hanging = true

        fixture.coordinator.forget(fixture.sessions.session)

        assertEquals(PushRegistrationCoordinator.UNREGISTER_TIMEOUT_MS, currentTime)
        assertTrue(fixture.source.deleted)
        assertNull(fixture.memo.value)
    }

    @Test
    fun `a deleted account only forgets the token on this phone`() = runTest {
        val fixture = Fixture()
        fixture.coordinator.ensureRegistered()

        fixture.coordinator.forgetLocally()

        assertEquals(listOf("register account-1 token-1"), fixture.gateway.calls)
        assertTrue(fixture.source.deleted)
        assertNull(fixture.memo.value)
    }

    private class Fixture {
        val gateway = RecordingGateway()
        val source = FakeSource()
        val sessions = FakeSessions()
        val memo = FakeMemo()
        val coordinator = PushRegistrationCoordinator(gateway, source, sessions, memo)
    }

    private class RecordingGateway : PushTokenGateway {
        val calls = mutableListOf<String>()
        var failing = false
        var hanging = false

        override suspend fun register(session: SyncSession, token: String) {
            calls += "register ${session.accountId} $token"
            if (failing) error("offline")
        }

        override suspend fun unregister(session: SyncSession, token: String) {
            if (hanging) awaitCancellation()
            calls += "unregister ${session.accountId} $token"
        }
    }

    private class FakeSource : PushTokenSource {
        var token: String? = "token-1"
        var deleted = false

        override suspend fun token() = token

        override suspend fun delete() {
            deleted = true
        }
    }

    private class FakeSessions : SyncSessionProvider {
        var session: SyncSession? = SyncSession("account-1", "access-1")

        override suspend fun currentSession() = session
    }

    private class FakeMemo : PushRegistrationMemo {
        var value: String? = null

        override suspend fun registered() = value

        override suspend fun remember(accountAndToken: String?) {
            value = accountAndToken
        }
    }
}
