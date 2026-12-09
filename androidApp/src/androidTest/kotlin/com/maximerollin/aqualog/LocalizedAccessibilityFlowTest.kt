package com.maximerollin.aqualog

import com.maximerollin.aqualog.resources.*
import android.app.LocaleManager
import android.app.UiModeManager
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.ImeAction
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.MaintenanceActionInput
import com.maximerollin.aqualog.shared.MaintenanceActionType
import com.maximerollin.aqualog.shared.OnboardingPresets
import com.maximerollin.aqualog.shared.ParameterDefinition
import com.maximerollin.aqualog.shared.RapidSessionInput
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.ui.theme.aquaLogColorScheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalizedAccessibilityFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val localeManager = context.getSystemService(LocaleManager::class.java)
    private val uiModeManager = context.getSystemService(UiModeManager::class.java)

    @Test
    fun restoreAction_keepsItsCompleteVisibleLabel_withGermanLargeText() {
        configure("de", darkLarge = true)
        val application = context.applicationContext as TestAquaLogApplication
        application.resetRepository()
        runBlocking {
            application.aquariumRepository.createConfiguredAquarium(
                "Qualification", 120.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            val localized = localizedContext("de")
            val settings = localized.getString(Res.string.navigation_more)
            awaitText(settings)
            compose.onNode(hasLabel(settings)).performClick()
            val restore = localized.getString(Res.string.restore_from_export)
            scrollSettingsTo(restore)
            compose.onNode(hasText(restore) and hasClickAction()).performScrollTo()
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(restore, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> action(layouts) }
            assertTrue("Restore action must render its text", layouts.isNotEmpty())
            assertFalse("Restore action must not clip its visible label", layouts.any { it.hasVisualOverflow })
            captureAndInspect("restore-complete-de-dark-large.png")
        }
    }

    @Test
    fun selectedMaintenanceChip_exposesA48dpRemoveTarget_andADeselectAction() {
        configure("en", darkLarge = false)
        val application = context.applicationContext as TestAquaLogApplication
        application.resetRepository()
        runBlocking {
            application.aquariumRepository.createConfiguredAquarium(
                "Aqua 120", 120.5, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
                OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
            )
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            val localized = localizedContext("en")
            val measure = localized.getString(Res.string.measure_action)
            awaitText(measure)
            compose.onNode(hasLabel(measure)).performClick()
            val waterChange = localized.getString(Res.string.action_water_change)
            awaitText(waterChange)
            compose.onNodeWithTag("rapid-session-list").performScrollToNode(hasText(waterChange))
            compose.onNodeWithText(waterChange).performClick()
            val remove = localized.getString(Res.string.remove_action, waterChange)
            // No scroll back: tapping a chip closes the keyboard, so the focused first tile does not pull the list back to it.
            val target = compose.onNode(hasContentDescription(remove) and hasClickAction())
            target.assertExists()
            assertMinimumTouchTarget(target.fetchSemanticsNode().touchBoundsInRoot)
            val chipActions = compose.onNodeWithText(waterChange)
                .fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
            assertTrue("the chip must expose a deselect action, had $chipActions", remove in chipActions)
            target.performClick()
            compose.onAllNodes(hasContentDescription(remove)).assertCountEquals(0)
            compose.onNodeWithText(waterChange).assertExists()
        }
    }

    @After
    fun restoreDeviceConfiguration() {
        restoreDisplay()
        (context.applicationContext as TestAquaLogApplication).clockMillis = null
    }

    @Test
    fun savedSessionPlurals_coverZeroOneAndManyInEveryLanguage() {
        listOf("en", "fr", "de", "it", "es").forEach { language ->
            val resources = localizedContext(language)
            val singularMeasurements = resources.getQuantityString(Res.plurals.session_measurement_count, 1, 1)
            val pluralMeasurements = resources.getQuantityString(Res.plurals.session_measurement_count, 2, 2)
            val singularActions = resources.getQuantityString(Res.plurals.session_maintenance_count, 1, 1)
            val pluralActions = resources.getQuantityString(Res.plurals.session_maintenance_count, 2, 2)
            assertFalse("$language measurement forms", singularMeasurements.removePrefix("1 ") == pluralMeasurements.removePrefix("2 "))
            assertFalse("$language maintenance forms", singularActions.removePrefix("1 ") == pluralActions.removePrefix("2 "))
            listOf(0, 1, 2).forEach { count ->
                val measurements = resources.getQuantityString(Res.plurals.session_measurement_count, count, count)
                val actions = resources.getQuantityString(Res.plurals.session_maintenance_count, count, count)
                assertTrue("$language measurements $count", measurements.startsWith(count.toString()))
                assertTrue("$language actions $count", actions.startsWith(count.toString()))
            }
        }
    }

    @Test
    fun activeMaterialColorRoles_meetWcagContrastInLightAndDarkThemes() {
        listOf(false, true).forEach { dark ->
            val scheme = aquaLogColorScheme(dark)
            val mode = if (dark) "dark" else "light"
            listOf(
                "onPrimary/primary" to (scheme.onPrimary to scheme.primary),
                "onPrimaryContainer/primaryContainer" to (scheme.onPrimaryContainer to scheme.primaryContainer),
                "onSecondary/secondary" to (scheme.onSecondary to scheme.secondary),
                "onSecondaryContainer/secondaryContainer" to (scheme.onSecondaryContainer to scheme.secondaryContainer),
                "onTertiary/tertiary" to (scheme.onTertiary to scheme.tertiary),
                "onTertiaryContainer/tertiaryContainer" to (scheme.onTertiaryContainer to scheme.tertiaryContainer),
                "onError/error" to (scheme.onError to scheme.error),
                "onErrorContainer/errorContainer" to (scheme.onErrorContainer to scheme.errorContainer),
                "onSurface/surface" to (scheme.onSurface to scheme.surface),
                "onSurfaceVariant/surfaceVariant" to (scheme.onSurfaceVariant to scheme.surfaceVariant),
                "inverseOnSurface/inverseSurface" to (scheme.inverseOnSurface to scheme.inverseSurface),
                "error/surface" to (scheme.error to scheme.surface),
                "primary/surface" to (scheme.primary to scheme.surface),
            ).forEach { (name, colors) -> assertContrast("$mode $name", colors.first, colors.second, 4.5) }
            listOf(
                "outline/surface" to (scheme.outline to scheme.surface),
            ).forEach { (name, colors) -> assertContrast("$mode $name", colors.first, colors.second, 3.0) }
        }
    }

    @Test
    fun criticalOnboardingScreens_haveLocalizedCaptures_andAccessiblePrimaryActions() {
        val languages = listOf("en", "fr", "de", "it", "es")
        val modes = listOf("light" to UiModeManager.MODE_NIGHT_NO, "dark-large" to UiModeManager.MODE_NIGHT_YES)
        languages.forEach { language ->
            modes.forEach { (mode, nightMode) ->
                localeManager.applicationLocales = LocaleList.forLanguageTags(language)
                uiModeManager.setApplicationNightMode(nightMode)
                setFontScale(if (mode == "dark-large") 1.5f else 1f)
                (context.applicationContext as TestAquaLogApplication).resetRepository()
                ActivityScenario.launch(MainActivity::class.java).use {
                    val localized = localizedContext(language)
                    val welcome = localized.getString(Res.string.welcome_title)
                    val start = localized.getString(Res.string.get_started)
                    awaitText(start)
                    assertCriticalText(welcome)
                    assertEssentialActions(start)
                    captureAndInspect("welcome-$language-$mode.png")

                    compose.onNodeWithText(start).performClick()
                    val profile = localized.getString(Res.string.profile_title)
                    val continueLabel = localized.getString(Res.string.continue_to_aquarium)
                    awaitText(continueLabel)
                    assertCriticalText(profile)
                    val continueAction = compose.onNode(hasText(continueLabel) and hasClickAction())
                    continueAction.assertIsDisplayed()
                    assertEssentialActions(continueLabel)
                    captureAndInspect("profile-$language-$mode.png")

                    compose.onNode(hasText(continueLabel) and hasClickAction()).performClick()
                    val toParameters = localized.getString(Res.string.continue_to_parameters)
                    awaitText(toParameters)
                    compose.onNodeWithTag("aquarium-name").performTextInput("Salon")
                    compose.onNodeWithTag("aquarium-volume").performTextInput("120")
                    // The keyboard slides the bottom action up; a tap during that animation lands where it was.
                    closeSoftKeyboard()
                    assertEssentialActions(toParameters)
                    captureAndInspect("aquarium-$language-$mode.png")

                    compose.onNode(hasText(toParameters) and hasClickAction()).performClick()
                    val toPractice = localized.getString(Res.string.try_mini_session)
                    awaitText(toPractice)
                    assertEssentialActions(toPractice)
                    captureAndInspect("parameters-$language-$mode.png")

                    compose.onNodeWithTag("parameter-row-ph").performScrollTo().performClick()
                    val done = localized.getString(Res.string.range_sheet_done)
                    awaitText(done)
                    compose.onNodeWithTag("range-sheet").assertIsDisplayed()
                    assertEssentialActions(done)
                    captureAndInspect("range-sheet-$language-$mode.png")
                    compose.onNode(hasText(done) and hasClickAction()).performClick()
                    compose.waitUntil(10_000) { compose.onAllNodesWithTag("range-sheet").fetchSemanticsNodes().isEmpty() }

                    compose.onNode(hasText(toPractice) and hasClickAction()).performClick()
                    val toOffer = localized.getString(Res.string.continue_to_offer)
                    awaitText(toOffer)
                    compose.onNodeWithTag("practice-ph").performTextInput("7.2")
                    closeSoftKeyboard()
                    assertEssentialActions(toOffer)
                    captureAndInspect("practice-$language-$mode.png")

                    compose.onNode(hasText(toOffer) and hasClickAction()).performClick()
                    val continueFree = localized.getString(Res.string.continue_for_free)
                    awaitText(continueFree)
                    assertEssentialActions(localized.getString(Res.string.paywall_choose_pro), continueFree)
                    captureAndInspect("offer-$language-$mode.png")
                }
            }
        }
    }

    @Test
    fun configuredCriticalScreens_haveFiveLocaleSmokeCaptures_andDarkLargeCoverage() {
        val configurations = listOf("en", "fr", "de", "it", "es").flatMap { language ->
            listOf(Triple(language, "light", false), Triple(language, "dark-large", true))
        }
        configurations.forEach { (language, mode, darkLarge) ->
            configure(language, darkLarge)
            val application = context.applicationContext as TestAquaLogApplication
            application.resetRepository()
            // The Sunday summary card (Sunday and Monday only) moves « See all »: keep this first-screen check midweek.
            val shift = when (java.time.LocalDate.now().dayOfWeek) {
                java.time.DayOfWeek.SUNDAY -> 3L
                java.time.DayOfWeek.MONDAY -> 2L
                else -> 0L
            }
            application.clockMillis = System.currentTimeMillis() + shift * 86_400_000L
            runBlocking {
                val setup = application.aquariumRepository.createConfiguredAquarium(
                    name = "Aqua 120",
                    volume = 120.5,
                    volumeUnit = VolumeUnit.LITERS,
                    profile = AquariumProfile.ESTABLISHED,
                    parameters = OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED),
                )
                val parameter = setup.parameters.first(ParameterDefinition::isActive)
                application.aquariumRepository.saveRapidSession(
                    RapidSessionInput(
                        aquariumId = setup.aquarium.id,
                        occurredAtEpochMillis = System.currentTimeMillis() - 86_400_000L,
                        idempotencyKey = "localized-$language-$mode",
                        measurementInputs = mapOf(parameter.id to "24.5"),
                        maintenanceActions = listOf(
                            MaintenanceActionInput(MaintenanceActionType.WATER_CHANGE, "20", "%"),
                        ),
                        observation = "OK",
                    ),
                )
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                val localized = localizedContext(language)
                val measure = localized.getString(Res.string.measure_action)
                awaitText(measure)
                assertEssentialActions(
                    measure,
                    localized.getString(Res.string.home_see_all),
                    localized.getString(Res.string.navigation_history),
                    localized.getString(Res.string.navigation_trends),
                    localized.getString(Res.string.navigation_more),
                )
                assertCriticalText("Aqua 120")
                captureAndInspect("home-$language-$mode.png")

                compose.onNode(hasLabel(measure)).performClick()
                val saveSession = localized.getString(Res.string.save_session)
                awaitText(saveSession)
                assertAction(saveSession)
                assertCriticalText(localized.getString(Res.string.measurements_heading))
                assertRapidSessionFocusOrder(
                    "temperature",
                    "ph",
                    "nitrite",
                    "nitrate",
                    "gh",
                    "kh",
                )
                captureAndInspect("rapid-session-$language-$mode.png")
                compose.onNodeWithTag("rapid-session-list").performScrollToIndex(0)
                val cancel = localized.getString(Res.string.cancel)
                awaitText(cancel)
                compose.onNode(hasLabel(cancel)).performClick()

                val tasks = localized.getString(Res.string.home_see_all)
                compose.onNodeWithText(tasks).performClick()
                awaitText(localized.getString(Res.string.tasks_title))
                assertCriticalText(localized.getString(Res.string.tasks_title))
                assertAction(localized.getString(Res.string.new_task))
                assertEssentialActionByTag("tasks-back")
                captureAndInspect("tasks-$language-$mode.png")
                compose.onNode(hasLabel(localized.getString(Res.string.new_task)) and hasClickAction()).performClick()
                awaitText(localized.getString(Res.string.save_task))
                compose.onNode(hasText(localized.getString(Res.string.save_task)) and hasClickAction()).performScrollTo()
                assertAction(localized.getString(Res.string.save_task))
                captureAndInspect("task-sheet-$language-$mode.png")
                compose.onNode(hasText(localized.getString(Res.string.close)) and hasClickAction()).performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasText(localized.getString(Res.string.save_task))).fetchSemanticsNodes().isEmpty()
                }
                compose.onNode(hasLabel(localized.getString(Res.string.back)) and hasClickAction()).performClick()

                compose.onNode(hasLabel(localized.getString(Res.string.navigation_history))).performClick()
                awaitText(localized.getString(Res.string.timeline_title))
                assertCriticalText(localized.getString(Res.string.timeline_title))
                assertEssentialActions(localized.getString(Res.string.timeline_filters))
                captureAndInspect("timeline-$language-$mode.png")
                compose.onNode(hasLabel(localized.getString(Res.string.navigation_trends))).performClick()
                awaitText(localized.getString(Res.string.trends_custom_period))
                assertEssentialActions(localized.getString(Res.string.trends_custom_period))
                // The hero's own button always shows; opening a row adds the exact values title (a plain text).
                assertEssentialActions(localized.getString(Res.string.trends_exact_values))
                compose.onAllNodesWithTag("trend-row")[0].performClick()
                val exactValuesTitle = hasText(localized.getString(Res.string.trends_exact_values)) and !hasClickAction()
                compose.onNodeWithTag("trend-list").performScrollToNode(exactValuesTitle)
                compose.onNode(exactValuesTitle).assertIsDisplayed()
                assertCriticalText(localized.getString(Res.string.trends_exact_values))
                captureAndInspect("trends-$language-$mode.png")

                compose.onNode(hasLabel(localized.getString(Res.string.navigation_more))).performClick()
                // More opens on its Aquarium's water: switch and add are glass chips, edit is the pencil (a content description).
                awaitText(localized.getString(Res.string.home_change_aquarium))
                assertAction(localized.getString(Res.string.home_change_aquarium))
                assertAction(localized.getString(Res.string.add_aquarium))
                scrollAndAssertEssentialAction(localized.getString(Res.string.edit_aquarium))
                captureAndInspect("settings-aquariums-$language-$mode.png")
                // Group labels are shown in capitals.
                scrollSettingsTo(localized.getString(Res.string.more_section_data_account).uppercase())
                scrollSettingsAndAssertEssentialAction(localized.getString(Res.string.export_data))
                scrollSettingsAndAssertEssentialAction(localized.getString(Res.string.restore_from_export))
                captureAndInspect("settings-export-$language-$mode.png")
                scrollSettingsTo(localized.getString(Res.string.account_actions).uppercase())
                captureAndInspect("settings-account-$language-$mode.png")
                scrollSettingsTo(localized.getString(Res.string.feedback_title))
                val sendFeedback = localized.getString(Res.string.send_feedback)
                compose.onNode(hasText(sendFeedback) and hasClickAction()).performScrollTo()
                assertAction(sendFeedback)
                captureAndInspect("settings-feedback-$language-$mode.png")
                compose.onNode(hasText(sendFeedback) and hasClickAction()).performClick()
                awaitText(localized.getString(Res.string.feedback_privacy_explanation))
                assertEssentialActionByTag("submit-feedback")
                assertEssentialActions(localized.getString(Res.string.cancel))
                captureAndInspect("feedback-dialog-$language-$mode.png")
                compose.onNodeWithText(localized.getString(Res.string.cancel)).performClick()

                // In Free, the offer is the Pro banner's « Discover Pro ».
                compose.onNodeWithTag("settings-list").performScrollToNode(
                    hasText(localized.getString(Res.string.more_pro_banner_action)),
                )
                val viewPro = localized.getString(Res.string.more_pro_banner_action)
                assertAction(viewPro)
                compose.onNodeWithText(viewPro).performClick()
                awaitText(localized.getString(Res.string.paywall_headline))
                compose.onNodeWithTag("onboarding-list").performScrollToNode(hasTestTag("plan-annual"))
                assertEssentialActionByTag("plan-annual")
                compose.onNodeWithTag("onboarding-list").performScrollToNode(hasTestTag("plan-lifetime"))
                assertEssentialActionByTag("plan-lifetime")
                // In the fixed bar, beside the continue action: in view without scrolling.
                assertEssentialActions(localized.getString(Res.string.restore_purchase))
                assertEssentialActionByTag("choose-pro")
                assertAction(localized.getString(Res.string.close))
                captureAndInspect("pro-$language-$mode.png")
            }
        }
    }

    private fun awaitText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasLabel(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun assertRapidSessionFocusOrder(vararg parameterTags: String) {
        parameterTags.forEachIndexed { index, parameter ->
            val tag = "rapid-measurement-$parameter"
            val field = compose.onNodeWithTag(tag)
            field.assertExists().assertIsFocused()
            val expectedAction = if (index == parameterTags.lastIndex) ImeAction.Done else ImeAction.Next
            compose.onNode(hasTestTag(tag) and hasImeAction(expectedAction)).assertExists()
            if (expectedAction == ImeAction.Next) field.performImeAction()
        }
    }

    private fun localizedContext(language: String) = LocalizedStrings(language)

    private fun assertAction(label: String) {
        val action = compose.onNode(hasLabel(label) and hasClickAction())
        action.assertIsDisplayed()
        val bounds = action.fetchSemanticsNode().boundsInRoot
        assertMinimumTouchTarget(bounds)
        // A sheet adds a second root with the same bounds as the window.
        val viewport = compose.onAllNodes(isRoot()).fetchSemanticsNodes().first().boundsInRoot
        assertTrue("$label must not be clipped horizontally", bounds.left >= viewport.left && bounds.right <= viewport.right)
        assertTrue("$label must not be clipped vertically", bounds.top >= viewport.top && bounds.bottom <= viewport.bottom)
    }

    // A label may back several actions (the home's Trends link and the Trends tab): each one is checked.
    private fun assertEssentialActions(vararg labels: String) {
        val actions = labels.flatMap { label ->
            val matches = compose.onAllNodes(hasLabel(label) and hasClickAction())
            val count = matches.fetchSemanticsNodes().size
            assertTrue("$label must be an action", count > 0)
            (0 until count).map { index -> label to matches[index] }
        }.map { (label, interaction) ->
            interaction.assertIsDisplayed()
            val node = interaction.fetchSemanticsNode()
            val accessibleName = buildString {
                node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.forEach { append(it.text) }
                node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.forEach { append(it) }
            }
            assertTrue("$label must expose a non-empty accessible name", accessibleName.isNotBlank())
            assertMinimumTouchTarget(node.touchBoundsInRoot)
            assertWithinViewport(label, node.boundsInRoot)
            label to node.touchBoundsInRoot
        }
        actions.forEachIndexed { index, first ->
            actions.drop(index + 1).forEach { second ->
                assertFalse(
                    "essential actions ${first.first} and ${second.first} must not overlap",
                    first.second.left < second.second.right && second.second.left < first.second.right &&
                        first.second.top < second.second.bottom && second.second.top < first.second.bottom,
                )
            }
        }
    }

    private fun assertCriticalText(label: String) {
        val viewports = compose.onAllNodes(isRoot()).fetchSemanticsNodes().map { it.boundsInRoot }
        val visibleNodes = compose.onAllNodes(hasText(label)).fetchSemanticsNodes().filter { node ->
            viewports.any { viewport -> contains(viewport, node.boundsInRoot) }
        }
        assertTrue("critical text must have a visible semantic node: $label", visibleNodes.isNotEmpty())
        assertTrue(
            "critical text must expose its complete semantic value: $label",
            visibleNodes.any { node ->
                node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
                    .joinToString("") { it.text }.contains(label)
            },
        )
    }

    private fun assertWithinViewport(label: String, bounds: Rect) {
        val viewports = compose.onAllNodes(isRoot()).fetchSemanticsNodes().map { it.boundsInRoot }
        assertTrue("$label must be fully contained in one Compose root", viewports.any { contains(it, bounds) })
    }

    private fun contains(viewport: Rect, bounds: Rect): Boolean =
        bounds.left >= viewport.left && bounds.right <= viewport.right &&
            bounds.top >= viewport.top && bounds.bottom <= viewport.bottom

    private fun scrollSettingsTo(label: String) {
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText(label))
        assertTrue(compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty())
    }

    // A settings row can sit beyond the lazy list's composed items: bring it into composition first.
    private fun scrollSettingsAndAssertEssentialAction(label: String) {
        scrollSettingsTo(label)
        scrollAndAssertEssentialAction(label)
    }

    private fun scrollAndAssertEssentialAction(label: String) {
        compose.onNode(hasLabel(label) and hasClickAction()).performScrollTo()
        assertEssentialActions(label)
    }

    private fun assertEssentialActionByTag(tag: String) {
        val interaction = compose.onNodeWithTag(tag)
        interaction.assertIsDisplayed()
        val node = interaction.fetchSemanticsNode()
        val accessibleName = buildString {
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.forEach { append(it.text) }
            node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.forEach { append(it) }
        }
        assertTrue("$tag must expose a non-empty accessible name", accessibleName.isNotBlank())
        assertMinimumTouchTarget(node.touchBoundsInRoot)
        assertWithinViewport(tag, node.boundsInRoot)
    }

    private fun captureAndInspect(name: String) {
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        assertTrue("capture must have a usable viewport", bitmap.width >= 720 && bitmap.height >= 1_000)
        val colors = buildSet {
            val xStep = (bitmap.width / 80).coerceAtLeast(1)
            val yStep = (bitmap.height / 120).coerceAtLeast(1)
            for (x in 0 until bitmap.width step xStep) {
                for (y in 0 until bitmap.height step yStep) add(bitmap.getPixel(x, y))
            }
        }
        assertTrue("capture must not be blank or uniformly clipped", colors.size >= 3)
        TestStorage().openOutputFile("localized-accessibility/$name").use { stream ->
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream))
        }
    }

    private fun assertContrast(name: String, foreground: Color, background: Color, threshold: Double) {
        val ratio = contrastRatio(foreground, background)
        assertTrue("$name contrast $ratio must be >= $threshold", ratio >= threshold)
    }

    private fun contrastRatio(first: Color, second: Color): Double {
        fun luminance(color: Color): Double {
            fun linear(channel: Float): Double = channel.toDouble().let {
                if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
        }
        val firstLuminance = luminance(first)
        val secondLuminance = luminance(second)
        return (maxOf(firstLuminance, secondLuminance) + 0.05) /
            (minOf(firstLuminance, secondLuminance) + 0.05)
    }
}
