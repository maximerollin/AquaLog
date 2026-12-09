package com.maximerollin.aqualog.shared

import kotlinx.coroutines.flow.Flow

const val ANNUAL_PRO_PRODUCT_ID = "aqualog_pro_annual"
const val LIFETIME_PRO_PRODUCT_ID = "aqualog_pro_lifetime"

data class AnnualProOffer(
    val productId: String,
    val formattedPrice: String,
    val trialDays: Int,
    val billingDateEpochMillis: Long,
)

data class LifetimeProOffer(
    val productId: String,
    val formattedPrice: String,
)

sealed interface BillingLaunchResult {
    data object Started : BillingLaunchResult
    data class Failed(val reason: String) : BillingLaunchResult
}

sealed interface PlayPurchaseUpdate {
    data object CustomerInfoUpdated : PlayPurchaseUpdate
    data object Pending : PlayPurchaseUpdate
    data object Cancelled : PlayPurchaseUpdate
    data class Failed(val reason: String) : PlayPurchaseUpdate
    data class Purchased(val productId: String, val purchaseToken: String) : PlayPurchaseUpdate
}

interface ProBillingGateway {
    val purchaseUpdates: Flow<PlayPurchaseUpdate>
    suspend fun loadAnnualOffer(): AnnualProOffer
    suspend fun launchAnnualPurchase(obfuscatedAccountId: String): BillingLaunchResult
    suspend fun restoreAnnualPurchase(): PlayPurchaseUpdate?
    suspend fun loadLifetimeOffer(): LifetimeProOffer
    suspend fun launchLifetimePurchase(obfuscatedAccountId: String): BillingLaunchResult
    suspend fun restoreLifetimePurchase(): PlayPurchaseUpdate?
    suspend fun restorePurchases(accountIdentifier: String): PlayPurchaseUpdate? =
        restoreLifetimePurchase() ?: restoreAnnualPurchase()
}

sealed interface PurchaseAccountIdentityResult {
    data class Available(val obfuscatedAccountId: String) : PurchaseAccountIdentityResult
    data object AuthenticationRequired : PurchaseAccountIdentityResult
    data class Failed(val reason: String) : PurchaseAccountIdentityResult
}

data class ProEntitlement(
    val productId: String,
    /** Null means a non-expiring, server-verified lifetime entitlement. */
    val validUntilEpochMillis: Long?,
)

fun ProEntitlement?.isActiveAt(nowEpochMillis: Long): Boolean =
    this != null && (validUntilEpochMillis == null || validUntilEpochMillis > nowEpochMillis)

/** The last server answer, kept on the device so Pro is known without a network. */
interface ProEntitlementCache {
    fun read(): ProEntitlement?
    fun write(entitlement: ProEntitlement?)

    /** When the server last confirmed what [read] returns; null when it never did. */
    fun confirmedAtEpochMillis(): Long? = null
    fun markConfirmed(atEpochMillis: Long) {}
}

/**
 * How long the app itself trusts the last server answer while the server cannot be reached: a week, so a paying
 * user keeps Pro through a weekend or a holiday without network. An annual entitlement still ends on its known date;
 * only what the device cannot see offline (a refund) waits for the network or this delay.
 */
const val PRO_OFFLINE_GRACE_MILLIS = 7L * 24 * 60 * 60 * 1000

sealed interface PurchaseVerificationResult {
    data class Verified(val entitlement: ProEntitlement) : PurchaseVerificationResult
    data class Rejected(val reason: String) : PurchaseVerificationResult
    data object AuthenticationRequired : PurchaseVerificationResult
    data class Failed(val reason: String) : PurchaseVerificationResult
}

interface ProPurchaseVerifier {
    suspend fun loadPurchaseAccountIdentity(): PurchaseAccountIdentityResult
    suspend fun loadEntitlement(): PurchaseVerificationResult
    suspend fun verify(productId: String, purchaseToken: String): PurchaseVerificationResult
}

sealed interface ProPurchaseOutcome {
    data object AwaitingPlayConfirmation : ProPurchaseOutcome
    data object Pending : ProPurchaseOutcome
    data object Cancelled : ProPurchaseOutcome
    data object NotEntitled : ProPurchaseOutcome
    data object AuthenticationRequired : ProPurchaseOutcome
    data class Entitled(val entitlement: ProEntitlement) : ProPurchaseOutcome
    data class Failed(val reason: String) : ProPurchaseOutcome
}

