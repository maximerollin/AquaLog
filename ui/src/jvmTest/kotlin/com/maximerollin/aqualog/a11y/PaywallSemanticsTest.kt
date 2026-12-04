package com.maximerollin.aqualog.a11y

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.maximerollin.aqualog.ProPurchaseStatus
import com.maximerollin.aqualog.ProUiState
import com.maximerollin.aqualog.onboarding.PaywallActions
import com.maximerollin.aqualog.onboarding.PaywallContent
import com.maximerollin.aqualog.resources.close
import com.maximerollin.aqualog.resources.Res
import com.maximerollin.aqualog.resources.continue_for_free
import com.maximerollin.aqualog.resources.continue_with_pro
import com.maximerollin.aqualog.resources.google_play_offer_unavailable
import com.maximerollin.aqualog.resources.loading_google_play_offer
import com.maximerollin.aqualog.resources.paywall_recommended
import com.maximerollin.aqualog.resources.paywall_widget_preview_description
import com.maximerollin.aqualog.resources.paywall_widget_sample_name
import com.maximerollin.aqualog.resources.pro_lifetime_offer_summary
import com.maximerollin.aqualog.resources.pro_offer_summary
import com.maximerollin.aqualog.resources.restore_purchase
import com.maximerollin.aqualog.resources.try_again
import com.maximerollin.aqualog.shared.AnnualProOffer
import com.maximerollin.aqualog.shared.Aquarium
import com.maximerollin.aqualog.shared.LifetimeProOffer
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.ui.theme.AquaLogTheme
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString

/** The Offer: plan cards, « Choisir Pro », terms and the continue action (lot 5, Task 6). */
@OptIn(ExperimentalTestApi::class)
class PaywallSemanticsTest {
    private val aquarium = Aquarium("onboarding-preview", "Salon", 120.0, VolumeUnit.LITERS, 0L)
    private val both = ProUiState(
        offer = AnnualProOffer("annual", "14,99 €", 14, 0L),
        lifetimeOffer = LifetimeProOffer("lifetime", "54,99 €"),
    )
    private val calls = mutableListOf<String>()
    private val actions = PaywallActions(
        onStartAnnual = { calls += "startAnnual" },
        onStartLifetime = { calls += "startLifetime" },
        onRestore = { calls += "restore" },
        onRetryOffer = { calls += "retry" },
        onContinue = { calls += "continue" },
    )

