package com.maximerollin.aqualog

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maximerollin.aqualog.shared.ActivityKind
import com.maximerollin.aqualog.shared.ActivityPush
import com.maximerollin.aqualog.shared.AquariumCreationAccess
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.LIFETIME_PRO_PRODUCT_ID
import com.maximerollin.aqualog.shared.OnboardingPresets
import com.maximerollin.aqualog.shared.ProEntitlement
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.parseActivityPush
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What another participant did reaches this phone as a notification that opens its Aquarium (#102). */
@RunWith(AndroidJUnit4::class)
class ActivityNotificationTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val posted = mutableListOf<Int>()

    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @After
    fun clear() {
        posted.forEach(notifications::cancel)
    }

    @Test
    fun eachActivity_isWrittenInThePhonesLanguage() {
        fun notified(vararg data: Pair<String, String>): Pair<String, String> {
            val push = checkNotNull(parseActivityPush(mapOf("type" to "activity", "aquarium_id" to "a", "aquarium_name" to "Nano 30") + data))
            val notification = post(push).notification
            return notification.extras.getString(Notification.EXTRA_TITLE).orEmpty() to
                notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        }

        assertEquals(
            "Nano 30" to "Camille added Neon tetra × 12",
            notified("kind" to "inhabitants_added", "actor_name" to "Camille", "activities" to "1", "species_id" to "neon", "animals" to "12"),
        )
        assertEquals(
            "Nano 30" to "Camille removed Bob × 1",
            notified("kind" to "inhabitants_removed", "actor_name" to "Camille", "activities" to "1", "custom_name" to "Bob", "animals" to "1"),
        )
        assertEquals(
            "Nano 30" to "Camille completed “Clean the filter”",
            notified("kind" to "task", "actor_name" to "Camille", "activities" to "1", "task_title" to "Clean the filter"),
        )
        // Grouped by the server: no details, a count. A participant without a name stays anonymous.
        assertEquals(
            "Nano 30" to context.resources.getQuantityString(R.plurals.activity_sessions, 3, "A participant", 3),
            notified("kind" to "session", "activities" to "3"),
        )
        assertEquals(
            "“Nano 30” has no owner" to "Open Aquagenda to recover it.",
            notified("kind" to "recovery", "activities" to "1"),
        )
    }

    @Test
    fun tappingTheNotification_opensItsAquarium() {
        val application = context.applicationContext as TestAquaLogApplication
        application.resetRepository()
        val nanoId = runBlocking {
            val repository = application.aquariumRepository
            val aqua = repository.createConfiguredAquarium(
                name = "Aqua 120", volume = 120.0, volumeUnit = VolumeUnit.LITERS,
                profile = AquariumProfile.ESTABLISHED, parameters = OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
            val nano = repository.createConfiguredAquarium(
                name = "Nano 30", volume = 30.0, volumeUnit = VolumeUnit.LITERS,
                profile = AquariumProfile.ESTABLISHED, parameters = OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
                access = AquariumCreationAccess.PRO,
            )
            repository.selectAquarium(aqua.aquarium.id)
            nano.aquarium.id
        }
        application.grantPro(ProEntitlement(LIFETIME_PRO_PRODUCT_ID, null))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var activity: MainActivity? = null
        try {
            waitForText("Aqua 120")
            val notification = post(ActivityPush(ActivityKind.SESSION, nanoId, "Nano 30", "Camille", activities = 1))

            notification.notification.contentIntent.send()

            waitForText("Nano 30")
            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodes(hasText("Aqua 120")).fetchSemanticsNodes().isEmpty()
            }
        } finally {
            // The handled intent was cleared with setIntent, so the scenario no longer recognises the activity.
            scenario.onActivity { activity = it; it.finish() }
            composeRule.waitUntil(timeoutMillis = 10_000) { activity?.isDestroyed == true }
        }
    }

    private fun post(push: ActivityPush): StatusBarNotification {
        val id = activityNotificationId(push)
        posted += id
        runBlocking { postActivityNotification(context, push) }
        // The system posts notifications asynchronously.
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            notifications.activeNotifications.firstOrNull { it.id == id }?.let { return it }
            Thread.sleep(100)
        }
        error("The activity notification was not shown")
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
