package com.maximerollin.aqualog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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
    fun `a production review request logs to the reviews channel and adds one to its counter`() {
        val recorder = Recorder()
        recorder.signals("production").reviewRequested()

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
    fun `internal and alpha builds count apart and never notify`() {
        for (track in listOf("internal", "alpha")) {
            val recorder = Recorder()
            recorder.signals(track).reviewRequested()
            recorder.signals(track).installed()

            assertFalse(recorder.sent.first { it.second == "log" }.third.getBoolean("notify"))
            assertEquals(
                listOf("Test Demandes d’avis", "Test Installations"),
                recorder.sent.filter { it.second == "insight" }.map { it.third.getString("title") },
            )
        }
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
