package com.maximerollin.aqualog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.maximerollin.aqualog.shared.GraphPeriod
import com.maximerollin.aqualog.shared.OnboardingMilestone
import com.maximerollin.aqualog.shared.PaywallSource
import com.maximerollin.aqualog.shared.ProProduct
import com.maximerollin.aqualog.shared.ProductEvent
import com.maximerollin.aqualog.shared.SessionUsage
import com.maximerollin.aqualog.shared.TaskUsage
import org.json.JSONObject

class LogSnagSignalsTest {
    private class Recorder(var accept: (path: String) -> Boolean = { true }) {
        val sent = mutableListOf<Triple<String, String, JSONObject>>()
        fun signals(track: String) = LogSnagSignals("aqualog", track) { method, path, body ->
            sent += Triple(method, path, body)
            accept(path)
        }
    }

    @Test
    fun `a review request logs to the reviews channel, notifies and adds one to its counter`() {
        val recorder = Recorder()
        recorder.signals("production").record(logSnagSignal(ProductEvent.ReviewRequested)!!)

        val (logMethod, logPath, log) = recorder.sent[0]
        assertEquals("POST" to "log", logMethod to logPath)
        assertEquals("reviews", log.getString("channel"))
        assertTrue(log.getBoolean("notify"))
        val (insightMethod, insightPath, insight) = recorder.sent[1]
        assertEquals("PATCH" to "insight", insightMethod to insightPath)
        assertEquals("Demandes d’avis", insight.getString("title"))
        assertEquals(1, insight.getJSONObject("value").getInt("\$inc"))
        assertEquals(setOf("project", "title", "icon", "value"), insight.keys().asSequence().toSet())
    }

    @Test
    fun `internal and alpha builds count with production, told apart only by their release channel`() {
        for (track in listOf("internal", "alpha")) {
            val recorder = Recorder()
            recorder.signals(track).record(logSnagSignal(ProductEvent.ReviewRequested)!!)
            recorder.signals(track).installed()

            assertTrue(recorder.sent.first { it.second == "log" }.third.getBoolean("notify"))
            assertEquals(
                listOf("Demandes d’avis", "Installations"),
                recorder.sent.filter { it.second == "insight" }.map { it.third.getString("title") },
            )
            assertEquals(track, recorder.sent.first { it.second == "log" }.third.getJSONObject("tags").getString("release-channel"))
        }
    }

    @Test
    fun `new Sessions, Tâches, invitations, exports and paywalls reach the activity channel, not edits or skips`() {
        val counters = listOf(
            ProductEvent.Onboarding(OnboardingMilestone.COMPLETED),
            ProductEvent.FirstSessionSaved,
            ProductEvent.SessionSaved(SessionUsage.CREATED),
            ProductEvent.TaskUsed(TaskUsage.CREATED),
            ProductEvent.TaskUsed(TaskUsage.COMPLETED),
            ProductEvent.ExportCompleted,
            ProductEvent.InvitationShown,
            ProductEvent.InvitationAccepted,
            ProductEvent.PaywallViewed(PaywallSource.PRO_FEATURE),
        ).map { logSnagSignal(it)!! }
        assertTrue(counters.all { it.channel == "activity" && !it.notify })
        assertEquals(counters.size, counters.map { it.counter }.toSet().size)
        assertEquals(mapOf("source" to "pro-feature"), counters.last().tags)

        for (silent in listOf(
            ProductEvent.Onboarding(OnboardingMilestone.STARTED),
            ProductEvent.SessionSaved(SessionUsage.EDITED),
            ProductEvent.TaskUsed(TaskUsage.SKIPPED),
            ProductEvent.TaskUsed(TaskUsage.POSTPONED),
            ProductEvent.GraphViewed(GraphPeriod.DAYS_30),
            ProductEvent.PurchaseConfirmed(ProProduct.ANNUAL),
        )) assertNull(logSnagSignal(silent), silent.toString())
    }

    @Test
    fun `the relay sends only the events LogSnag hears of`() {
        val recorder = Recorder()
        val telemetry = LogSnagProductTelemetry(recorder.signals("production"), executor = { it.run() })
        telemetry.record(ProductEvent.SessionSaved(SessionUsage.EDITED))
        telemetry.record(ProductEvent.SessionSaved(SessionUsage.CREATED))

        assertEquals(listOf("Session enregistrée"), recorder.sent.filter { it.second == "log" }.map { it.third.getString("event") })
        val tags = recorder.sent.first().third.getJSONObject("tags")
        assertEquals(setOf("release-channel"), tags.keys().asSequence().toSet())
    }

    @Test
    fun `an installation is logged only once its counter accepted it`() {
        val recorder = Recorder(accept = { it != "insight" })
        assertFalse(recorder.signals("production").installed())
        assertEquals(listOf("insight"), recorder.sent.map { it.second })

        recorder.accept = { true }
        assertTrue(recorder.signals("production").installed())
        val log = recorder.sent.last().third
        assertEquals("installs", log.getString("channel"))
        assertEquals(setOf("project", "channel", "event", "icon", "notify", "tags"), log.keys().asSequence().toSet())
        assertEquals(setOf("release-channel"), log.getJSONObject("tags").keys().asSequence().toSet())
    }

    private class Preferences(var value: String? = null) {
        fun counter(freshInstall: Boolean) = InstallCounter({ value }, { value = it }, { freshInstall })
    }

    @Test
    fun `a fresh install counts once, retrying until LogSnag accepts`() {
        val preferences = Preferences()
        var attempts = 0
        preferences.counter(freshInstall = true).run { attempts++; false }
        preferences.counter(freshInstall = false).run { attempts++; true }
        preferences.counter(freshInstall = false).run { attempts++; true }

        assertEquals(2, attempts)
        assertEquals("done", preferences.value)
    }

    @Test
    fun `an update from a version without the counter is not an installation`() {
        val preferences = Preferences()
        preferences.counter(freshInstall = false).run { error("an update must not count") }

        assertEquals("done", preferences.value)
    }
}
