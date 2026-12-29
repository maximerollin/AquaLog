package com.maximerollin.aqualog

import android.content.Context
import com.maximerollin.aqualog.shared.OnboardingMilestone
import com.maximerollin.aqualog.shared.ProductEvent
import com.maximerollin.aqualog.shared.ProductTelemetry
import com.maximerollin.aqualog.shared.SessionUsage
import com.maximerollin.aqualog.shared.TaskUsage
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** A LogSnag feed entry and the global Insights counter it adds one to. */
internal data class LogSnagSignal(
    val channel: String,
    val event: String,
    val icon: String,
    val counter: String,
    val notify: Boolean = false,
    val tags: Map<String, String> = emptyMap(),
)

/**
 * The product events LogSnag hears of, all from the closed [ProductEvent] categories: never an Aquarium name,
 * a measurement or free text. Edits, postponed or skipped Tâches, graphs and synchronization stay in PostHog only.
 */
internal fun logSnagSignal(event: ProductEvent): LogSnagSignal? = when (event) {
    ProductEvent.ReviewRequested ->
        LogSnagSignal("reviews", "Demande de flux d’avis", "⭐", "Demandes d’avis", notify = true)
    is ProductEvent.Onboarding -> if (event.milestone == OnboardingMilestone.COMPLETED) {
        LogSnagSignal("activity", "Onboarding terminé", "🚀", "Onboardings terminés")
    } else null
    ProductEvent.FirstSessionSaved -> LogSnagSignal("activity", "Première Session", "🎉", "Premières Sessions")
    is ProductEvent.SessionSaved -> if (event.usage == SessionUsage.CREATED) {
        LogSnagSignal("activity", "Session enregistrée", "🧪", "Sessions enregistrées")
    } else null
    is ProductEvent.TaskUsed -> when (event.usage) {
        TaskUsage.CREATED -> LogSnagSignal("activity", "Tâche créée", "📝", "Tâches créées")
        TaskUsage.COMPLETED -> LogSnagSignal("activity", "Tâche faite", "✅", "Tâches faites")
        TaskUsage.POSTPONED, TaskUsage.SKIPPED -> null
    }
    ProductEvent.ExportCompleted -> LogSnagSignal("activity", "Export", "📤", "Exports")
    ProductEvent.InvitationShown -> LogSnagSignal("activity", "Invitation partagée", "📨", "Invitations partagées")
    ProductEvent.InvitationAccepted -> LogSnagSignal("activity", "Invitation acceptée", "🤝", "Invitations acceptées")
    is ProductEvent.PaywallViewed -> LogSnagSignal(
        "activity", "Paywall affiché", "👀", "Paywalls affichés",
        tags = mapOf("source" to event.source.name.lowercase().replace('_', '-')),
    )
    else -> null
}

/**
 * What the app tells LogSnag with its public token, restricted to the `reviews`, `installs` and `activity`
 * channels: a feed entry and a global Insights counter. Never an account ID, a device ID or Aquarium content.
 * Internal, alpha and production builds count together; the `release-channel` tag tells them apart.
 */
internal class LogSnagSignals(
    private val project: String,
    private val track: String,
    /** Sends `body` to `https://api.logsnag.com/v1/<path>`; true when LogSnag accepted it. */
    private val send: (method: String, path: String, body: JSONObject) -> Boolean,
) {
    fun record(signal: LogSnagSignal) {
        log(signal.channel, signal.event, signal.icon, signal.notify, signal.tags)
        increment(signal.counter, signal.icon)
    }

    /** True once the Installations counter has one more: the next start tries again otherwise. */
    fun installed(): Boolean {
        if (!increment("Installations", "📲")) return false
        log(channel = "installs", event = "Installation", icon = "📲", notify = false)
        return true
    }

    private fun increment(title: String, icon: String): Boolean = send(
        "PATCH",
        "insight",
        JSONObject().put("project", project).put("title", title).put("icon", icon)
            .put("value", JSONObject().put("\$inc", 1)),
    )

    private fun log(channel: String, event: String, icon: String, notify: Boolean, tags: Map<String, String> = emptyMap()) =
        send(
            "POST",
            "log",
            JSONObject().put("project", project).put("channel", channel).put("event", event).put("icon", icon)
                .put("notify", notify).put("tags", JSONObject(tags + ("release-channel" to track))),
        )

    companion object {
        /** Null in debug, in Firebase Test Lab (Play's pre-launch report) and in a build without LogSnag. */
        fun fromBuildConfig(context: Context): LogSnagSignals? {
            val token = BuildConfig.LOGSNAG_REVIEW_PUBLIC_TOKEN
            val project = BuildConfig.LOGSNAG_PROJECT
            val track = BuildConfig.DISTRIBUTION_TRACK
            if (BuildConfig.DEBUG || token.isBlank() || !project.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*"))) return null
            if (track !in setOf("internal", "alpha", "production") || isFirebaseTestLab(context)) return null
            return LogSnagSignals(project, track) { method, path, body ->
                runCatching {
                    val request = Request.Builder().url("https://api.logsnag.com/v1/$path")
                        .header("Authorization", "Bearer $token")
                        .method(method, body.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                    httpClient.newCall(request).execute().use { it.isSuccessful }
                }.getOrDefault(false)
            }
        }

        private val httpClient by lazy { OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build() }
    }
}

/**
 * Counts this phone in Installations once. An update from a version without the counter is not an installation:
 * only a phone whose first install is still its last update counts. An Android backup restore brings the
 * answer back with the app's preferences, so it does not count again.
 */
internal class InstallCounter(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val freshInstall: () -> Boolean,
) {
    fun run(count: () -> Boolean) {
        val state = read() ?: (if (freshInstall()) PENDING else DONE).also(write)
        if (state == PENDING && count()) write(DONE)
    }

    private companion object {
        const val PENDING = "pending"
        const val DONE = "done"
    }
}

internal fun countInstallOnce(context: Context) {
    val signals = LogSnagSignals.fromBuildConfig(context) ?: return
    val preferences = context.getSharedPreferences("aqualog-logsnag", Context.MODE_PRIVATE)
    InstallCounter(
        read = { preferences.getString("install", null) },
        write = { preferences.edit().putString("install", it).commit() },
        freshInstall = {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.firstInstallTime == info.lastUpdateTime
        },
    ).run(signals::installed)
}

/** Relays [logSnagSignal] events to LogSnag in order, off the caller's thread; a failed send is not retried. */
internal class LogSnagProductTelemetry(
    private val signals: LogSnagSignals,
    private val executor: Executor = Executors.newSingleThreadExecutor(),
) : ProductTelemetry {
    override fun record(event: ProductEvent) {
        val signal = logSnagSignal(event) ?: return
        executor.execute { runCatching { signals.record(signal) } }
    }
}

/** Sends every event to each of [telemetries]; one failing does not keep the others from it. */
internal class CombinedProductTelemetry(private val telemetries: List<ProductTelemetry>) : ProductTelemetry {
    override fun record(event: ProductEvent) {
        telemetries.forEach { runCatching { it.record(event) } }
    }
}