    private fun french(block: () -> Unit) {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.FRENCH)
        try { block() } finally { Locale.setDefault(previous) }
    }

    private val linkedActions = PaywallActions(
        onStartAnnual = {}, onStartLifetime = {}, onRestore = {}, onRetryOffer = {}, onContinue = {},
        onOpenTerms = { calls += "terms" },
        onOpenPrivacy = { calls += "privacy" },
    )

    private fun ComposeUiTest.paywall(
        pro: ProUiState, onboarding: Boolean = true, fontScale: Float = 1f, height: Int = 800, isSaving: Boolean = false,
        actions: PaywallActions = this@PaywallSemanticsTest.actions,
    ) {
        setContent {
            AquaLogTheme(false) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Box(Modifier.requiredSize(360.dp, height.dp)) {
                        PaywallContent(pro, isSaving = isSaving, onboarding = onboarding, aquarium = aquarium, actions = actions)
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun text(block: suspend () -> String): String = runBlocking { block() }

    @Test
    fun `configured legal pages are linked under the offer, each a full touch target`() = french {
        for (onboarding in listOf(true, false)) {
            calls.clear()
            runComposeUiTest {
                paywall(both, onboarding = onboarding, height = 640, actions = linkedActions)
                // The links scroll with the offer: the purchase button keeps its place in the fixed bar.
                onNodeWithTag("choose-pro").assertIsDisplayed()
                val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
                for ((tag, label) in listOf("paywall-terms" to "Conditions d’utilisation", "paywall-privacy" to "Confidentialité")) {
                    onNodeWithTag("onboarding-list").performScrollToNode(hasTestTag(tag))
                    val link = onNodeWithTag(tag).assertIsDisplayed().assert(button).assertTextContains(label)
                    val bounds = link.fetchSemanticsNode().boundsInRoot
                    assertTrue(bounds.height >= with(density) { 48.dp.toPx() }, "$tag is ${bounds.height} px high")
                    link.performClick()
                }
                assertEquals(listOf("terms", "privacy"), calls)
                onNodeWithTag("choose-pro").assertIsDisplayed()
            }
        }
    }

    // A 360 × 800 dp phone less its navigation bar; the status bar's height is part of the header here as in the app.
    @Test
    fun `on a 360 x 800 phone the whole offer shows without scrolling, restore and legal links included`() {
        for (language in listOf("fr", "en", "de", "es", "it")) {
            val previous = Locale.getDefault()
            Locale.setDefault(Locale.forLanguageTag(language))
            try {
                for (onboarding in listOf(false, true)) {
                    runComposeUiTest {
                        paywall(both, onboarding = onboarding, height = 728, actions = linkedActions)
                        // Unclipped: a link half under the bottom bar is clipped to the list, so its clipped bounds always fit.
                        val list = onNodeWithTag("onboarding-list").getUnclippedBoundsInRoot()
                        for (tag in listOf("paywall-terms", "paywall-privacy", "plan-annual", "plan-lifetime")) {
                            val node = onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
                            assertTrue(node.bottom <= list.bottom, "$language onboarding=$onboarding: $tag ends at ${node.bottom}, list at ${list.bottom}")
                        }
                        onNodeWithText(text { getString(Res.string.restore_purchase) }).assertIsDisplayed()
                    }
                }
            } finally {
                Locale.setDefault(previous)
            }
        }
    }

    @Test
    fun `the widgets preview is one image, read out by its description, its sample texts silent`() = french {
        runComposeUiTest {
            paywall(both)
            onNodeWithTag("onboarding-list").performScrollToNode(hasTestTag("widget-showcase"))
            onNodeWithTag("widget-showcase").assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf(text { getString(Res.string.paywall_widget_preview_description) }),
                    ),
                )
            onAllNodesWithText(text { getString(Res.string.paywall_widget_sample_name) }).assertCountEquals(0)
        }
    }

    @Test
    fun `a page that is not configured has no link`() = french {
        runComposeUiTest {
            paywall(both)
            onNodeWithTag("paywall-terms").assertDoesNotExist()
            onNodeWithTag("paywall-privacy").assertDoesNotExist()
        }
        runComposeUiTest {
            paywall(both, actions = PaywallActions({}, {}, {}, {}, {}, onOpenPrivacy = {}))
            onNodeWithTag("onboarding-list").performScrollToNode(hasTestTag("paywall-privacy"))
            onNodeWithTag("paywall-terms").assertDoesNotExist()
        }
    }

    @Test
    fun `German 150 percent keeps the legal links inside the screen`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.GERMAN)
        try {
            runComposeUiTest {
                paywall(both, fontScale = 1.5f, height = 700, actions = linkedActions)
                for (tag in listOf("paywall-terms", "paywall-privacy")) {
                    onNodeWithTag("onboarding-list").performScrollToNode(hasTestTag(tag))
                    val bounds = onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    assertTrue(bounds.left >= 0f && bounds.right <= with(density) { 360.dp.toPx() }, "$tag cut: $bounds")
                }
            }
        } finally { Locale.setDefault(previous) }
    }

    @Test
    fun `annual card is selected and recommended`() = french {
        runComposeUiTest {
            paywall(both)
            onNodeWithTag("plan-annual").assertIsSelected()
            onNodeWithTag("plan-annual").assertTextContains(text { getString(Res.string.paywall_recommended) }, substring = true, ignoreCase = true)
            onNodeWithTag("plan-lifetime").assertIsNotSelected()
        }
    }

    @Test
    fun `choose pro starts the selected plan`() = french {
        runComposeUiTest {
            paywall(both)
            onNodeWithTag("choose-pro").performClick()
            assertEquals(listOf("startAnnual"), calls)
            onNodeWithTag("plan-lifetime").performClick()
            onNodeWithTag("choose-pro").performClick()
            assertEquals(listOf("startAnnual", "startLifetime"), calls)
        }
    }

    @Test
    fun `terms follow the selected card`() = french {
        runComposeUiTest {
            paywall(both)
            val annualTerms = hasText(
                text { getString(Res.string.pro_offer_summary, "@P", 14, "@D") }.substringAfter("@P").substringBefore("@D"),
                substring = true,
            )
            val lifetimeTerms = text { getString(Res.string.pro_lifetime_offer_summary, "54,99 €") }
            onNode(annualTerms).assertIsDisplayed()
            onNodeWithTag("plan-lifetime").performClick()
            onNodeWithText(lifetimeTerms).assertIsDisplayed()
        }
    }

    @Test
    fun `busy purchase disables choose pro`() = french {
        runComposeUiTest {
            paywall(both.copy(purchaseStatus = ProPurchaseStatus.PENDING))
            onNodeWithTag("choose-pro").assertIsNotEnabled()
        }
    }

    @Test
    fun `no offer shows the error and retry, no cards`() = french {
        runComposeUiTest {
            paywall(ProUiState())
            onNodeWithText(text { getString(Res.string.google_play_offer_unavailable) }).assertIsDisplayed()
            onNodeWithText(text { getString(Res.string.try_again) }).assertIsDisplayed()
            onNodeWithTag("plan-annual").assertDoesNotExist()
            onNodeWithTag("choose-pro").assertDoesNotExist()
            onNodeWithText(text { getString(Res.string.continue_for_free) }).assertExists()
        }
    }

    @Test
    fun `reloading the offer hides choose pro`() = french {
        runComposeUiTest {
            paywall(both.copy(isLoadingOffer = true))
            onNodeWithTag("choose-pro").assertDoesNotExist()
            onNodeWithTag("plan-annual").assertDoesNotExist()
            onNodeWithText(text { getString(Res.string.loading_google_play_offer) }).assertIsDisplayed()
        }
    }

    @Test
    fun `no offer while saving shows a spinner in the disabled primary`() = french {
        runComposeUiTest {
            paywall(ProUiState(), isSaving = true)
            onNodeWithTag("onboarding-primary").assertIsNotEnabled()
            onNode(
                hasAnyAncestor(hasTestTag("onboarding-primary")) and hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate),
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(text { getString(Res.string.continue_for_free) }).assertDoesNotExist()
        }
    }

    @Test
    fun `loading shows the spinner text`() = french {
        runComposeUiTest {
            paywall(ProUiState(isLoadingOffer = true))
            onNodeWithText(text { getString(Res.string.loading_google_play_offer) }).assertIsDisplayed()
            onNodeWithTag("plan-annual").assertDoesNotExist()
        }
    }

    @Test
    fun `from More the continue reads back to settings`() = french {
        runComposeUiTest {
            paywall(both, onboarding = false)
            onNodeWithText(text { getString(Res.string.close) }).assertExists()
            onNodeWithTag("onboarding-progress").assertDoesNotExist()
        }
    }

    @Test
    fun `active onboarding continues with pro`() = french {
        runComposeUiTest {
            paywall(both.copy(purchaseStatus = ProPurchaseStatus.ACTIVE))
            onNodeWithText(text { getString(Res.string.continue_with_pro) }).assertExists()
        }
    }

    @Test
    fun `active onboarding makes continue the primary and drops choose pro`() = french {
        runComposeUiTest {
            paywall(both.copy(purchaseStatus = ProPurchaseStatus.ACTIVE))
            onNodeWithTag("choose-pro").assertDoesNotExist()
            onNodeWithTag("onboarding-primary").assertTextContains(text { getString(Res.string.continue_with_pro) }).assertIsEnabled()
            onNodeWithTag("plan-annual").assertExists()
        }
    }

    @Test
    fun `active from More gives back to settings as the primary`() = french {
        runComposeUiTest {
            paywall(both.copy(purchaseStatus = ProPurchaseStatus.ACTIVE), onboarding = false)
            onNodeWithTag("choose-pro").assertDoesNotExist()
            onNodeWithTag("onboarding-primary").assertTextContains(text { getString(Res.string.close) })
        }
    }

    @Test
    fun `German 150 percent stacks the cards`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.GERMAN)
        try {
            runComposeUiTest {
                paywall(both, fontScale = 1.5f, height = 1800)
                val annual = onNodeWithTag("plan-annual").fetchSemanticsNode().boundsInRoot
                val lifetime = onNodeWithTag("plan-lifetime").fetchSemanticsNode().boundsInRoot
                assertTrue(lifetime.top >= annual.bottom, "cards stacked: $annual / $lifetime")
            }
            runComposeUiTest {
                paywall(both, fontScale = 1.5f, height = 700)
                onNodeWithTag("choose-pro").assertIsDisplayed()
            }
        } finally { Locale.setDefault(previous) }
    }
}
