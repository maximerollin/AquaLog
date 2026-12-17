package com.maximerollin.aqualog

import com.maximerollin.aqualog.shared.InvitationAnswer
import com.maximerollin.aqualog.shared.InvitationLink
import com.maximerollin.aqualog.shared.InvitationStatus
import java.io.File
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject
import org.w3c.dom.Element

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

    /** The links the app makes are the ones Android hands it, and none of the site's other pages. */
    @Test
    fun `the manifest opens every invitation link and only those`() {
        val filter = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
            .getElementsByTagName("intent-filter")
            .let { filters -> (0 until filters.length).map { filters.item(it) as Element } }
            .single { it.getAttribute("android:autoVerify") == "true" }
        val data = filter.getElementsByTagName("data").let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
        fun values(name: String) = data.map { it.getAttribute("android:$name") }.filter(String::isNotEmpty)
        assertEquals(listOf("https"), values("scheme"))
        assertEquals(listOf(InvitationLink.HOST), values("host"))
        assertEquals(data.size, values("scheme").size + values("host").size + values("pathPrefix").size)

        val made = listOf("fr", "en", "de", "it", "es", "nl").map { URI(InvitationLink.of("t".repeat(32), it)).path }.toSet()
        assertEquals(made, values("pathPrefix").toSet())
    }

    @Test
    fun `sharing is offered on the internal track only until it is released`() {
        assertTrue(sharingIsOffered("internal"))
        assertTrue(sharingIsOffered("local"))
        assertFalse(sharingIsOffered("alpha"))
        assertFalse(sharingIsOffered("production"))
    }
}
