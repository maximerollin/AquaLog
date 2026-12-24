package com.maximerollin.aqualog

import android.content.Context
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * What the app tells LogSnag with its public token, restricted to the `reviews` and `installs` channels: a feed
 * entry and a global Insights counter. Never an account ID, a device ID or Aquarium content. Internal and alpha
 * builds count apart, under « Test ».
 */
internal class LogSnagSignals(
    private val project: String,
    private val track: String,
    /** Sends `body` to `https://api.logsnag.com/v1/<path>`; true when LogSnag accepted it. */
    private val send: (method: String, path: String, body: JSONObject) -> Boolean,
) {
    fun reviewRequested() {
        log(channel = "reviews", event = "Demande de flux d’avis", icon = "⭐", notify = track == PRODUCTION)
        increment("Demandes d’avis", "⭐")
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
        JSONObject().put("project", project).put("title", if (track == PRODUCTION) title else "Test $title")
            .put("icon", icon).put("value", JSONObject().put("\$inc", 1)),
    )

    private fun log(channel: String, event: String, icon: String, notify: Boolean) = send(
        "POST",
        "log",
        JSONObject().put("project", project).put("channel", channel).put("event", event).put("icon", icon)
            .put("notify", notify).put("tags", JSONObject().put("release-channel", track)),
    )

    companion object {
        private const val PRODUCTION = "production"

        /** Null in debug, in Firebase Test Lab (Play's pre-launch report) and in a build without LogSnag. */
        fun fromBuildConfig(context: Context): LogSnagSignals? {
            val token = BuildConfig.LOGSNAG_REVIEW_PUBLIC_TOKEN
            val project = BuildConfig.LOGSNAG_PROJECT
            val track = BuildConfig.DISTRIBUTION_TRACK
            if (BuildConfig.DEBUG || token.isBlank() || !project.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*"))) return null
            if (track !in setOf("internal", "alpha", PRODUCTION) || isFirebaseTestLab(context)) return null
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
