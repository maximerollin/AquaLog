package com.maximerollin.aqualog

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.gms.tasks.Task
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.maximerollin.aqualog.encyclopedia.loadEncyclopedia
import com.maximerollin.aqualog.encyclopedia.localName
import com.maximerollin.aqualog.shared.ActivityKind
import com.maximerollin.aqualog.shared.ActivityPush
import com.maximerollin.aqualog.shared.PushRegistrationMemo
import com.maximerollin.aqualog.shared.PushTokenGateway
import com.maximerollin.aqualog.shared.PushTokenSource
import com.maximerollin.aqualog.shared.SyncSession
import com.maximerollin.aqualog.shared.parseActivityPush
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The server's list of phones to tell, through the RPCs of #102. */
class SupabasePushTokenGateway(configuration: SupabaseConfiguration) : PushTokenGateway {
    private val rest = SupabaseRest(configuration)

    override suspend fun register(session: SyncSession, token: String) = call(session, "register_push_token", token)

    override suspend fun unregister(session: SyncSession, token: String) = call(session, "unregister_push_token", token)

    // In the body: a URL ends up in the server's request log.
    private suspend fun call(session: SyncSession, function: String, token: String) {
        withContext(Dispatchers.IO) {
            rest.request("/rest/v1/rpc/$function", "POST", session.accessToken, JSONObject().put("p_token", token).toString())
        }
    }
}

/**
 * This phone's FCM token. Firebase creates none on its own (auto-init is off in the manifest): only a signed-in account
 * asks for one, so a phone without an account never talks to FCM. Null in a build without Firebase.
 */
internal class FirebasePushTokenSource(
    private val context: Context,
    private val configuration: ObservabilityConfiguration,
) : PushTokenSource {
    private fun messaging(): FirebaseMessaging? =
        if (configuration.firebaseSenderId != null && ensureFirebase(context, configuration)) FirebaseMessaging.getInstance() else null

    override suspend fun token(): String? = messaging()?.token?.awaitResult()

    override suspend fun delete() {
        messaging()?.deleteToken()?.awaitResult()
    }
}

internal class AndroidPushRegistrationMemo(context: Context) : PushRegistrationMemo {
    private val preferences = context.getSharedPreferences("push-registration", Context.MODE_PRIVATE)

    override suspend fun registered(): String? = preferences.getString(KEY, null)

    override suspend fun remember(accountAndToken: String?) {
        preferences.edit().putString(KEY, accountAndToken).apply()
    }

    private companion object {
        const val KEY = "registered"
    }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}

/**
 * Receives what the other participants did (#102). The message holds what the notification shows; this phone writes it
 * in its own language, then synchronizes so the Aquarium, its Chronologie and its reminders are up to date (a Tâche done
 * elsewhere loses its reminder here).
 */
class ActivityMessagingService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onNewToken(token: String) {
        val application = application as? AquaLogApplication ?: return
        scope.launch { runCatching { application.pushRegistration.tokenRenewed() } }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val push = parseActivityPush(message.data) ?: return
        AndroidSyncScheduler.requestImmediate(this)
        scope.launch { postActivityNotification(this@ActivityMessagingService, push) }
    }
}

/** The notification of [push]: its Aquarium as title, what was done as text. Tapping it opens that Aquarium. */
internal suspend fun postActivityNotification(context: Context, push: ActivityPush) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        return
    }
    val (title, text) = activityNotificationText(context, push)
    val notifications = context.getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        notifications.createNotificationChannel(
            NotificationChannel(
                ACTIVITY_CHANNEL_ID,
                context.getString(R.string.activity_notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }
    val notificationId = activityNotificationId(push)
    val open = PendingIntent.getActivity(
        context,
        notificationId,
        Intent(context, MainActivity::class.java)
            .setAction("${context.packageName}.ACTIVITY.${push.aquariumId}")
            .putExtra(MainActivity.EXTRA_ACTIVITY_AQUARIUM_ID, push.aquariumId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        android.app.Notification.Builder(context, ACTIVITY_CHANNEL_ID)
    } else {
        @Suppress("DEPRECATION")
        android.app.Notification.Builder(context)
    }.setSmallIcon(notificationIcon())
        .setColor(context.getColor(R.color.notification_accent))
        .setShowWhen(true)
        .setWhen(System.currentTimeMillis())
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(android.app.Notification.BigTextStyle().bigText(text))
        .setContentIntent(open)
        .setAutoCancel(true)
        .build()
    notifications.notify(notificationId, notification)
}

/** One notification per Aquarium and kind of activity: the next one replaces it instead of piling up. */
internal fun activityNotificationId(push: ActivityPush): Int = "activity|${push.aquariumId}|${push.kind.wireValue}".hashCode()

/** Title and text of [push] in the phone's language. */
internal suspend fun activityNotificationText(context: Context, push: ActivityPush): Pair<String, String> {
    val resources = context.resources
    val actor = push.actorName ?: context.getString(R.string.activity_someone)
    val single = push.activities == 1
    suspend fun inhabitants(singleRes: Int, severalRes: Int): String {
        val animals = push.animals
        if (!single || animals == null) return context.getString(severalRes, actor)
        val name = push.customName ?: push.speciesId?.let { id ->
            runCatching { loadEncyclopedia().firstOrNull { it.id == id }?.localName(Locale.getDefault().toLanguageTag()) }
                .getOrNull() ?: id
        } ?: return context.getString(severalRes, actor)
        return context.getString(singleRes, actor, name, animals)
    }
    return when (push.kind) {
        ActivityKind.SESSION -> push.aquariumName to
            resources.getQuantityString(R.plurals.activity_sessions, push.activities, actor, push.activities)
        ActivityKind.TASK -> push.aquariumName to (
            push.taskTitle?.takeIf { single }?.let { context.getString(R.string.activity_task, actor, it) }
                ?: resources.getQuantityString(R.plurals.activity_tasks, push.activities, actor, push.activities)
            )
        ActivityKind.INHABITANTS_ADDED -> push.aquariumName to
            inhabitants(R.string.activity_inhabitants_added, R.string.activity_inhabitants_added_several)
        ActivityKind.INHABITANTS_REMOVED -> push.aquariumName to
            inhabitants(R.string.activity_inhabitants_removed, R.string.activity_inhabitants_removed_several)
        ActivityKind.RECOVERY -> context.getString(R.string.activity_recovery_title, push.aquariumName) to
            context.getString(R.string.activity_recovery_text)
    }
}

internal const val ACTIVITY_CHANNEL_ID = "participants-activity"
