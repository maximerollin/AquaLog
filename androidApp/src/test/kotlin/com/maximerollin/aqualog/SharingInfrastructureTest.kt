package com.maximerollin.aqualog

import com.maximerollin.aqualog.shared.InvitationAnswer
import com.maximerollin.aqualog.shared.InvitationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

class SharingInfrastructureTest {
    @Test
    fun `the server's answers read as they are, whatever is missing`() {
        assertEquals(InvitationAnswer(InvitationStatus.INVALID), """{"status":"invalid"}""".toInvitationAnswer())
        assertEquals(
            InvitationAnswer(InvitationStatus.CREATED, token = "t", expiresAtEpochMillis = 1_797_595_200_123L),
            """{"status":"created","token":"t","expires_at":"2026-12-18T12:00:00.123456+00:00"}""".toInvitationAnswer(),
        )
        assertEquals(
            InvitationAnswer(InvitationStatus.READY, aquariumId = "a", aquariumName = "Salon"),
            """{"status":"ready","aquarium_id":"a","aquarium_name":"Salon","owner_name":null}""".toInvitationAnswer(),
        )
        // A status this version does not know is never taken as a permission.
        assertEquals(InvitationStatus.UNAVAILABLE, """{"status":"later"}""".toInvitationAnswer().status)
    }

    @Test
    fun `the suggested name is Google's, none for an e-mail account`() {
        assertEquals("Léa Martin", googleName(JSONObject("""{"user_metadata":{"full_name":"Léa Martin","name":"Léa"}}""")))
        assertEquals("Léa", googleName(JSONObject("""{"user_metadata":{"full_name":null,"name":"Léa"}}""")))
        assertNull(googleName(JSONObject("""{"user_metadata":{"email":"lea@example.com"}}""")))
        assertNull(googleName(JSONObject("{}")))
    }

    @Test
    fun `sharing is offered on the internal track only until it is released`() {
        assertTrue(sharingIsOffered("internal"))
        assertTrue(sharingIsOffered("local"))
        assertFalse(sharingIsOffered("alpha"))
        assertFalse(sharingIsOffered("production"))
    }
}
