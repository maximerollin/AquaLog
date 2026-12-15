package com.maximerollin.aqualog

import androidx.lifecycle.viewModelScope
import com.maximerollin.aqualog.shared.Aquarium
import com.maximerollin.aqualog.shared.AquariumCreationAccess
import com.maximerollin.aqualog.shared.AquariumProfile
import com.maximerollin.aqualog.shared.AquariumSetup
import com.maximerollin.aqualog.shared.InitialAccountCopy
import com.maximerollin.aqualog.shared.OnboardingPresets
import com.maximerollin.aqualog.shared.ParameterDefinition
import com.maximerollin.aqualog.shared.RapidSessionInput
import com.maximerollin.aqualog.shared.RemoteEntityVersion
import com.maximerollin.aqualog.shared.RemoteSyncSnapshot
import com.maximerollin.aqualog.shared.RoomAquariumRepository
import com.maximerollin.aqualog.shared.SyncEntityType
import com.maximerollin.aqualog.shared.SyncOperation
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.createAquaLogDatabase
import com.maximerollin.aqualog.shared.createJvmDatabaseBuilder
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A Member of a shared Aquarium gets Pro on that Aquarium while its owner is Pro, whatever their own account. */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedAquariumProTest {
    @BeforeTest
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun resetMain() = Dispatchers.resetMain()

    private val aquarium = Aquarium("a1", "Salon", 100.0, VolumeUnit.LITERS, 0L)
    private val covered = Aquarium("a2", "Partagé", 60.0, VolumeUnit.LITERS, 0L, proCovered = true)

    private fun state(pro: ProPurchaseStatus, shown: Aquarium) = HomeUiState(
        setup = AquariumSetup(shown, emptyList()),
        aquariums = listOf(aquarium, covered),
        pro = ProUiState(purchaseStatus = pro),
    )

    @Test
    fun `Pro applies to an Aquarium through the account or the owner's coverage`() {
        val free = state(ProPurchaseStatus.IDLE, shown = aquarium)
        assertFalse(free.proAppliesTo(aquarium.id))
        assertTrue(free.proAppliesTo(covered.id))
        assertFalse(free.proAppliesToShownAquarium)
        assertTrue(state(ProPurchaseStatus.IDLE, shown = covered).proAppliesToShownAquarium)
        assertFalse(free.accountProActive)

        val pro = state(ProPurchaseStatus.ACTIVE, shown = aquarium)
        assertTrue(pro.proAppliesTo(aquarium.id))
        assertTrue(pro.proAppliesTo(null))
        assertTrue(pro.accountProActive)
    }

    @Test
    fun `a Free member sees the history beyond 90 days while the owner is Pro, and loses it with the coverage`() = runTest {
        val database = createAquaLogDatabase(
            createJvmDatabaseBuilder(Files.createTempDirectory("aqualog-shared-pro").resolve("aqualog.db").toString()),
        )
        val repository = RoomAquariumRepository(database, { UUID.randomUUID().toString() }, { NOW })
        val setup = repository.createConfiguredAquarium(
            "Salon", 120.0, VolumeUnit.LITERS, AquariumProfile.ESTABLISHED,
            OnboardingPresets.parametersFor(AquariumProfile.ESTABLISHED), AquariumCreationAccess.FREE,
        )
        val parameter = setup.parameters.first(ParameterDefinition::isActive)
        val old = NOW - 200 * DAY
        listOf(old, NOW - 2 * DAY).forEachIndexed { index, occurredAt ->
            repository.saveRapidSession(
                RapidSessionInput(setup.aquarium.id, occurredAt, "save-$index", mapOf(parameter.id to "7.$index")),
            )
        }
        repository.acknowledgeSyncOperations(repository.pendingSyncBatch().operations.map(SyncOperation::id))
        // The pull: coverage is the server's verdict, without a new row version when it changes.
        suspend fun ownerPro(active: Boolean) = repository.commitRemoteSnapshot(
            RemoteSyncSnapshot(
                InitialAccountCopy(
                    listOf(setup.aquarium.copy(proCovered = active)),
                    emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
                ),
                listOf(RemoteEntityVersion(SyncEntityType.AQUARIUM, setup.aquarium.id, 1L, 1L, null)),
            ),
            emptyList(),
        )
        ownerPro(active = true)
        // No purchase coordinator: the account itself is Free.
        val viewModel = HomeViewModel(repository, currentTimeMillis = { NOW })
        fun shownPoints() = viewModel.uiState.value.trends.snapshot?.series?.flatMap { it.points }?.map { it.occurredAtEpochMillis }
        try {
            await { viewModel.uiState.value.setup?.aquarium?.proCovered == true }
            assertFalse(viewModel.uiState.value.accountProActive)
            viewModel.selectDestination(MainDestination.TRENDS)
            await { viewModel.uiState.value.trends.snapshot != null }

            viewModel.showCompleteProHistory()
            await { viewModel.uiState.value.trends.advancedAnalysis != null }
            assertFalse(viewModel.uiState.value.pro.showPaywall)
            assertTrue(old in shownPoints().orEmpty())

            // The owner's Pro expired: back to the Free view on this Aquarium.
            ownerPro(active = false)
            await { !viewModel.uiState.value.trends.advancedEnabled && old !in shownPoints().orEmpty() }
            assertEquals(null, viewModel.uiState.value.trends.advancedAnalysis)

            viewModel.showCompleteProHistory()
            await { viewModel.uiState.value.pro.showPaywall }
            assertFalse(viewModel.uiState.value.trends.advancedEnabled)
        } finally {
            viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            database.close()
        }
    }

    /** Real time: the view model's work runs on Room's own dispatchers. */
    private suspend fun await(condition: () -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { while (!condition()) delay(10) }
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val DAY = 24L * 60L * 60L * 1_000L
    }
}
