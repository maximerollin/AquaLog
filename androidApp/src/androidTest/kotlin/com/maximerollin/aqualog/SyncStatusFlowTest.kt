package com.maximerollin.aqualog

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.OnboardingPresets
import com.maximerollin.aqualog.shared.SyncFailure
import com.maximerollin.aqualog.shared.SyncFailureCategory
import com.maximerollin.aqualog.shared.SyncLocalDataSource
import com.maximerollin.aqualog.shared.VolumeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncStatusFlowTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun localAquariumCreation_finishesImmediatelyAndShowsNoSyncStatus() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        (context.applicationContext as TestAquaLogApplication).resetRepository()
        val scenario = ActivityScenario.launch(MainActivity::class.java)

        composeRule.clickWhenShown("Get started")
        composeRule.clickWhenShown("Continue to Aquarium")
        composeRule.onNodeWithTag("aquarium-name").performTextInput("Amazonien")
        composeRule.onNodeWithTag("aquarium-volume").performTextInput("120")
        composeRule.clickWhenShown("Continue to Parameters")
        composeRule.clickWhenShown("Try a mini Session")
        composeRule.clickWhenShown("See Free and Pro")
        composeRule.clickWhenShown("Continue for free")

        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodes(hasLabel("Measure")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasLabel("Measure")).assertIsDisplayed()
        composeRule.onNode(hasLabel("More")).performClick()
        // No account: nothing will be sent, so More says local-only and no synchronization status.
        waitForSettingsText("Local-only")
        composeRule.onNodeWithText("Local-only").assertIsDisplayed()
        composeRule.onAllNodes(hasText("○ Sync pending")).assertCountEquals(0)
        scenario.close()
    }

    @Test
    fun failedSync_keepsLocalAquariumVisible_explainsFailure_andAllowsManualRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val application = context.applicationContext as TestAquaLogApplication
        application.resetRepository()
        val syncLocalData = application.aquariumRepository as SyncLocalDataSource
        runBlocking {
            application.aquariumRepository.createConfiguredAquarium(
                "Offline Aquarium",
                120.0,
                VolumeUnit.LITERS,
                AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
            val operationIds = syncLocalData.pendingSyncBatch().operations.map { it.id }
            syncLocalData.recordSyncFailure(
                operationIds,
                SyncFailure(SyncFailureCategory.NETWORK, "Connection timed out"),
                nextRetryAtEpochMillis = Long.MAX_VALUE,
                expectedGeneration = syncLocalData.syncGeneration(),
            )
        }
        val scenario = ActivityScenario.launch(MainActivity::class.java)

        composeRule.onNodeWithText("Offline Aquarium").assertIsDisplayed()
        composeRule.onNodeWithText("Sync unavailable").assertIsDisplayed()
        composeRule.onNodeWithText("Network connection failed. Your local data remains available.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Connection timed out").assertIsDisplayed()
        composeRule.onNodeWithText("Retry sync").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodes(hasText("Retry sync")).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNode(hasLabel("More")).performClick()
        waitForSettingsText("Local-only")

        scenario.close()
    }

    // The settings list is lazy: the status line exists only once it is scrolled into composition.
    private fun waitForSettingsText(text: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithTag("settings-list").performScrollToNode(hasText(text)) }.isSuccess
        }
    }
}
