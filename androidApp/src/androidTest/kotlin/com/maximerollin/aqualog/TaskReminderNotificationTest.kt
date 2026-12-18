package com.maximerollin.aqualog

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maximerollin.aqualog.shared.TaskDate
import com.maximerollin.aqualog.shared.TaskOccurrence
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** A Tâche reminder follows the synchronized Occurrences, even once it is on screen (#101). */
@RunWith(AndroidJUnit4::class)
class TaskReminderNotificationTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val scheduler by lazy { AndroidTaskReminderScheduler(context) }
    private val occurrence = TaskOccurrence(
        id = UUID.randomUUID().toString(), taskId = "task", aquariumId = "aquarium", title = "Clean the filter",
        dueDate = TaskDate(2099, 1, 10), minuteOfDay = 9 * 60, timeZoneId = "Europe/Paris",
        resolution = null, resolvedAtEpochMillis = null,
    )

    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @After
    fun clear() {
        scheduler.reconcile(emptyList())
        notifications.cancel(reminderNotificationId(occurrence.id))
    }

    @Test
    fun aReminderOnScreen_goesOnceAnotherParticipantDidTheTask() {
        scheduler.reconcile(listOf(occurrence))
        // Its alarm goes off (far ahead, so the real one never does during the test): the reminder is shown.
        TaskReminderReceiver().onReceive(
            context,
            Intent(context, TaskReminderReceiver::class.java)
                .putExtra(AndroidTaskReminderScheduler.EXTRA_OCCURRENCE_ID, occurrence.id)
                .putExtra(AndroidTaskReminderScheduler.EXTRA_TASK_TITLE, occurrence.title),
        )
        assertTrue(becomes(shown = true))

        // Still pending after a sync: it stays.
        scheduler.reconcile(listOf(occurrence))
        Thread.sleep(500)
        assertTrue(becomes(shown = true))

        // The next sync brings it resolved on another phone: it is no longer pending here.
        scheduler.reconcile(emptyList())
        assertTrue(becomes(shown = false))
    }

    /** The system posts and removes notifications asynchronously: waits up to five seconds for [shown]. */
    private fun becomes(shown: Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (shown() == shown) return true
            Thread.sleep(100)
        }
        return shown() == shown
    }

    private fun shown() = notifications.activeNotifications.any { it.id == reminderNotificationId(occurrence.id) }
}
