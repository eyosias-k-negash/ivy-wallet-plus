package com.ivy.reports

import android.content.Context
import com.ivy.data.model.Transaction
import com.ivy.domain.reports.SavedReportId
import com.ivy.navigation.ReportScreen

sealed class ReportScreenEvent {
    data class OnFilter(val filter: ReportFilter?) : ReportScreenEvent()
    data class OnExport(val context: Context) : ReportScreenEvent()
    data class OnPayOrGet(val transaction: Transaction) : ReportScreenEvent()
    data class SkipTransaction(val transaction: Transaction) : ReportScreenEvent()
    data class SkipTransactions(val transactions: List<Transaction>) : ReportScreenEvent()
    data class OnUpcomingExpanded(val upcomingExpanded: Boolean) : ReportScreenEvent()
    data class OnOverdueExpanded(val overdueExpanded: Boolean) : ReportScreenEvent()
    data class OnFilterOverlayVisible(val filterOverlayVisible: Boolean) : ReportScreenEvent()
    data class OnTagSearch(val data: String) : ReportScreenEvent()
    data class OnTreatTransfersAsIncomeExpense(val transfersAsIncomeExpense: Boolean) :
        ReportScreenEvent()
    data class OnScreenOpened(val screen: ReportScreen) : ReportScreenEvent()

    @Suppress("DataClassTypedIDs") // savedReportId is typed; the rule flags any "...Id" name
    data class OpenSavedReport(val savedReportId: SavedReportId) : ReportScreenEvent()
    data class SaveReport(
        val name: String,
        val rollingMonth: Boolean,
        val asNew: Boolean,
    ) : ReportScreenEvent()

    data object DeleteActiveSavedReport : ReportScreenEvent()

    @Deprecated("Uses legacy Transaction")
    data class SkipTransactionsLegacy(val transactions: List<com.ivy.base.legacy.Transaction>) :
        ReportScreenEvent()

    @Deprecated("Uses legacy Transaction")
    data class SkipTransactionLegacy(val transaction: com.ivy.base.legacy.Transaction) :
        ReportScreenEvent()

    @Deprecated("Uses legacy Transaction")
    data class OnPayOrGetLegacy(val transaction: com.ivy.base.legacy.Transaction) :
        ReportScreenEvent()
}
