package com.maximerollin.aqualog

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import com.maximerollin.aqualog.shared.TaskDate
import com.maximerollin.aqualog.shared.TechnicalComponent
import com.maximerollin.aqualog.shared.TechnicalFailure
import com.maximerollin.aqualog.shared.TechnicalFailureKind
import com.maximerollin.aqualog.shared.TaskOccurrence
import com.maximerollin.aqualog.shared.assistance.weeklySeries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.maximerollin.aqualog.widget.updateAllWidgets
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class AndroidTaskReminderScheduler(
    private val context: Context,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : TaskReminderScheduler {
    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val preferences = context.getSharedPreferences(REMINDER_PREFERENCES, Context.MODE_PRIVATE)

    override fun schedule(occurrence: TaskOccurrence) {
        if (occurrence.resolution != null) return
        val alarmAt = occurrence.alarmEpochMillis()
        val now = nowMillis()
        // A late reminder is shown once (the device may have been off at its time), not at every reconcile.
        if (alarmAt <= now && occurrence.id in preferences.ids(KEY_SHOWN)) return
        val triggerAt = maxOf(alarmAt, now + MINIMUM_DELAY_MILLIS)
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerAt,
            pendingIntent(occurrence.id, occurrence.title),
        )
    }

    override fun cancel(occurrenceId: String) {
        alarmManager.cancel(pendingIntent(occurrenceId, ""))
    }

    /**
     * Also cancels the alarms of Occurrences that are gone: resolved elsewhere, deleted, or removed with the local copy.
     * A reminder already shown for one goes too: a Tâche another participant did has nothing left to do here.
     */
    override fun reconcile(occurrences: List<TaskOccurrence>) {
        val pending = occurrences.mapTo(mutableSetOf(), TaskOccurrence::id)
        val notifications = context.getSystemService(NotificationManager::class.java)
        (preferences.ids(KEY_SCHEDULED) - pending).forEach { occurrenceId ->
            cancel(occurrenceId)
            notifications.cancel(reminderNotificationId(occurrenceId))
        }
        preferences.edit()
            .putStringSet(KEY_SCHEDULED, pending)
            .putStringSet(KEY_SHOWN, preferences.ids(KEY_SHOWN) intersect pending)
            .apply()
        occurrences.forEach(::schedule)
    }

    override fun scheduleDueTests(at: TaskDate?) {
        val intent = PendingIntent.getBroadcast(
            context,
            DUE_TESTS_REQUEST_CODE,
            Intent(context, DueTestReminderReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val triggerAt = at?.let { nextDueTestReminder(listOf(it), ZoneId.systemDefault(), nowMillis()) }
        if (triggerAt == null) {
            alarmManager.cancel(intent)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
        }
    }

    override fun scheduleWeeklySummary() {
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            nextSundaySummary(nowMillis(), ZoneId.systemDefault()),
            PendingIntent.getBroadcast(
                context,
                WEEKLY_SUMMARY_REQUEST_CODE,
                Intent(context, WeeklySummaryReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
    }

    override fun isBatteryOptimizationActive(): Boolean {
        val powerManager = context.getSystemService(PowerManager::class.java)
        return !powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    private fun pendingIntent(occurrenceId: String, title: String): PendingIntent {
        val intent = Intent(context, TaskReminderReceiver::class.java)
            .setAction("${context.packageName}.TASK_REMINDER.$occurrenceId")
            .putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
            .putExtra(EXTRA_TASK_TITLE, title)
        return PendingIntent.getBroadcast(
            context,
            occurrenceId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun TaskOccurrence.alarmEpochMillis(): Long {
        val date = LocalDate.of(dueDate.year, dueDate.month, dueDate.day)
        val time = minuteOfDay?.let { LocalTime.of(it / 60, it % 60) } ?: LocalTime.of(9, 0)
        return date.atTime(time).atZone(ZoneId.of(timeZoneId)).toInstant().toEpochMilli()
    }

    companion object {
        internal const val EXTRA_OCCURRENCE_ID = "occurrence-id"
        internal const val EXTRA_TASK_TITLE = "task-title"
        private const val MINIMUM_DELAY_MILLIS = 1_000L
        internal const val REMINDER_PREFERENCES = "task-reminders"
        private const val KEY_SCHEDULED = "scheduled-occurrences"
        internal const val KEY_SHOWN = "shown-occurrences"
        private const val DUE_TESTS_REQUEST_CODE = 0x7e57
        private const val WEEKLY_SUMMARY_REQUEST_CODE = 0xb11a
    }
}

class TaskReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (cannotNotify(context)) return
        val title = intent.getStringExtra(AndroidTaskReminderScheduler.EXTRA_TASK_TITLE).orEmpty()
        val occurrenceId = intent.getStringExtra(AndroidTaskReminderScheduler.EXTRA_OCCURRENCE_ID) ?: return
        val notificationId = reminderNotificationId(occurrenceId)
        postReminder(
            context,
            ReminderChannel.TASKS,
            notificationId,
            title,
            context.getString(R.string.task_notification_text),
            actions = listOf(
                taskAction(context, TaskNotificationActionReceiver.ACTION_DONE, occurrenceId, R.string.task_notification_done),
                taskAction(context, TaskNotificationActionReceiver.ACTION_TOMORROW, occurrenceId, R.string.task_notification_later),
            ),
        )
        val preferences = context.getSharedPreferences(
            AndroidTaskReminderScheduler.REMINDER_PREFERENCES,
            Context.MODE_PRIVATE,
        )
        preferences.edit()
            .putStringSet(
                AndroidTaskReminderScheduler.KEY_SHOWN,
                preferences.ids(AndroidTaskReminderScheduler.KEY_SHOWN) + occurrenceId,
            )
            .apply()
    }
}

/** The notification of the reminder of [occurrenceId]: one per Occurrence. */
internal fun reminderNotificationId(occurrenceId: String): Int = occurrenceId.hashCode()

/** A copy: the set SharedPreferences returns must not be modified. */
private fun android.content.SharedPreferences.ids(key: String): Set<String> =
    getStringSet(key, null)?.toSet().orEmpty()

private fun cannotNotify(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

private fun AquaLogApplication.recordBackgroundFailure() =
    crashReporter.record(TechnicalFailure(TechnicalFailureKind.NON_FATAL, TechnicalComponent.DATABASE))

private fun localToday(): TaskDate = LocalDate.now().let { TaskDate(it.year, it.monthValue, it.dayOfMonth) }

/** Each kind of notification has its own channel, so one can be silenced without the others. */
private enum class ReminderChannel(val id: String, val nameRes: Int) {
    TASKS("task-reminders", R.string.task_notification_channel),
    DUE_TESTS("due-tests", R.string.due_tests_notification_channel),
    WEEKLY_SUMMARY("weekly-summary", R.string.weekly_summary_notification_channel),
}

/** Posts on [channel] in the app's colour, with the time it arrived and its [actions]; tapping opens the app. */
private fun postReminder(
    context: Context,
    channel: ReminderChannel,
    notificationId: Int,
    title: String,
    text: String,
    actions: List<android.app.Notification.Action> = emptyList(),
) {
    val notifications = context.getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        notifications.createNotificationChannel(
            NotificationChannel(channel.id, context.getString(channel.nameRes), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }
    val openApp = PendingIntent.getActivity(
        context,
        notificationId,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        android.app.Notification.Builder(context, channel.id)
    } else {
        @Suppress("DEPRECATION")
        android.app.Notification.Builder(context)
    }.setSmallIcon(notificationIcon())
        .setColor(context.getColor(R.color.notification_accent))
        // Since Android 7 the time is hidden unless asked for.
        .setShowWhen(true)
        .setWhen(System.currentTimeMillis())
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(android.app.Notification.BigTextStyle().bigText(text))
        .setContentIntent(openApp)
        .setAutoCancel(true)
        .apply { actions.forEach(::addAction) }
        .build()
    notifications.notify(notificationId, notification)
}

/** A button of a Tâche reminder, handled without opening the app by [TaskNotificationActionReceiver]. */
private fun taskAction(context: Context, action: String, occurrenceId: String, label: Int): android.app.Notification.Action {
    val intent = Intent(context, TaskNotificationActionReceiver::class.java)
        .setAction(action)
        // One PendingIntent per Occurrence and button: the data keeps them apart.
        .setData(android.net.Uri.fromParts("aquagenda-task", occurrenceId, action))
        .putExtra(AndroidTaskReminderScheduler.EXTRA_OCCURRENCE_ID, occurrenceId)
    val pending = PendingIntent.getBroadcast(
        context,
        occurrenceId.hashCode(),
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    return android.app.Notification.Action.Builder(null, context.getString(label), pending).build()
}

/**
 * « Fait » and « Demain » on a Tâche reminder: ticks it the way the home and the widget do (a linked Tâche records its
 * action with the usual quantity), or moves it to tomorrow at the same time. The notification goes either way: a
 * Tâche already resolved elsewhere has nothing left to do.
 */
class TaskNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val application = context.applicationContext as? AquaLogApplication ?: return
        val occurrenceId = intent.getStringExtra(AndroidTaskReminderScheduler.EXTRA_OCCURRENCE_ID) ?: return
        val action = intent.action
        if (action != ACTION_DONE && action != ACTION_TOMORROW) return
        context.getSystemService(NotificationManager::class.java).cancel(reminderNotificationId(occurrenceId))
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val occurrence = application.aquariumRepository.observePendingTaskOccurrences().first()
                    .firstOrNull { it.id == occurrenceId }
                if (occurrence != null) {
                    val completer = application.taskCompleter()
                    if (action == ACTION_DONE) completer.complete(occurrence) else completer.postponeOneDay(occurrence)
                    updateAllWidgets(context)
                }
            } catch (failure: Exception) {
                application.recordBackgroundFailure()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        internal const val ACTION_DONE = "com.maximerollin.aqualog.TASK_DONE"
        internal const val ACTION_TOMORROW = "com.maximerollin.aqualog.TASK_TOMORROW"
    }
}

/** The Tâche completer of the home, for what runs outside it: widgets and notification buttons. */
internal fun AquaLogApplication.taskCompleter() = TaskCompleter(
    repository = aquariumRepository,
    scheduler = taskReminderScheduler,
    recordEvent = { event -> runCatching { productTelemetry.record(event) } },
    now = currentTimeMillis,
    today = {
        java.time.Instant.ofEpochMilli(currentTimeMillis()).atZone(ZoneId.of(currentTimeZoneId())).toLocalDate()
            .let { TaskDate(it.year, it.monthValue, it.dayOfMonth) }
    },
    newId = { java.util.UUID.randomUUID().toString() },
)

/**
 * realme UI and ColorOS draw the small icon in its own colours, so there it is the app icon. Stock Android and
 * the others draw it as a one-colour silhouette on the app's teal, where only the fish reads.
 */
/** The small icon of every notification the app posts. */
internal fun notificationIcon(): Int =
    if (Build.MANUFACTURER.lowercase() in FULL_COLOUR_ICON_MANUFACTURERS) R.mipmap.ic_launcher_round else R.drawable.ic_notification

private val FULL_COLOUR_ICON_MANUFACTURERS = setOf("realme", "oppo")

private const val DUE_TESTS_NOTIFICATION_ID = 0x7e57
private const val WEEKLY_SUMMARY_NOTIFICATION_ID = 0xb11a

/** Fires at 09:00 while tests are due: lists them across Aquariums, then schedules the next reminder. */
class DueTestReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val application = context.applicationContext as? AquaLogApplication ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val summary = application.aquariumRepository.dueTestSummary(localToday(), ZoneId.systemDefault().id)
                // Without the permission nothing is shown, but the next reminder is still scheduled: the chain
                // must survive until the permission is granted.
                if (summary.dueToday.isNotEmpty() && !cannotNotify(context)) {
                    postReminder(
                        context,
                        ReminderChannel.DUE_TESTS,
                        DUE_TESTS_NOTIFICATION_ID,
                        context.getString(R.string.due_tests_notification_title),
                        dueTestsLabels(summary.dueToday),
                    )
                }
                application.taskReminderScheduler.scheduleDueTests(summary.nextDueDate)
            } catch (failure: Exception) {
                application.recordBackgroundFailure()
            } finally {
                pending.finish()
            }
        }
    }
}

/** Fires Sunday 19:00: one summary for every Aquarium in free text only (Pro is not known here), then next Sunday's. */
class WeeklySummaryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val application = context.applicationContext as? AquaLogApplication ?: return
        // Before the permission check, so the weekly chain survives a missing permission.
        application.taskReminderScheduler.scheduleWeeklySummary()
        if (cannotNotify(context)) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val zone = ZoneId.systemDefault()
                val histories = application.aquariumRepository.aquariumHistories(zone.id)
                if (histories.isNotEmpty()) {
                    val series = weeklySeries(histories, localToday(), zone)
                    val text = if (series > 0) {
                        context.resources.getQuantityString(R.plurals.weekly_summary_notification, series, series)
                    } else {
                        context.getString(R.string.weekly_summary_notification_text)
                    }
                    postReminder(
                        context,
                        ReminderChannel.WEEKLY_SUMMARY,
                        WEEKLY_SUMMARY_NOTIFICATION_ID,
                        context.getString(R.string.weekly_summary_notification_ready),
                        text,
                    )
                }
            } catch (failure: Exception) {
                // An imported Tâche with a malformed zone (ZoneId.of throws) must not crash the process every Sunday.
                application.recordBackgroundFailure()
            } finally {
                pending.finish()
            }
        }
    }
}

class TaskRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in SUPPORTED_ACTIONS) return
        val application = context.applicationContext as? AquaLogApplication ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val scheduler = application.taskReminderScheduler
            try {
                scheduler.scheduleWeeklySummary()
                // A malformed imported zone fails reconcile; the due tests are still scheduled after it.
                runCatching { scheduler.reconcile(application.aquariumRepository.observePendingTaskOccurrences().first()) }
                    .onFailure { application.recordBackgroundFailure() }
                scheduler.scheduleDueTests(
                    application.aquariumRepository.dueTestSummary(localToday(), ZoneId.systemDefault().id).nextDueDate,
                )
            } catch (failure: Exception) {
                application.recordBackgroundFailure()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
