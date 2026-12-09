package com.maximerollin.aqualog.shared

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProPurchaseCoordinatorTest {
    @Test
    fun `purchase launches with the opaque account identity verified by the server`() = runTest {
        val billing = DeterministicBillingGateway()
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("not purchased yet"),
            accountIdentity = PurchaseAccountIdentityResult.Available("opaque-account-id"),
        )
        val coordinator = ProPurchaseCoordinator(billing, verifier)

        assertEquals(ProPurchaseOutcome.AwaitingPlayConfirmation, coordinator.startPurchase())

        assertEquals("opaque-account-id", billing.lastAccountIdentifier)
    }

    @Test
    fun `restart reloads the server verified entitlement before enabling Pro`() = runTest {
        val entitlement = ProEntitlement(
            productId = ANNUAL_PRO_PRODUCT_ID,
            validUntilEpochMillis = 1_800_000_000_000L,
        )
        val coordinator = ProPurchaseCoordinator(
            DeterministicBillingGateway(),
            DeterministicPurchaseVerifier(
                result = PurchaseVerificationResult.Rejected("unused"),
                loadedEntitlement = PurchaseVerificationResult.Verified(entitlement),
            ),
        )

        val outcome = coordinator.refreshEntitlement()

        assertEquals(ProPurchaseOutcome.Entitled(entitlement), outcome)
        assertEquals(entitlement, coordinator.entitlement)
    }

    @Test
    fun `server revocation clears a previously loaded Pro entitlement`() = runTest {
        val entitlement = ProEntitlement(
            productId = ANNUAL_PRO_PRODUCT_ID,
            validUntilEpochMillis = 1_800_000_000_000L,
        )
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("unused"),
            loadedEntitlement = PurchaseVerificationResult.Verified(entitlement),
        )
        val coordinator = ProPurchaseCoordinator(DeterministicBillingGateway(), verifier)
        assertIs<ProPurchaseOutcome.Entitled>(coordinator.refreshEntitlement())

        verifier.loadedEntitlement = PurchaseVerificationResult.Rejected("revoked")

        assertEquals(ProPurchaseOutcome.NotEntitled, coordinator.refreshEntitlement())
        assertEquals(false, coordinator.hasProEntitlement)
    }

    @Test
    fun `offline entitlement reload fails closed without restoring cached Pro`() = runTest {
        val coordinator = ProPurchaseCoordinator(
            DeterministicBillingGateway(),
            DeterministicPurchaseVerifier(
                result = PurchaseVerificationResult.Rejected("unused"),
                loadedEntitlement = PurchaseVerificationResult.Failed("offline"),
            ),
        )

        assertEquals(ProPurchaseOutcome.Failed("offline"), coordinator.refreshEntitlement())
        assertEquals(false, coordinator.hasProEntitlement)
    }

    @Test
    fun `a purchased Play transaction grants Pro only after server verification`() = runTest {
        val billing = DeterministicBillingGateway()
        val verifier = DeterministicPurchaseVerifier(
            PurchaseVerificationResult.Verified(
                ProEntitlement(productId = ANNUAL_PRO_PRODUCT_ID, validUntilEpochMillis = 1_800_000_000_000L),
            ),
        )
        val coordinator = ProPurchaseCoordinator(billing, verifier)

        assertEquals(ProPurchaseOutcome.AwaitingPlayConfirmation, coordinator.startPurchase())
        assertEquals(false, coordinator.hasProEntitlement)

        val outcome = coordinator.resolve(
            PlayPurchaseUpdate.Purchased(ANNUAL_PRO_PRODUCT_ID, "play-purchase-token"),
        )

        assertIs<ProPurchaseOutcome.Entitled>(outcome)
        assertEquals(true, coordinator.hasProEntitlement)
        assertEquals("play-purchase-token", verifier.lastPurchaseToken)
    }

    @Test
    fun `pending cancelled failed and rejected purchases never grant Pro and remain recoverable`() = runTest {
        val billing = DeterministicBillingGateway()
        val verifier = DeterministicPurchaseVerifier(PurchaseVerificationResult.Rejected("invalid receipt"))
        val coordinator = ProPurchaseCoordinator(billing, verifier)

        assertEquals(ProPurchaseOutcome.Pending, coordinator.resolve(PlayPurchaseUpdate.Pending))
        assertEquals(ProPurchaseOutcome.Cancelled, coordinator.resolve(PlayPurchaseUpdate.Cancelled))
        assertEquals(
            ProPurchaseOutcome.Failed("Play unavailable"),
            coordinator.resolve(PlayPurchaseUpdate.Failed("Play unavailable")),
        )
        assertEquals(
            ProPurchaseOutcome.Failed("invalid receipt"),
            coordinator.resolve(PlayPurchaseUpdate.Purchased(ANNUAL_PRO_PRODUCT_ID, "rejected-token")),
        )
        assertEquals(false, coordinator.hasProEntitlement)

        assertEquals(ProPurchaseOutcome.AwaitingPlayConfirmation, coordinator.startPurchase())
        assertEquals(1, billing.launchCount)
    }

    @Test
    fun `restoring an owned purchase also requires server verification`() = runTest {
        val billing = DeterministicBillingGateway(
            restored = PlayPurchaseUpdate.Purchased(ANNUAL_PRO_PRODUCT_ID, "restored-token"),
        )
        val verifier = DeterministicPurchaseVerifier(
            PurchaseVerificationResult.Verified(
                ProEntitlement(ANNUAL_PRO_PRODUCT_ID, 1_800_000_000_000L),
            ),
        )
        val coordinator = ProPurchaseCoordinator(billing, verifier)

        val outcome = coordinator.restorePurchase()

        assertIs<ProPurchaseOutcome.Entitled>(outcome)
        assertEquals("restored-token", verifier.lastPurchaseToken)
    }

    @Test
    fun `fresh install restores a lifetime purchase for the authenticated account`() = runTest {
        val billing = DeterministicBillingGateway(
            restored = PlayPurchaseUpdate.Purchased(LIFETIME_PRO_PRODUCT_ID, "owned-lifetime-token"),
        )
        val lifetimeEntitlement = ProEntitlement(
            productId = LIFETIME_PRO_PRODUCT_ID,
            validUntilEpochMillis = null,
        )
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Verified(lifetimeEntitlement),
            accountIdentity = PurchaseAccountIdentityResult.Available("same-authenticated-account"),
        )

        // A new coordinator represents a reinstall: it has no local entitlement cache.
        val reinstalledCoordinator = ProPurchaseCoordinator(billing, verifier)
        assertEquals(false, reinstalledCoordinator.hasProEntitlement)

        val outcome = reinstalledCoordinator.restorePurchase()

        assertEquals(ProPurchaseOutcome.Entitled(lifetimeEntitlement), outcome)
        assertEquals(lifetimeEntitlement, reinstalledCoordinator.entitlement)
        assertEquals("owned-lifetime-token", verifier.lastPurchaseToken)
    }

    @Test
    fun `lifetime offer has no trial and launches the one time Play product`() = runTest {
        val billing = DeterministicBillingGateway()
        val coordinator = ProPurchaseCoordinator(
            billing,
            DeterministicPurchaseVerifier(PurchaseVerificationResult.Rejected("unused")),
        )

        assertEquals(
            LifetimeProOffer(LIFETIME_PRO_PRODUCT_ID, "54,99 €"),
            coordinator.loadLifetimeOffer(),
        )
        assertEquals(
            ProPurchaseOutcome.AwaitingPlayConfirmation,
            coordinator.startLifetimePurchase(),
        )
        assertEquals(LIFETIME_PRO_PRODUCT_ID, billing.lastLaunchedProductId)
    }
    @Test
    fun `RevenueCat callback grants only the entitlement re-read from the authenticated server`() = runTest {
        val expected = ProEntitlement(ANNUAL_PRO_PRODUCT_ID, 1_900_000_000_000L)
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("client receipt must not be used"),
            loadedEntitlement = PurchaseVerificationResult.Verified(expected),
        )
        val coordinator = ProPurchaseCoordinator(DeterministicBillingGateway(), verifier)
        assertEquals(ProPurchaseOutcome.Entitled(expected), coordinator.resolve(PlayPurchaseUpdate.CustomerInfoUpdated))
        assertEquals(null, verifier.lastPurchaseToken)
        verifier.loadedEntitlement = PurchaseVerificationResult.Rejected("revoked")
        assertIs<ProPurchaseOutcome.Failed>(coordinator.resolve(PlayPurchaseUpdate.CustomerInfoUpdated))
        assertFalse(coordinator.hasProEntitlement)
    }

    @Test
    fun `RevenueCat callback cannot grant when server verification is unavailable`() = runTest {
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("unused"),
            loadedEntitlement = PurchaseVerificationResult.Failed("RevenueCat unavailable"),
        )
        val coordinator = ProPurchaseCoordinator(DeterministicBillingGateway(), verifier)
        assertIs<ProPurchaseOutcome.Failed>(coordinator.resolve(PlayPurchaseUpdate.CustomerInfoUpdated))
        assertFalse(coordinator.hasProEntitlement)
    }

    @Test
    fun `restoration identifies the authenticated account before touching the store`() = runTest {
        val billing = DeterministicBillingGateway(PlayPurchaseUpdate.CustomerInfoUpdated)
        val authenticated = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("unused"),
            accountIdentity = PurchaseAccountIdentityResult.Available("account-a-opaque"),
            loadedEntitlement = PurchaseVerificationResult.Verified(ProEntitlement(LIFETIME_PRO_PRODUCT_ID, null)),
        )
        assertIs<ProPurchaseOutcome.Entitled>(ProPurchaseCoordinator(billing, authenticated).restorePurchase())
        assertEquals("account-a-opaque", billing.lastRestoredAccountId)
        val activeCoordinator = ProPurchaseCoordinator(billing, authenticated)
        assertIs<ProPurchaseOutcome.Entitled>(activeCoordinator.restorePurchase())
        authenticated.accountIdentity = PurchaseAccountIdentityResult.AuthenticationRequired
        assertEquals(ProPurchaseOutcome.AuthenticationRequired, activeCoordinator.restorePurchase())
        assertFalse(activeCoordinator.hasProEntitlement)
        val unauthenticated = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("unused"),
            accountIdentity = PurchaseAccountIdentityResult.AuthenticationRequired,
        )
        billing.lastRestoredAccountId = null
        assertEquals(ProPurchaseOutcome.AuthenticationRequired, ProPurchaseCoordinator(billing, unauthenticated).restorePurchase())
        assertEquals(null, billing.lastRestoredAccountId)
    }

    @Test
    fun `a verified entitlement is cached`() = runTest {
        val entitlement = ProEntitlement(ANNUAL_PRO_PRODUCT_ID, 1_800_000_000_000L)
        val cache = InMemoryProEntitlementCache()
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("unused"),
            loadedEntitlement = PurchaseVerificationResult.Verified(entitlement),
        )

        ProPurchaseCoordinator(DeterministicBillingGateway(), verifier, cache).refreshEntitlement()

        assertEquals(entitlement, cache.read())
    }

    @Test
    fun `a network failure keeps the cached entitlement`() = runTest {
        val entitlement = ProEntitlement(ANNUAL_PRO_PRODUCT_ID, 1_800_000_000_000L)
        val cache = InMemoryProEntitlementCache()
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("unused"),
            loadedEntitlement = PurchaseVerificationResult.Verified(entitlement),
        )
        val coordinator = ProPurchaseCoordinator(DeterministicBillingGateway(), verifier, cache)
        coordinator.refreshEntitlement()

        verifier.loadedEntitlement = PurchaseVerificationResult.Failed("offline")
        coordinator.refreshEntitlement()
        verifier.loadedEntitlement = PurchaseVerificationResult.Rejected("flaky")
        coordinator.resolve(PlayPurchaseUpdate.CustomerInfoUpdated)

        assertEquals(entitlement, cache.read())
    }

    @Test
    fun `not entitled and authentication required clear the cache`() = runTest {
        val entitlement = ProEntitlement(LIFETIME_PRO_PRODUCT_ID, null)
        val cache = InMemoryProEntitlementCache()
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("unused"),
            loadedEntitlement = PurchaseVerificationResult.Verified(entitlement),
        )
        val coordinator = ProPurchaseCoordinator(DeterministicBillingGateway(), verifier, cache)

        val verified = PurchaseVerificationResult.Verified(entitlement)

        coordinator.refreshEntitlement()
        verifier.loadedEntitlement = PurchaseVerificationResult.Rejected("revoked")
        coordinator.refreshEntitlement()
        assertEquals(null, cache.read())

        verifier.loadedEntitlement = verified
        coordinator.refreshEntitlement()
        verifier.loadedEntitlement = PurchaseVerificationResult.AuthenticationRequired
        coordinator.refreshEntitlement()
        assertEquals(null, cache.read())

        verifier.loadedEntitlement = verified
        coordinator.refreshEntitlement()
        verifier.accountIdentity = PurchaseAccountIdentityResult.AuthenticationRequired
        coordinator.restorePurchase()
        assertEquals(null, cache.read())
    }

    @Test
    fun `forgetting the entitlement clears the cache`() = runTest {
        val entitlement = ProEntitlement(LIFETIME_PRO_PRODUCT_ID, null)
        val cache = InMemoryProEntitlementCache()
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("unused"),
            loadedEntitlement = PurchaseVerificationResult.Verified(entitlement),
        )
        val coordinator = ProPurchaseCoordinator(DeterministicBillingGateway(), verifier, cache)
        coordinator.refreshEntitlement()

        coordinator.forgetEntitlement()

        assertEquals(null, cache.read())
        assertFalse(coordinator.hasProEntitlement)
    }

    @Test
    fun `an unreachable server keeps Pro for a week after its last confirmation, never past the expiry`() = runTest {
        assertEquals(7L * 24 * 60 * 60 * 1000, PRO_OFFLINE_GRACE_MILLIS)
        val grace = PRO_OFFLINE_GRACE_MILLIS
        val entitlement = ProEntitlement(LIFETIME_PRO_PRODUCT_ID, null)
        val cache = InMemoryProEntitlementCache()
        var now = 1_000L
        val verifier = DeterministicPurchaseVerifier(
            result = PurchaseVerificationResult.Rejected("unused"),
            loadedEntitlement = PurchaseVerificationResult.Verified(entitlement),
        )
        val coordinator = ProPurchaseCoordinator(DeterministicBillingGateway(), verifier, cache, currentTimeMillis = { now })
        coordinator.refreshEntitlement()
        verifier.loadedEntitlement = PurchaseVerificationResult.Failed("offline")

        now = 1_000L + grace - 1
        assertEquals(entitlement, coordinator.restoreCachedEntitlement())
        assertEquals(ProPurchaseOutcome.Entitled(entitlement), coordinator.refreshEntitlement())

        now = 1_000L + grace
        assertEquals(ProPurchaseOutcome.Failed("offline"), coordinator.refreshEntitlement())
        assertFalse(coordinator.hasProEntitlement)
        // The widget still reads the cache: only a server answer clears it.
        assertEquals(entitlement, cache.read())

        val annual = ProEntitlement(ANNUAL_PRO_PRODUCT_ID, 5_000L)
        cache.write(annual)
        cache.markConfirmed(4_000L)
        now = 5_000L
        assertEquals(null, coordinator.restoreCachedEntitlement())
    }

    @Test
    fun `an expired annual entitlement is not active`() {
        val annual = ProEntitlement(ANNUAL_PRO_PRODUCT_ID, 1_000)

        assertFalse(annual.isActiveAt(1_000))
        assertTrue(annual.isActiveAt(999))
        assertTrue(ProEntitlement(LIFETIME_PRO_PRODUCT_ID, null).isActiveAt(Long.MAX_VALUE))
        assertFalse(null.isActiveAt(0))
    }

}

