package com.ivy.reports

import com.ivy.data.model.Category
import com.ivy.data.model.CategoryId
import com.ivy.data.model.TagId
import com.ivy.domain.reports.SavedReport
import com.ivy.domain.reports.SavedReportId
import com.ivy.domain.reports.SavedReportPeriod
import com.ivy.legacy.data.model.FromToTimeRange
import com.ivy.legacy.data.model.LastNTimeRange
import com.ivy.legacy.data.model.Month
import com.ivy.legacy.data.model.TimePeriod
import com.ivy.legacy.datamodel.Account
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.util.UUID

/** How far ahead an "all time" period reaches, matching the period chooser's "All time". */
private val AllTimeLookAhead: Duration = Duration.ofHours(24)

/**
 * Turns the filter on screen into a [SavedReport]. Ids are sorted, so the same selection
 * always gives the same report, whatever order it was picked in.
 *
 * @param allCategories every category the filter could pick, including [uncategorizedId].
 * @param rollingMonth store a month period relative to [currentMonth], so the report
 * moves with the calendar instead of staying on the month it was saved with.
 * @param currentMonth the current month, as `TimePeriod.currentMonth(startDayOfMonth)`.
 */
fun ReportFilter.toSavedReport(
    id: SavedReportId,
    name: String,
    allAccounts: List<Account>,
    allCategories: List<Category>,
    uncategorizedId: CategoryId,
    rollingMonth: Boolean,
    currentMonth: TimePeriod,
    transfersAsIncomeExpense: Boolean,
    now: Instant,
): SavedReport {
    val accountIds = accounts.map { it.id }.toSet()
    val categoryIds = categories.map { it.id }.toSet()
    return SavedReport(
        id = id,
        name = name,
        transactionTypes = trnTypes.distinct().sorted(),
        period = period?.toSavedPeriod(rollingMonth, currentMonth, now),
        allAccounts = allAccounts.isNotEmpty() && accountIds.containsAll(allAccounts.map { it.id }),
        accountIds = accounts.map { it.id.toString() }.sorted(),
        allCategories = allCategories.isNotEmpty() &&
            categoryIds.containsAll(allCategories.map { it.id }),
        categoryIds = categories.filter { it.id != uncategorizedId }
            .map { it.id.value.toString() }
            .sorted(),
        includeUncategorized = uncategorizedId in categoryIds,
        minAmount = minAmount,
        maxAmount = maxAmount,
        includeKeywords = includeKeywords,
        excludeKeywords = excludeKeywords,
        includedTagIds = includedTags.map { it.value.toString() }.distinct().sorted(),
        excludedTagIds = excludedTags.map { it.value.toString() }.distinct().sorted(),
        transfersAsIncomeExpense = transfersAsIncomeExpense,
    )
}

/**
 * Rebuilds the filter from a [SavedReport] with today's accounts, categories and tags.
 * Accounts, categories and tags deleted since saving are left out.
 *
 * @param currentCategories every category the filter can pick, including [uncategorized].
 */
fun SavedReport.toReportFilter(
    currentAccounts: List<Account>,
    currentCategories: List<Category>,
    uncategorized: Category,
    existingTagIds: Set<TagId>,
    baseCurrency: String,
    currentMonth: TimePeriod,
    now: Instant,
    monthOf: (Int) -> Month = Month::fromMonthValue,
): ReportFilter = ReportFilter(
    trnTypes = transactionTypes,
    period = period?.toTimePeriod(currentMonth, now, monthOf),
    accounts = if (allAccounts) {
        currentAccounts
    } else {
        currentAccounts.filter { it.id.toString() in accountIds }
    },
    categories = if (allCategories) {
        currentCategories
    } else {
        currentCategories.filter {
            if (it.id == uncategorized.id) {
                includeUncategorized
            } else {
                it.id.value.toString() in categoryIds
            }
        }
    },
    currency = baseCurrency,
    minAmount = minAmount,
    maxAmount = maxAmount,
    includeKeywords = includeKeywords,
    excludeKeywords = excludeKeywords,
    includedTags = includedTagIds.toExistingTagIds(existingTagIds),
    excludedTags = excludedTagIds.toExistingTagIds(existingTagIds),
)

fun TimePeriod.toSavedPeriod(
    rollingMonth: Boolean,
    currentMonth: TimePeriod,
    now: Instant,
): SavedReportPeriod? {
    val selectedMonth = month
    val fromTo = fromToRange
    val lastN = lastNRange
    return when {
        selectedMonth != null -> {
            val selected = YearMonth.of(
                year ?: currentMonth.yearMonth().year,
                selectedMonth.monthValue
            )
            if (rollingMonth) {
                SavedReportPeriod.RelativeMonth(
                    offset = currentMonth.yearMonth().monthsUntil(selected)
                )
            } else {
                SavedReportPeriod.FixedMonth(month = selected.monthValue, year = selected.year)
            }
        }

        fromTo != null -> if (fromTo.isAllTime(now)) {
            SavedReportPeriod.AllTime
        } else {
            SavedReportPeriod.Range(
                fromEpochMillis = fromTo.from?.toEpochMilli(),
                toEpochMillis = fromTo.to?.toEpochMilli(),
            )
        }

        lastN != null -> SavedReportPeriod.LastN(
            n = lastN.periodN,
            intervalType = lastN.periodType,
        )

        else -> null
    }
}

fun SavedReportPeriod.toTimePeriod(
    currentMonth: TimePeriod,
    now: Instant,
    monthOf: (Int) -> Month = Month::fromMonthValue,
): TimePeriod = when (this) {
    is SavedReportPeriod.FixedMonth -> TimePeriod(month = monthOf(month), year = year)
    is SavedReportPeriod.RelativeMonth -> {
        val target = currentMonth.yearMonth().plusMonths(offset.toLong())
        TimePeriod(month = monthOf(target.monthValue), year = target.year)
    }

    is SavedReportPeriod.Range -> TimePeriod(
        fromToRange = FromToTimeRange(
            from = fromEpochMillis?.let(Instant::ofEpochMilli),
            to = toEpochMillis?.let(Instant::ofEpochMilli),
        )
    )

    is SavedReportPeriod.LastN -> TimePeriod(
        lastNRange = LastNTimeRange(periodN = n, periodType = intervalType)
    )

    SavedReportPeriod.AllTime -> TimePeriod(
        fromToRange = FromToTimeRange(from = null, to = now.plus(AllTimeLookAhead))
    )
}

/** The period chooser's "All time" is a range with no start that ends in the future. */
private fun FromToTimeRange.isAllTime(now: Instant): Boolean {
    val end = to
    return from == null && end != null && end.isAfter(now)
}

private fun TimePeriod.yearMonth(): YearMonth = YearMonth.of(
    requireNotNull(year) { "The current month period must have a year" },
    requireNotNull(month) { "The current month period must have a month" }.monthValue,
)

private fun YearMonth.monthsUntil(other: YearMonth): Int =
    (other.year - year) * MonthsInYear + (other.monthValue - monthValue)

private const val MonthsInYear = 12

private fun List<String>.toExistingTagIds(existing: Set<TagId>): List<TagId> =
    mapNotNull { raw -> runCatching { TagId(UUID.fromString(raw)) }.getOrNull() }
        .filter { it in existing }
