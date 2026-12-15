package com.maximerollin.aqualog

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.DirectoryAquariumPhotoStore
import com.maximerollin.aqualog.shared.MaintenanceActionInput
import com.maximerollin.aqualog.shared.MaintenanceActionType
import com.maximerollin.aqualog.shared.OnboardingPresets
import com.maximerollin.aqualog.shared.RapidSessionInput
import com.maximerollin.aqualog.shared.RoomAquariumRepository
import com.maximerollin.aqualog.shared.SyncCoordinator
import com.maximerollin.aqualog.shared.SyncRunResult
import com.maximerollin.aqualog.shared.SyncSession
import com.maximerollin.aqualog.shared.SyncSessionProvider
import com.maximerollin.aqualog.shared.TaskDate
import com.maximerollin.aqualog.shared.TaskInput
import com.maximerollin.aqualog.shared.TaskRecurrence
import com.maximerollin.aqualog.shared.TaskResolution
import com.maximerollin.aqualog.shared.TaskResolutionInput
import com.maximerollin.aqualog.shared.TimelineFilter
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.createAndroidDatabaseBuilder
import com.maximerollin.aqualog.shared.createAquaLogDatabase
import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SupabaseTwoDeviceSyncTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun productionAdapter_syncsTwoRoomStores_andRendersDownloadedSessionInChronology() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString()
        val authenticated = signUp(
            configuration,
            email = "android-sync-$suffix@example.com",
            password = "Aq!$suffix",
        )
        val firstDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "sync-first-$suffix.db"))
        val secondDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "sync-second-$suffix.db"))
        val first = RoomAquariumRepository(firstDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis)
        val second = RoomAquariumRepository(secondDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis)
        val provider = object : SyncSessionProvider {
            override suspend fun currentSession() = authenticated
        }

        runBlocking {
            val setup = first.createConfiguredAquarium(
                "Android integration", 90.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
            val temperature = setup.parameters.first { it.isActive }
            first.saveRapidSession(
                RapidSessionInput(
                    setup.aquarium.id,
                    System.currentTimeMillis(),
                    "android-supabase-$suffix",
                    mapOf(temperature.id to "24.5"),
                    listOf(MaintenanceActionInput(MaintenanceActionType.WATER_CHANGE, "20", "%")),
                    observation = "Downloaded from first installation",
                ),
            )
            assertTrue(SyncCoordinator(first, SupabaseSyncBackend(configuration), provider).runOnce() is SyncRunResult.Synchronized)
            assertTrue(SyncCoordinator(second, SupabaseSyncBackend(configuration), provider).runOnce() is SyncRunResult.Synchronized)
        }

        val application = context.applicationContext as TestAquaLogApplication
        application.installRepository(second, secondDatabase)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        composeRule.onNode(hasLabel("History")).performClick()
        composeRule.onNodeWithText("Chronology").assertIsDisplayed()
        composeRule.onNode(
            hasContentDescription("Open Session details") and hasStateDescriptionContaining("24.5") and hasClickAction(),
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Water change · 20 %").assertIsDisplayed()
        composeRule.onNodeWithText("Downloaded from first installation").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Open Session details").performClick()
        // On Session details, the note is a row: its kind, then the note, one node.
        val observation = hasText("Observation") and hasText("Downloaded from first installation")
        composeRule.onNodeWithTag("session-details-list").performScrollToNode(observation)
        composeRule.onNode(observation).assertIsDisplayed()
        scenario.close()
        firstDatabase.close()
        secondDatabase.close()
    }

    @Test
    fun productionAdapter_syncsAnAquariumPhotoToASecondDevice() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString()
        val authenticated = signUp(
            configuration,
            email = "android-photo-$suffix@example.com",
            password = "Aq!$suffix",
        )
        val firstDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "photo-first-$suffix.db"))
        val secondDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "photo-second-$suffix.db"))
        val firstStore = DirectoryAquariumPhotoStore(File(context.cacheDir, "photo-first-$suffix"))
        val secondStore = DirectoryAquariumPhotoStore(File(context.cacheDir, "photo-second-$suffix"))
        val first = RoomAquariumRepository(
            firstDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis, photoStore = firstStore,
        )
        val second = RoomAquariumRepository(
            secondDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis, photoStore = secondStore,
        )
        val provider = object : SyncSessionProvider {
            override suspend fun currentSession() = authenticated
        }
        val backend = SupabaseSyncBackend(configuration)
        val firstCoordinator = SyncCoordinator(first, backend, provider, photoStore = firstStore)
        val secondCoordinator = SyncCoordinator(second, backend, provider, photoStore = secondStore)
        val jpeg = ByteArrayOutputStream().also {
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it)
        }.toByteArray()

        runBlocking {
            val aquarium = first.createConfiguredAquarium(
                "Android photo", 90.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            ).aquarium
            first.setAquariumPhoto(aquarium.id, jpeg)
            firstCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            secondCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            val photoId = second.loadSetup(aquarium.id)!!.aquarium.photoId!!
            assertArrayEquals(jpeg, second.readAquariumPhoto(photoId))

            first.setAquariumPhoto(aquarium.id, null)
            firstCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            secondCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            assertNull(second.loadSetup(aquarium.id)!!.aquarium.photoId)
            assertNull(backend.downloadAquariumPhoto(authenticated, aquarium.id))
        }
        firstDatabase.close()
        secondDatabase.close()
    }

    @Test
    fun productionAdapter_syncsInhabitantsToASecondDevice() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString()
        val authenticated = signUp(
            configuration,
            email = "android-inhabitants-$suffix@example.com",
            password = "Aq!$suffix",
        )
        val firstDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "inhabitants-first-$suffix.db"))
        val secondDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "inhabitants-second-$suffix.db"))
        val first = RoomAquariumRepository(firstDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis)
        val second = RoomAquariumRepository(secondDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis)
        val provider = object : SyncSessionProvider {
            override suspend fun currentSession() = authenticated
        }
        val backend = SupabaseSyncBackend(configuration)
        val firstCoordinator = SyncCoordinator(first, backend, provider)
        val secondCoordinator = SyncCoordinator(second, backend, provider)

        runBlocking {
            val aquarium = first.createConfiguredAquarium(
                "Android inhabitants", 90.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            ).aquarium
            val neons = first.addInhabitant(aquarium.id, "neon", null, DrawingFamily.TETRA, 6)
            firstCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            secondCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            assertEquals(listOf(neons), second.observeInhabitants(aquarium.id).first())

            first.removeInhabitants(neons.id, 2)
            firstCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            secondCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            assertEquals(listOf(4), second.observeInhabitants(aquarium.id).first().map { it.count })
            val history = second.observeInhabitantHistory(aquarium.id).first()
            assertEquals(1, history.count { it.removedAtEpochMillis != null })
            assertEquals(first.observeInhabitantHistory(aquarium.id).first().toSet(), history.toSet())
        }
        firstDatabase.close()
        secondDatabase.close()
    }

    @Test
    fun productionAdapter_syncsTasksToASecondDevice() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString()
        val authenticated = signUp(configuration, email = "android-tasks-$suffix@example.com", password = "Aq!$suffix")
        val firstDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "tasks-first-$suffix.db"))
        val secondDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "tasks-second-$suffix.db"))
        val first = RoomAquariumRepository(firstDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis)
        val second = RoomAquariumRepository(secondDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis)
        val provider = object : SyncSessionProvider {
            override suspend fun currentSession() = authenticated
        }
        val backend = SupabaseSyncBackend(configuration)
        val firstCoordinator = SyncCoordinator(first, backend, provider)
        val secondCoordinator = SyncCoordinator(second, backend, provider)
        suspend fun synchronizeBoth() = repeat(2) {
            firstCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            secondCoordinator.runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
        }

        runBlocking {
            val aquarium = first.createConfiguredAquarium(
                "Android tasks", 90.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            ).aquarium
            val created = first.createTask(
                TaskInput(
                    aquarium.id, "Water change", TaskRecurrence.WEEKLY, TaskDate(2027, 1, 10), 18 * 60 + 30, "Europe/Paris",
                    MaintenanceActionType.WATER_CHANGE,
                ),
            )
            synchronizeBoth()
            // The server names the author: the second device gets the Occurrence created by this account.
            assertEquals(
                listOf(created.occurrence.copy(createdBy = authenticated.accountId)),
                second.observePendingTaskOccurrences().first(),
            )

            // Resolved on both before they synchronize: one next Occurrence, the same row on each.
            val completed = TaskResolutionInput(created.occurrence.id, TaskResolution.COMPLETED, 1_800_000_000_000L)
            first.resolveTaskOccurrence(completed)
            second.resolveTaskOccurrence(completed)
            synchronizeBoth()
            val pending = first.observePendingTaskOccurrences().first()
            assertEquals(listOf(TaskDate(2027, 1, 17)), pending.map { it.dueDate })
            assertEquals(pending, second.observePendingTaskOccurrences().first())
            assertEquals(listOf(created.occurrence.id), second.observeResolvedTaskOccurrences().first().map { it.id })

            second.deleteTask(created.task.id)
            synchronizeBoth()
            assertTrue(first.observePendingTaskOccurrences().first().isEmpty())
            assertEquals(listOf(created.occurrence.id), first.observeResolvedTaskOccurrences().first().map { it.id })
        }
        firstDatabase.close()
        secondDatabase.close()
    }

    @Test
    fun productionAdapter_drainsALongOfflineQueue_whoseFirstBatchHoldsASessionDeletedSince() {
        val configuration = SupabaseConfiguration.fromBuildConfig()
        assumeTrue("Local Supabase URL and anon key are required", configuration.isConfigured)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString()
        val authenticated = signUp(configuration, email = "android-queue-$suffix@example.com", password = "Aq!$suffix")
        val firstDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "queue-first-$suffix.db"))
        val secondDatabase = createAquaLogDatabase(createAndroidDatabaseBuilder(context, "queue-second-$suffix.db"))
        val first = RoomAquariumRepository(firstDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis)
        val second = RoomAquariumRepository(secondDatabase, { UUID.randomUUID().toString() }, System::currentTimeMillis)
        val provider = object : SyncSessionProvider {
            override suspend fun currentSession() = authenticated
        }
        val backend = SupabaseSyncBackend(configuration)

        runBlocking {
            val setup = first.createConfiguredAquarium(
                "Android queue", 90.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
            val temperature = setup.parameters.first { it.isActive }
            // More than one batch of 100 operations, recorded before any account exists.
            val sessions = (0 until 70).map { index ->
                first.saveRapidSession(
                    RapidSessionInput(
                        setup.aquarium.id, 1_700_000_000_000L + index * 86_400_000L, "queue-$suffix-$index",
                        mapOf(temperature.id to "24.5"), emptyList(),
                    ),
                )
            }
            // Its upsert sits in the first batch, its delete far behind: the push used to fail on it forever.
            first.deleteSession(sessions.first().session.id)

            SyncCoordinator(first, backend, provider).runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            SyncCoordinator(second, backend, provider).runOnce().let { assertTrue(it.toString(), it is SyncRunResult.Synchronized) }
            val downloaded = second.observeTimeline(TimelineFilter()).first().map { it.session.id }.toSet()
            assertEquals(sessions.drop(1).map { it.session.id }.toSet(), downloaded)
        }
        firstDatabase.close()
        secondDatabase.close()
    }

    private fun signUp(configuration: SupabaseConfiguration, email: String, password: String): SyncSession {
        val connection = URL("${configuration.projectUrl}/auth/v1/signup").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.setRequestProperty("apikey", configuration.anonymousKey)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true
            connection.outputStream.use {
                it.write(JSONObject().put("email", email).put("password", password).toString().toByteArray())
            }
            val response = (if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream)
                .bufferedReader().use { it.readText() }
            check(connection.responseCode in 200..299) { "Local Supabase signup failed: HTTP ${connection.responseCode}" }
            val json = JSONObject(response)
            SyncSession(json.getJSONObject("user").getString("id"), json.getString("access_token"))
        } finally {
            connection.disconnect()
        }
    }
}