class ProPurchaseCoordinator(
    private val billingGateway: ProBillingGateway,
    private val purchaseVerifier: ProPurchaseVerifier,
    private val entitlementCache: ProEntitlementCache? = null,
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
) {
    val purchaseUpdates: Flow<PlayPurchaseUpdate> get() = billingGateway.purchaseUpdates

    var entitlement: ProEntitlement? = null
        private set

    val hasProEntitlement: Boolean get() = entitlement != null

    /** Sign-out and account deletion: the device no longer knows Pro until the server says so again. */
    fun forgetEntitlement() {
        entitlement = null
        entitlementCache?.write(null)
    }

    suspend fun loadOffer(): AnnualProOffer = billingGateway.loadAnnualOffer()

    suspend fun loadLifetimeOffer(): LifetimeProOffer = billingGateway.loadLifetimeOffer()

    /**
     * Pro as the server last answered it, usable before (or without) a network answer, for [PRO_OFFLINE_GRACE_MILLIS]
     * after that answer: a refund the device has not heard of is honoured within a week.
     */
    fun restoreCachedEntitlement(): ProEntitlement? {
        val cache = entitlementCache ?: return null
        val now = currentTimeMillis()
        val confirmedAt = cache.confirmedAtEpochMillis() ?: return null
        if (now - confirmedAt !in 0 until PRO_OFFLINE_GRACE_MILLIS) return null
        return cache.read()?.takeIf { it.isActiveAt(now) }?.also { entitlement = it }
    }

    suspend fun refreshEntitlement(): ProPurchaseOutcome {
        val result = purchaseVerifier.loadEntitlement()
        if (result is PurchaseVerificationResult.Failed) {
            // The server gave no verdict (offline, outage): a paying user keeps what it confirmed within the last week.
            restoreCachedEntitlement()?.let { return ProPurchaseOutcome.Entitled(it) }
            entitlement = null
            return ProPurchaseOutcome.Failed(result.reason)
        }
        return applyVerification(result, rejectionIsFailure = false)
    }

    suspend fun startPurchase(): ProPurchaseOutcome = when (val identity = purchaseVerifier.loadPurchaseAccountIdentity()) {
        is PurchaseAccountIdentityResult.Available -> {
            when (val launch = billingGateway.launchAnnualPurchase(identity.obfuscatedAccountId)) {
                BillingLaunchResult.Started -> ProPurchaseOutcome.AwaitingPlayConfirmation
                is BillingLaunchResult.Failed -> ProPurchaseOutcome.Failed(launch.reason)
            }
        }
        PurchaseAccountIdentityResult.AuthenticationRequired -> ProPurchaseOutcome.AuthenticationRequired
        is PurchaseAccountIdentityResult.Failed -> ProPurchaseOutcome.Failed(identity.reason)
    }

    suspend fun startLifetimePurchase(): ProPurchaseOutcome = when (
        val identity = purchaseVerifier.loadPurchaseAccountIdentity()
    ) {
        is PurchaseAccountIdentityResult.Available -> {
            when (val launch = billingGateway.launchLifetimePurchase(identity.obfuscatedAccountId)) {
                BillingLaunchResult.Started -> ProPurchaseOutcome.AwaitingPlayConfirmation
                is BillingLaunchResult.Failed -> ProPurchaseOutcome.Failed(launch.reason)
            }
        }
        PurchaseAccountIdentityResult.AuthenticationRequired -> ProPurchaseOutcome.AuthenticationRequired
        is PurchaseAccountIdentityResult.Failed -> ProPurchaseOutcome.Failed(identity.reason)
    }

    suspend fun restorePurchase(): ProPurchaseOutcome {
        val identity = when (val result = purchaseVerifier.loadPurchaseAccountIdentity()) {
            is PurchaseAccountIdentityResult.Available -> result.obfuscatedAccountId
            PurchaseAccountIdentityResult.AuthenticationRequired -> {
                entitlement = null
                entitlementCache?.write(null)
                return ProPurchaseOutcome.AuthenticationRequired
            }
            is PurchaseAccountIdentityResult.Failed -> {
                entitlement = null
                return ProPurchaseOutcome.Failed(result.reason)
            }
        }
        val restored = billingGateway.restorePurchases(identity)
            ?: return ProPurchaseOutcome.Failed("No active store purchase was found")
        return resolve(restored)
    }

    suspend fun resolve(update: PlayPurchaseUpdate): ProPurchaseOutcome = when (update) {
        PlayPurchaseUpdate.CustomerInfoUpdated -> applyVerification(
            purchaseVerifier.loadEntitlement(), rejectionIsFailure = true,
        )
        PlayPurchaseUpdate.Pending -> ProPurchaseOutcome.Pending
        PlayPurchaseUpdate.Cancelled -> ProPurchaseOutcome.Cancelled
        is PlayPurchaseUpdate.Failed -> ProPurchaseOutcome.Failed(update.reason)
        is PlayPurchaseUpdate.Purchased -> verify(update)
    }

    private suspend fun verify(update: PlayPurchaseUpdate.Purchased): ProPurchaseOutcome {
        if (update.productId !in setOf(ANNUAL_PRO_PRODUCT_ID, LIFETIME_PRO_PRODUCT_ID)) {
            return ProPurchaseOutcome.Failed("Unexpected Google Play product")
        }
        return applyVerification(
            purchaseVerifier.verify(update.productId, update.purchaseToken),
            rejectionIsFailure = true,
        )
    }

    private fun applyVerification(
        result: PurchaseVerificationResult,
        rejectionIsFailure: Boolean,
    ): ProPurchaseOutcome = when (result) {
            is PurchaseVerificationResult.Verified -> {
                entitlement = result.entitlement
                entitlementCache?.write(result.entitlement)
                entitlementCache?.markConfirmed(currentTimeMillis())
                ProPurchaseOutcome.Entitled(result.entitlement)
            }
            is PurchaseVerificationResult.Rejected -> {
                entitlement = null
                if (rejectionIsFailure) {
                    ProPurchaseOutcome.Failed(result.reason)
                } else {
                    entitlementCache?.write(null)
                    ProPurchaseOutcome.NotEntitled
                }
            }
            PurchaseVerificationResult.AuthenticationRequired -> {
                entitlement = null
                entitlementCache?.write(null)
                ProPurchaseOutcome.AuthenticationRequired
            }
            is PurchaseVerificationResult.Failed -> {
                entitlement = null
                ProPurchaseOutcome.Failed(result.reason)
            }
        }
}
