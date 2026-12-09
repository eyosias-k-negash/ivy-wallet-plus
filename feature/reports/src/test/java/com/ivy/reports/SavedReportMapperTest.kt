package com.ivy.reports

import com.ivy.base.model.TransactionType
import com.ivy.data.model.Category
import com.ivy.data.model.CategoryId
import com.ivy.data.model.IntervalType
import com.ivy.data.model.TagId
import com.ivy.data.model.primitive.ColorInt
import com.ivy.data.model.primitive.NotBlankTrimmedString
import com.ivy.domain.reports.SavedReport
import com.ivy.domain.reports.SavedReportId
import com.ivy.domain.reports.SavedReportPeriod
import com.ivy.legacy.data.model.FromToTimeRange
import com.ivy.legacy.data.model.LastNTimeRange
import com.ivy.legacy.data.model.Month
import com.ivy.legacy.data.model.TimePeriod
import com.ivy.legacy.datamodel.Account
import io.kotest.matchers.shouldBe
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class SavedReportMapperTest {

    private val now = Instant.parse("2026-12-10T12:00:00Z")
    private val december2026 = period(month = 12, year = 2026)

    private val cash = Account(name = "Cash", color = 0, orderNum = 0.0)
    private val bank = Account(name = "Bank", color = 0, orderNum = 1.0)
    private val food = category("Food")
    private val rent = category("Rent")
    private val uncategorized = category("Unspecified")
    private val groceriesTag = TagId(UUID.randomUUID())

    private val allAccounts = listOf(cash, bank)
    private val allCategories = listOf(uncategorized, food, rent)

    @Test
    fun `a rolling month is stored relative to the current month`() {
        val saved = filter(period = period(month = 11, year = 2026)).save(rollingMonth = true)

        saved.period shouldBe SavedReportPeriod.RelativeMonth(offset = -1)
    }

    @Test
    fun `a rolling month opens relative to the month it's opened in`() {
        val saved = filter(period = period(month = 11, year = 2026)).save(rollingMonth = true)

        val opened = saved.open(currentMonth = period(month = 2, year = 2027))

        opened.period?.month?.monthValue shouldBe 1
        opened.period?.year shouldBe 2027
    }

    @Test
    fun `a rolling month counts across the new year`() {
        val saved = filter(period = period(month = 12, year = 2026))
            .save(rollingMonth = true, currentMonth = period(month = 1, year = 2027))

        saved.period shouldBe SavedReportPeriod.RelativeMonth(offset = -1)
    }

    @Test
    fun `a fixed month always opens on the same month`() {
        val saved = filter(period = period(month = 3, year = 2026)).save(rollingMonth = false)

        val opened = saved.open(currentMonth = period(month = 8, year = 2027))

        saved.period shouldBe SavedReportPeriod.FixedMonth(month = 3, year = 2026)
        opened.period?.month?.monthValue shouldBe 3
        opened.period?.year shouldBe 2026
    }

    @Test
    fun `all time is saved as all time and reaches past the day it's opened`() {
        val allTime = TimePeriod(
            fromToRange = FromToTimeRange(from = null, to = now.plus(Duration.ofHours(24)))
        )
        val saved = filter(period = allTime).save()
        val later = now.plus(Duration.ofDays(30))

        val opened = saved.open(now = later)

        saved.period shouldBe SavedReportPeriod.AllTime
        opened.period?.fromToRange shouldBe FromToTimeRange(
            from = null,
            to = later.plus(Duration.ofHours(24))
        )
    }

    @Test
    fun `a custom range keeps its dates`() {
        val from = Instant.parse("2026-01-01T00:00:00Z")
        val to = Instant.parse("2026-06-30T23:59:59Z")
        val saved = filter(period = TimePeriod(fromToRange = FromToTimeRange(from, to))).save()

        saved.open().period?.fromToRange shouldBe FromToTimeRange(from, to)
    }

    @Test
    fun `last N is kept as last N`() {
        val lastTwoWeeks = TimePeriod(lastNRange = LastNTimeRange(2, IntervalType.WEEK))
        val saved = filter(period = lastTwoWeeks).save()

        saved.period shouldBe SavedReportPeriod.LastN(n = 2, intervalType = IntervalType.WEEK)
        saved.open().period shouldBe lastTwoWeeks
    }

    @Test
    fun `selecting every account includes accounts created later`() {
        val saved = filter(accounts = allAccounts).save()
        val savings = Account(name = "Savings", color = 0, orderNum = 2.0)

        val opened = saved.open(accounts = allAccounts + savings)

        saved.allAccounts shouldBe true
        opened.accounts shouldBe allAccounts + savings
    }

    @Test
    fun `some accounts stay those accounts, minus deleted ones`() {
        val saved = filter(accounts = listOf(cash)).save()
        val savings = Account(name = "Savings", color = 0, orderNum = 2.0)

        saved.allAccounts shouldBe false
        saved.open(accounts = allAccounts + savings).accounts shouldBe listOf(cash)
        saved.open(accounts = listOf(bank)).accounts shouldBe emptyList()
    }

    @Test
    fun `the same selection in a different order saves the same report`() {
        val inOrder = filter(accounts = listOf(cash, bank), categories = listOf(food, rent))
        val reversed = filter(accounts = listOf(bank, cash), categories = listOf(rent, food))

        inOrder.save() shouldBe reversed.save()
        inOrder.copy(includedTags = listOf(groceriesTag, groceriesTag)).save() shouldBe
            inOrder.copy(includedTags = listOf(groceriesTag)).save()
    }

    @Test
    fun `uncategorized survives a new placeholder category id`() {
        val saved = filter(categories = listOf(uncategorized, food)).save()
        val newPlaceholder = category("Unspecified")

        val opened = saved.open(
            categories = listOf(newPlaceholder, food, rent),
            uncategorizedNow = newPlaceholder
        )

        saved.allCategories shouldBe false
        saved.includeUncategorized shouldBe true
        saved.categoryIds shouldBe listOf(food.id.value.toString())
        opened.categories shouldBe listOf(newPlaceholder, food)
    }

    @Test
    fun `selecting every category includes categories created later`() {
        val saved = filter(categories = allCategories).save()
        val travel = category("Travel")

        saved.allCategories shouldBe true
        saved.open(categories = allCategories + travel).categories shouldBe allCategories + travel
    }

    @Test
    fun `deleted tags are dropped`() {
        val deletedTag = TagId(UUID.randomUUID())
        val saved = filter().copy(
            includedTags = listOf(groceriesTag, deletedTag),
            excludedTags = listOf(deletedTag)
        ).save()

        val opened = saved.open(existingTags = setOf(groceriesTag))

        opened.includedTags shouldBe listOf(groceriesTag)
        opened.excludedTags shouldBe emptyList()
    }

    @Test
    fun `everything else comes back as it was saved`() {
        val original = filter(accounts = listOf(bank), categories = listOf(rent)).copy(
            trnTypes = listOf(TransactionType.EXPENSE, TransactionType.TRANSFER),
            minAmount = 10.0,
            maxAmount = 500.0,
            includeKeywords = listOf("rent"),
            excludeKeywords = listOf("deposit"),
            includedTags = listOf(groceriesTag),
        )

        val saved = original.save(transfersAsIncomeExpense = true)
        val opened = saved.open()

        saved.transfersAsIncomeExpense shouldBe true
        opened.copy(id = original.id) shouldBe original
        opened.save(transfersAsIncomeExpense = true) shouldBe saved
    }

    private fun filter(
        period: TimePeriod = december2026,
        accounts: List<Account> = allAccounts,
        categories: List<Category> = allCategories,
    ) = ReportFilter(
        trnTypes = listOf(TransactionType.EXPENSE),
        period = period,
        accounts = accounts,
        categories = categories,
        currency = "USD",
        minAmount = null,
        maxAmount = null,
        includeKeywords = emptyList(),
        excludeKeywords = emptyList(),
        includedTags = emptyList(),
        excludedTags = emptyList(),
    )

    private fun ReportFilter.save(
        rollingMonth: Boolean = true,
        currentMonth: TimePeriod = december2026,
        transfersAsIncomeExpense: Boolean = false,
    ): SavedReport = toSavedReport(
        id = SavedReportId("report"),
        name = "Groceries",
        allAccounts = allAccounts,
        allCategories = allCategories,
        uncategorizedId = uncategorized.id,
        rollingMonth = rollingMonth,
        currentMonth = currentMonth,
        transfersAsIncomeExpense = transfersAsIncomeExpense,
        now = now,
    )

    private fun SavedReport.open(
        accounts: List<Account> = this@SavedReportMapperTest.allAccounts,
        categories: List<Category> = this@SavedReportMapperTest.allCategories,
        uncategorizedNow: Category = uncategorized,
        existingTags: Set<TagId> = setOf(groceriesTag),
        currentMonth: TimePeriod = december2026,
        now: Instant = this@SavedReportMapperTest.now,
    ): ReportFilter = toReportFilter(
        currentAccounts = accounts,
        currentCategories = categories,
        uncategorized = uncategorizedNow,
        existingTagIds = existingTags,
        baseCurrency = "USD",
        currentMonth = currentMonth,
        now = now,
        monthOf = ::month,
    )

    private fun period(month: Int, year: Int) = TimePeriod(month = month(month), year = year)

    private fun month(value: Int) = Month(monthValue = value, name = "Month $value")

    private fun category(name: String) = Category(
        id = CategoryId(UUID.randomUUID()),
        name = NotBlankTrimmedString.unsafe(name),
        color = ColorInt(0),
        icon = null,
        orderNum = 0.0,
    )
}
