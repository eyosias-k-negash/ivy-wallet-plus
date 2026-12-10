package com.ivy.search

import app.cash.molecule.RecompositionMode
import app.cash.molecule.moleculeFlow
import app.cash.turbine.Event
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import com.ivy.base.legacy.TransactionHistoryItem
import com.ivy.data.model.AccountId
import com.ivy.data.model.Expense
import com.ivy.data.model.PositiveValue
import com.ivy.data.model.Transaction
import com.ivy.data.model.TransactionId
import com.ivy.data.model.TransactionMetadata
import com.ivy.data.model.primitive.AssetCode
import com.ivy.data.model.primitive.NotBlankTrimmedString
import com.ivy.data.model.primitive.PositiveDouble
import com.ivy.data.repository.CategoryRepository
import com.ivy.domain.features.Features
import com.ivy.ui.testing.ComposeViewModelTest
import com.ivy.wallet.domain.action.account.AccountsAct
import com.ivy.wallet.domain.action.settings.BaseCurrencyAct
import com.ivy.wallet.domain.action.transaction.AllTrnsAct
import com.ivy.wallet.domain.action.transaction.TrnsWithDateDivsAct
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest : ComposeViewModelTest() {

    private val coffee = expense("Coffee")
    private val cake = expense("Cake")
    private val tea = expense("Tea")
    private val plannedCoffee = expense(
        title = "Coffee subscription",
        time = Instant.parse("2027-01-01T12:00:00Z"),
        settled = false,
    )

    // The search for "c" finds Coffee and Cake. It stops here until the test lets it go on,
    // standing in for a search with many results that takes a while.
    private val slowSearchStarted = CompletableDeferred<Unit>()
    private val slowSearchCanFinish = CompletableDeferred<Unit>()

    private val trnsWithDateDivsAct = mockk<TrnsWithDateDivsAct>()
    private val accountsAct = mockk<AccountsAct>()
    private val categoryRepository = mockk<CategoryRepository>()
    private val baseCurrencyAct = mockk<BaseCurrencyAct>()
    private val allTrnsAct = mockk<AllTrnsAct>()
    private val features = mockk<Features>()

    private lateinit var viewModel: SearchViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(Dispatchers.Unconfined)

        coEvery { allTrnsAct(Unit) } returns listOf(coffee, cake, tea, plannedCoffee)
        coEvery { trnsWithDateDivsAct(any()) } coAnswers {
            val found = firstArg<TrnsWithDateDivsAct.Input>().transactions
            if (found == listOf(coffee, cake)) {
                slowSearchStarted.complete(Unit)
                slowSearchCanFinish.await()
            }
            found.map { FoundTransaction(it.title?.value) }
        }
        coEvery { baseCurrencyAct(Unit) } returns "USD"
        coEvery { accountsAct(Unit) } returns persistentListOf()
        coEvery { categoryRepository.findAll() } returns emptyList()
        every { features.showAccountColorsInTransactions } returns mockk(relaxed = true)

        viewModel = SearchViewModel(
            trnsWithDateDivsAct = trnsWithDateDivsAct,
            accountsAct = accountsAct,
            categoryRepository = categoryRepository,
            baseCurrencyAct = baseCurrencyAct,
            allTrnsAct = allTrnsAct,
            features = features,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a slow search for an earlier query doesn't replace the latest results`() = runTest {
        moleculeFlow(mode = RecompositionMode.Immediate) { viewModel.uiState() }.test {
            awaitResults("Coffee", "Cake", "Tea")

            viewModel.onEvent(SearchEvent.Search("c"))
            slowSearchStarted.await()
            viewModel.onEvent(SearchEvent.Search("coffee"))
            awaitResults("Coffee")

            slowSearchCanFinish.complete(Unit)
            // The search runs on real threads, so wait in real time for it to finish
            withContext(Dispatchers.Default) { delay(500) }

            cancelAndConsumeRemainingEvents()
                .filterIsInstance<Event.Item<SearchState>>()
                .forEach { it.value.foundTitles() shouldBe listOf("Coffee") }
        }
    }

    @Test
    fun `typing quickly searches only once the typing pauses`() = runTest {
        moleculeFlow(mode = RecompositionMode.Immediate) { viewModel.uiState() }.test {
            awaitResults("Coffee", "Cake", "Tea")

            listOf("c", "co", "cof", "coffee").forEach {
                viewModel.onEvent(SearchEvent.Search(it))
            }
            awaitResults("Coffee")

            cancelAndIgnoreRemainingEvents()
        }

        // Once when the screen opened, and once for "coffee"
        coVerify(exactly = 2) { allTrnsAct(Unit) }
    }

    @Test
    fun `planned payments that haven't been paid are left out`() = runTest {
        moleculeFlow(mode = RecompositionMode.Immediate) { viewModel.uiState() }.test {
            val everything = awaitResultsOtherThan(emptyList())
            everything shouldBe listOf("Coffee", "Cake", "Tea")

            viewModel.onEvent(SearchEvent.Search("coffee"))
            awaitResultsOtherThan(everything) shouldBe listOf("Coffee")

            cancelAndIgnoreRemainingEvents()
        }
    }

    private suspend fun ReceiveTurbine<SearchState>.awaitResults(vararg titles: String) {
        do {
            val found = awaitItem().foundTitles()
        } while (found != titles.toList())
    }

    private suspend fun ReceiveTurbine<SearchState>.awaitResultsOtherThan(
        current: List<String?>,
    ): List<String?> {
        var found: List<String?>
        do {
            found = awaitItem().foundTitles()
        } while (found == current)
        return found
    }

    private fun SearchState.foundTitles(): List<String?> =
        transactions.map { (it as FoundTransaction).title }

    private data class FoundTransaction(val title: String?) : TransactionHistoryItem

    private fun expense(
        title: String,
        time: Instant = Instant.parse("2026-12-01T12:00:00Z"),
        settled: Boolean = true,
    ): Transaction = Expense(
        id = TransactionId(UUID.randomUUID()),
        title = NotBlankTrimmedString.unsafe(title),
        description = null,
        category = null,
        time = time,
        settled = settled,
        metadata = TransactionMetadata(
            recurringRuleId = null,
            paidForDateTime = null,
            loanRecordId = null,
        ),
        tags = emptyList(),
        value = PositiveValue(PositiveDouble.unsafe(1.0), AssetCode.USD),
        account = AccountId(UUID.randomUUID()),
    )
}
