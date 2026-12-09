package com.maximerollin.aqualog

import androidx.lifecycle.viewModelScope
import com.maximerollin.aqualog.shared.AnnualProOffer
import com.maximerollin.aqualog.shared.AquariumCreationAccess
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.BillingLaunchResult
import com.maximerollin.aqualog.shared.LifetimeProOffer
import com.maximerollin.aqualog.shared.OnboardingPresets
import com.maximerollin.aqualog.shared.PlayPurchaseUpdate
import com.maximerollin.aqualog.shared.ProBillingGateway
import com.maximerollin.aqualog.shared.ProPurchaseCoordinator
import com.maximerollin.aqualog.shared.ProPurchaseVerifier
import com.maximerollin.aqualog.shared.PurchaseAccountIdentityResult
import com.maximerollin.aqualog.shared.PurchaseVerificationResult
import com.maximerollin.aqualog.shared.RoomAquariumRepository
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.createAquaLogDatabase
import com.maximerollin.aqualog.shared.createJvmDatabaseBuilder
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** « Choose Pro » with no account on the device: the app asks for a first account, it does not say « sign in again ». */
@OptIn(ExperimentalCoroutinesApi::class)
class ProAccountNeededTest {
    @BeforeTest
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun resetMain() = Dispatchers.resetMain()

    @Test
    fun `choosing Pro without an account asks for a free one`() = runTest {
        val directory = Files.createTempDirectory("aqualog-pro-account")
        val database = createAquaLogDatabase(createJvmDatabaseBuilder(directory.resolve("aqualog.db").toString()))
        val repository = RoomAquariumRepository(database, { UUID.randomUUID().toString() }, { 1_700_000_000_000L })
        repository.createConfiguredAquarium(
            "Salon", 120.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
            OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED), AquariumCreationAccess.FREE,
        )
        val viewModel = HomeViewModel(repository, proPurchaseCoordinator = ProPurchaseCoordinator(NoAccountBilling, NoAccountVerifier))
        try {
            viewModel.uiState.first { it.setup != null }
            viewModel.openProPaywall()
            await { viewModel.uiState.value.pro.offer != null }
            // Opening the offer: no « sign in again » for someone who never had an account.
            assertEquals(null, viewModel.uiState.value.pro.message)

            viewModel.startProPurchase()
            await { viewModel.uiState.value.pro.message != null }

            assertEquals(ProMessage.ACCOUNT_NEEDED, viewModel.uiState.value.pro.message)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            database.close()
        }
    }

    private object NoAccountBilling : ProBillingGateway {
        override val purchaseUpdates = emptyFlow<PlayPurchaseUpdate>()
        override suspend fun loadAnnualOffer() = AnnualProOffer("aqualog_pro_annual", "14,99 €", 14, 1_800_000_000_000L)
        override suspend fun launchAnnualPurchase(obfuscatedAccountId: String) = BillingLaunchResult.Started
        override suspend fun restoreAnnualPurchase(): PlayPurchaseUpdate? = null
        override suspend fun loadLifetimeOffer() = LifetimeProOffer("aqualog_pro_lifetime", "54,99 €")
        override suspend fun launchLifetimePurchase(obfuscatedAccountId: String) = BillingLaunchResult.Started
        override suspend fun restoreLifetimePurchase(): PlayPurchaseUpdate? = null
    }

    private object NoAccountVerifier : ProPurchaseVerifier {
        override suspend fun loadPurchaseAccountIdentity() = PurchaseAccountIdentityResult.AuthenticationRequired
        override suspend fun loadEntitlement(): PurchaseVerificationResult = PurchaseVerificationResult.AuthenticationRequired
        override suspend fun verify(productId: String, purchaseToken: String): PurchaseVerificationResult =
            PurchaseVerificationResult.AuthenticationRequired
    }

    /** Real time: the view model's work runs on Room's own dispatchers. */
    private suspend fun await(condition: () -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { while (!condition()) delay(10) }
    }
}
