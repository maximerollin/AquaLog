package com.maximerollin.aqualog.shared

import kotlinx.coroutines.withTimeoutOrNull

/** What another participant did in a shared Aquarium, as the server tells it (#102). */
enum class ActivityKind(val wireValue: String) {
    SESSION("session"),
    TASK("task"),
    INHABITANTS_ADDED("inhabitants_added"),
    INHABITANTS_REMOVED("inhabitants_removed"),

    /** The owner deleted their account: the Aquarium waits for a Member to recover it. */
    RECOVERY("recovery");

    companion object {
        fun fromWireValue(value: String?): ActivityKind? = entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * One push message: [activities] of one [kind] by [actorName] in an Aquarium. Details ([taskTitle], [speciesId],
 * [customName], [animals]) come only when it is a single activity. [actorName] is null for a participant who chose no
 * name.
 */
data class ActivityPush(
    val kind: ActivityKind,
    val aquariumId: String,
    val aquariumName: String,
    val actorName: String?,
    val activities: Int,
    val taskTitle: String? = null,
    val speciesId: String? = null,
    val customName: String? = null,
    val animals: Int? = null,
)

/** The data of an FCM message, or null when it is not an activity this version understands. */
fun parseActivityPush(data: Map<String, String>): ActivityPush? {
    if (data["type"] != "activity") return null
    val kind = ActivityKind.fromWireValue(data["kind"]) ?: return null
    val aquariumId = data["aquarium_id"]?.takeIf(String::isNotBlank) ?: return null
    val aquariumName = data["aquarium_name"] ?: return null
    val activities = data["activities"]?.toIntOrNull()?.takeIf { it >= 1 } ?: return null
    fun text(key: String) = data[key]?.takeIf(String::isNotBlank)
    return ActivityPush(
        kind = kind,
        aquariumId = aquariumId,
        aquariumName = aquariumName,
        actorName = text("actor_name"),
        activities = activities,
        taskTitle = text("task_title"),
        speciesId = text("species_id"),
        customName = text("custom_name"),
        animals = data["animals"]?.toIntOrNull()?.takeIf { it >= 1 },
    )
}

/**
 * What one participant is told of in one shared Aquarium, on all their phones. Everything until they turn it off; a
 * completed Tâche in [mutedTaskIds] tells nothing even while [tasks] is on.
 */
data class ActivityNotificationSettings(
    val sessions: Boolean = true,
    val tasks: Boolean = true,
    val inhabitants: Boolean = true,
    val mutedTaskIds: Set<String> = emptySet(),
) {
    /** What [after] turns off that this left on, for the product event. */
    fun mutedIn(after: ActivityNotificationSettings): List<ActivityNotificationCategory> = buildList {
        if (sessions && !after.sessions) add(ActivityNotificationCategory.SESSIONS)
        if (inhabitants && !after.inhabitants) add(ActivityNotificationCategory.INHABITANTS)
        if (tasks && !after.tasks) add(ActivityNotificationCategory.TASKS)
        if ((after.mutedTaskIds - mutedTaskIds).isNotEmpty()) add(ActivityNotificationCategory.TASK)
    }
}

/** A switch of the activity notifications: a whole kind, or one Tâche. */
enum class ActivityNotificationCategory(internal val wireValue: String) {
    SESSIONS("sessions"),
    TASKS("tasks"),
    TASK("task"),
    INHABITANTS("inhabitants"),
}

/** Registers this phone with the server so it is told of the other participants' activity. */
interface PushTokenGateway {
    suspend fun register(session: SyncSession, token: String)
    suspend fun unregister(session: SyncSession, token: String)
}

/** This phone's push token, from Firebase; null where push is unavailable (no Firebase in this build). */
interface PushTokenSource {
    suspend fun token(): String?
    suspend fun delete()
}

/** Which account and token were last registered, so each sync does not register again. */
interface PushRegistrationMemo {
    suspend fun registered(): String?
    suspend fun remember(accountAndToken: String?)
}

/**
 * Keeps this phone registered for the signed-in account: after a sync, when Firebase renews the token, and never once
 * signed out. Every step is best effort: a failure is retried at the next sync, and push only adds to what the app
 * shows on its own.
 */
class PushRegistrationCoordinator(
    private val gateway: PushTokenGateway,
    private val source: PushTokenSource,
    private val sessions: SyncSessionProvider,
    private val memo: PushRegistrationMemo,
) {
    suspend fun ensureRegistered() {
        val session = sessions.currentSession() ?: return
        val token = source.token() ?: return
        val key = "${session.accountId}|$token"
        if (memo.registered() == key) return
        gateway.register(session, token)
        memo.remember(key)
    }

    /** Firebase gave this phone a new token: the old one is gone on its side. */
    suspend fun tokenRenewed() {
        memo.remember(null)
        ensureRegistered()
    }

    /**
     * Before signing out: the server stops telling this phone, and Firebase forgets its token. Signing out waits for it
     * at most [UNREGISTER_TIMEOUT_MS]: offline, the server learns it at its next send, when FCM rejects the deleted token.
     */
    suspend fun forget(session: SyncSession?) {
        withTimeoutOrNull(UNREGISTER_TIMEOUT_MS) {
            val token = runCatching { source.token() }.getOrNull()
            if (session != null && token != null) runCatching { gateway.unregister(session, token) }
        }
        forgetLocally()
    }

    /** The account is gone (its phones with it on the server): only this phone's token is left to drop. */
    suspend fun forgetLocally() {
        memo.remember(null)
        withTimeoutOrNull(UNREGISTER_TIMEOUT_MS) { runCatching { source.delete() } }
    }

    companion object {
        const val UNREGISTER_TIMEOUT_MS = 5_000L
    }
}
