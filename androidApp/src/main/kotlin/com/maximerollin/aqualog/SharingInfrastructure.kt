package com.maximerollin.aqualog

import com.maximerollin.aqualog.shared.ActivityNotificationSettings
import com.maximerollin.aqualog.shared.AquariumSharingGateway
import com.maximerollin.aqualog.shared.InvitationAnswer
import com.maximerollin.aqualog.shared.InvitationStatus
import com.maximerollin.aqualog.shared.RecoveryStatus
import com.maximerollin.aqualog.shared.SyncSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime

class SupabaseSharingGateway(configuration: SupabaseConfiguration) : AquariumSharingGateway {
    private val rest = SupabaseRest(configuration)

    override suspend fun displayName(session: SyncSession): String? = withContext(Dispatchers.IO) {
        val rows = JSONArray(
            rest.request("/rest/v1/profiles?select=display_name&account_id=eq.${session.accountId}", "GET", session.accessToken),
        )
        if (rows.length() == 0) null else rows.getJSONObject(0).getString("display_name")
    }

    override suspend fun suggestedName(session: SyncSession): String? = withContext(Dispatchers.IO) {
        googleName(JSONObject(rest.request("/auth/v1/user", "GET", session.accessToken)))
    }

    override suspend fun saveDisplayName(session: SyncSession, name: String) {
        withContext(Dispatchers.IO) {
            rest.request(
                "/rest/v1/profiles?on_conflict=account_id", "POST", session.accessToken,
                JSONObject().put("account_id", session.accountId).put("display_name", name).toString(),
                "resolution=merge-duplicates,return=minimal",
            )
        }
    }

    override suspend fun createInvitation(session: SyncSession, aquariumId: String) =
        call(session, "create_aquarium_invitation", "p_aquarium_id" to aquariumId).toInvitationAnswer()

    override suspend fun revokeInvitation(session: SyncSession, aquariumId: String) {
        call(session, "revoke_aquarium_invitation", "p_aquarium_id" to aquariumId)
    }

    override suspend fun previewInvitation(session: SyncSession, token: String) =
        call(session, "preview_aquarium_invitation", "p_token" to token).toInvitationAnswer()

    override suspend fun acceptInvitation(session: SyncSession, token: String) =
        call(session, "accept_aquarium_invitation", "p_token" to token).toInvitationAnswer()

    override suspend fun leave(session: SyncSession, aquariumId: String) {
        call(session, "leave_aquarium", "p_aquarium_id" to aquariumId)
    }

    override suspend fun removeMember(session: SyncSession, aquariumId: String, accountId: String) {
        call(session, "remove_aquarium_member", "p_aquarium_id" to aquariumId, "p_account_id" to accountId)
    }

    override suspend fun recoverAquarium(session: SyncSession, aquariumId: String): RecoveryStatus =
        RecoveryStatus.fromWireValue(JSONObject(call(session, "recover_aquarium", "p_aquarium_id" to aquariumId)).getString("status"))

    override suspend fun activityNotifications(session: SyncSession, aquariumId: String): ActivityNotificationSettings =
        withContext(Dispatchers.IO) {
            val rows = JSONArray(
                rest.request(
                    "/rest/v1/activity_notification_settings?select=sessions,tasks,inhabitants,muted_task_ids" +
                        "&aquarium_id=eq.$aquariumId&account_id=eq.${session.accountId}",
                    "GET",
                    session.accessToken,
                ),
            )
            if (rows.length() == 0) ActivityNotificationSettings() else rows.getJSONObject(0).toActivityNotificationSettings()
        }

    override suspend fun saveActivityNotifications(session: SyncSession, aquariumId: String, settings: ActivityNotificationSettings) {
        withContext(Dispatchers.IO) {
            rest.request(
                "/rest/v1/rpc/set_activity_notifications", "POST", session.accessToken,
                JSONObject()
                    .put("p_aquarium_id", aquariumId)
                    .put("p_sessions", settings.sessions)
                    .put("p_tasks", settings.tasks)
                    .put("p_inhabitants", settings.inhabitants)
                    .put("p_muted_task_ids", JSONArray(settings.mutedTaskIds.sorted()))
                    .toString(),
            )
        }
    }

    /** Always in the body: a URL ends up in the server's request log. */
    private suspend fun call(session: SyncSession, function: String, vararg parameters: Pair<String, String>): String =
        withContext(Dispatchers.IO) {
            rest.request("/rest/v1/rpc/$function", "POST", session.accessToken, JSONObject(parameters.toMap()).toString())
        }
}

/** The name Google gave at sign-in; null for an account created by e-mail. */
internal fun googleName(user: JSONObject): String? {
    val metadata = user.optJSONObject("user_metadata") ?: return null
    return listOf("full_name", "name").firstNotNullOfOrNull { key ->
        metadata.optString(key).takeIf { it.isNotBlank() && !metadata.isNull(key) }
    }
}

internal fun JSONObject.toActivityNotificationSettings(): ActivityNotificationSettings {
    val muted = optJSONArray("muted_task_ids") ?: JSONArray()
    return ActivityNotificationSettings(
        sessions = optBoolean("sessions", true),
        tasks = optBoolean("tasks", true),
        inhabitants = optBoolean("inhabitants", true),
        mutedTaskIds = (0 until muted.length()).mapTo(mutableSetOf()) { muted.getString(it) },
    )
}

internal fun String.toInvitationAnswer(): InvitationAnswer {
    val answer = JSONObject(this)
    fun text(key: String) = if (answer.isNull(key)) null else answer.getString(key)
    return InvitationAnswer(
        status = InvitationStatus.fromWireValue(answer.getString("status")),
        token = text("token"),
        aquariumId = text("aquarium_id"),
        aquariumName = text("aquarium_name"),
        ownerName = text("owner_name"),
        expiresAtEpochMillis = text("expires_at")?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() },
    )
}