private class InMemoryProEntitlementCache : ProEntitlementCache {
    private var stored: ProEntitlement? = null
    private var confirmedAt: Long? = null
    override fun read() = stored
    override fun write(entitlement: ProEntitlement?) {
        stored = entitlement
        if (entitlement == null) confirmedAt = null
    }
    override fun confirmedAtEpochMillis() = confirmedAt
    override fun markConfirmed(atEpochMillis: Long) { confirmedAt = atEpochMillis }
}

private class DeterministicBillingGateway(
    private val restored: PlayPurchaseUpdate? = null,
) : ProBillingGateway {
    override val purchaseUpdates: Flow<PlayPurchaseUpdate> = emptyFlow()
    var lastRestoredAccountId: String? = null
    override suspend fun restorePurchases(accountIdentifier: String): PlayPurchaseUpdate? {
        lastRestoredAccountId = accountIdentifier
        return restored
    }
    var launchCount = 0
    var lastAccountIdentifier: String? = null
    var lastLaunchedProductId: String? = null

    override suspend fun loadAnnualOffer(): AnnualProOffer = AnnualProOffer(
        productId = ANNUAL_PRO_PRODUCT_ID,
        formattedPrice = "14,99 €",
        trialDays = 14,
        billingDateEpochMillis = 1_792_528_000_000L,
    )

    override suspend fun launchAnnualPurchase(obfuscatedAccountId: String): BillingLaunchResult {
        launchCount += 1
        lastAccountIdentifier = obfuscatedAccountId
        lastLaunchedProductId = ANNUAL_PRO_PRODUCT_ID
        return BillingLaunchResult.Started
    }

    override suspend fun loadLifetimeOffer(): LifetimeProOffer = LifetimeProOffer(
        productId = LIFETIME_PRO_PRODUCT_ID,
        formattedPrice = "54,99 €",
    )

    override suspend fun launchLifetimePurchase(obfuscatedAccountId: String): BillingLaunchResult {
        launchCount += 1
        lastAccountIdentifier = obfuscatedAccountId
        lastLaunchedProductId = LIFETIME_PRO_PRODUCT_ID
        return BillingLaunchResult.Started
    }

    override suspend fun restoreLifetimePurchase(): PlayPurchaseUpdate? = restored?.takeIf {
        it is PlayPurchaseUpdate.Purchased && it.productId == LIFETIME_PRO_PRODUCT_ID
    }

    override suspend fun restoreAnnualPurchase(): PlayPurchaseUpdate? = restored
}

private class DeterministicPurchaseVerifier(
    private val result: PurchaseVerificationResult,
    var accountIdentity: PurchaseAccountIdentityResult =
        PurchaseAccountIdentityResult.Available("default-test-account"),
    var loadedEntitlement: PurchaseVerificationResult = PurchaseVerificationResult.Rejected("not active"),
) : ProPurchaseVerifier {
    var lastPurchaseToken: String? = null

    override suspend fun verify(productId: String, purchaseToken: String): PurchaseVerificationResult {
        lastPurchaseToken = purchaseToken
        return result
    }

    override suspend fun loadPurchaseAccountIdentity(): PurchaseAccountIdentityResult = accountIdentity

    override suspend fun loadEntitlement(): PurchaseVerificationResult = loadedEntitlement
}
