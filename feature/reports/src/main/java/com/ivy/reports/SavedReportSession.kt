package com.ivy.reports

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ivy.base.time.TimeProvider
import com.ivy.data.model.Category
import com.ivy.data.model.TagId
import com.ivy.domain.reports.SavedReport
import com.ivy.domain.reports.SavedReportId
import com.ivy.domain.reports.SavedReportPeriod
import com.ivy.domain.reports.SavedReportsRepository
import com.ivy.legacy.IvyWalletCtx
import com.ivy.legacy.data.model.TimePeriod
import com.ivy.legacy.datamodel.Account
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import javax.inject.Inject

/** What the Reports filter can pick from right now. */
data class FilterChoices(
    val accounts: List<Account>,
    /** Every category, including [uncategorized]. */
    val categories: List<Category>,
    val uncategorized: Category,
)

data class OpenedSavedReport(
    val report: SavedReport,
    val filter: ReportFilter,
)

/**
 * Keeps track of the saved report open in Reports: opens, saves and deletes saved reports,
 * and tells whether the filter on screen still matches the one that was opened.
 */
class SavedReportSession @Inject constructor(
    private val repository: SavedReportsRepository,
    private val ivyContext: IvyWalletCtx,
    private val timeProvider: TimeProvider,
) {
    val savedReports: Flow<List<SavedReport>> = repository.savedReports

    /** The open saved report. It stays while the user edits the filter, so it can be updated. */
    var active by mutableStateOf<SavedReport?>(null)
        private set

    /**
     * [active] as it looked when opened or saved, rebuilt from the choices of that moment.
     * Comparing against it tells whether the filter has been changed.
     */
    private var baseline by mutableStateOf<SavedReport?>(null)

    /** Rebuilds the saved report's filter and makes it the open one. Null if it was deleted. */
    suspend fun open(
        id: SavedReportId,
        choices: FilterChoices,
        existingTagIds: Set<TagId>,
        baseCurrency: String,
    ): OpenedSavedReport? {
        val report = repository.findById(id) ?: return null
        val filter = report.toReportFilter(
            currentAccounts = choices.accounts,
            currentCategories = choices.categories,
            uncategorized = choices.uncategorized,
            existingTagIds = existingTagIds,
            baseCurrency = baseCurrency,
            currentMonth = currentMonth(),
            now = timeProvider.utcNow(),
        )
        active = report
        baseline = filter.toSavedReportLike(report, choices, report.transfersAsIncomeExpense)
        return OpenedSavedReport(report = report, filter = filter)
    }

    /** Saves the filter, updating the open saved report unless [asNew] is set. */
    suspend fun save(
        filter: ReportFilter,
        name: String,
        rollingMonth: Boolean,
        asNew: Boolean,
        choices: FilterChoices,
        transfersAsIncomeExpense: Boolean,
    ) {
        val report = filter.toSavedReport(
            id = active?.takeUnless { asNew }?.id ?: SavedReportId(UUID.randomUUID().toString()),
            name = name.trim(),
            allAccounts = choices.accounts,
            allCategories = choices.categories,
            uncategorizedId = choices.uncategorized.id,
            rollingMonth = rollingMonth,
            currentMonth = currentMonth(),
            transfersAsIncomeExpense = transfersAsIncomeExpense,
            now = timeProvider.utcNow(),
        )
        repository.save(report)
        active = report
        baseline = report
    }

    suspend fun deleteActive() {
        val report = active ?: return
        repository.delete(report.id)
        clear()
    }

    /** Forgets the open saved report, e.g. when the filter is cleared. */
    fun clear() {
        active = null
        baseline = null
    }

    fun isModified(
        filter: ReportFilter?,
        choices: FilterChoices,
        transfersAsIncomeExpense: Boolean,
    ): Boolean {
        val report = active
        val baseline = baseline
        if (report == null || baseline == null) return false
        return filter?.toSavedReportLike(report, choices, transfersAsIncomeExpense) != baseline
    }

    /** Maps the filter the same way [report] was saved, so the two can be compared. */
    private fun ReportFilter.toSavedReportLike(
        report: SavedReport,
        choices: FilterChoices,
        transfersAsIncomeExpense: Boolean,
    ): SavedReport = toSavedReport(
        id = report.id,
        name = report.name,
        allAccounts = choices.accounts,
        allCategories = choices.categories,
        uncategorizedId = choices.uncategorized.id,
        rollingMonth = report.period is SavedReportPeriod.RelativeMonth,
        currentMonth = currentMonth(),
        transfersAsIncomeExpense = transfersAsIncomeExpense,
        now = timeProvider.utcNow(),
    )

    private fun currentMonth(): TimePeriod = TimePeriod.currentMonth(ivyContext.startDayOfMonth)
}
