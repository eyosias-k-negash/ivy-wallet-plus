package com.ivy.domain.reports

import androidx.compose.runtime.Immutable
import com.ivy.base.model.TransactionType
import com.ivy.data.model.IntervalType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@JvmInline
@Serializable
value class SavedReportId(val value: String)

/**
 * A Reports filter the user saved under a name, so it can be opened again in one tap.
 *
 * Accounts, categories and tags are stored by id. `allAccounts` and `allCategories`
 * mean "everything", so accounts and categories created after saving are included too.
 */
@Immutable
@Serializable
data class SavedReport(
    @SerialName("id")
    val id: SavedReportId,
    @SerialName("name")
    val name: String,
    @SerialName("transactionTypes")
    val transactionTypes: List<TransactionType>,
    @SerialName("period")
    val period: SavedReportPeriod?,
    @SerialName("allAccounts")
    val allAccounts: Boolean,
    @SerialName("accountIds")
    val accountIds: List<String>,
    @SerialName("allCategories")
    val allCategories: Boolean,
    @SerialName("categoryIds")
    val categoryIds: List<String>,
    @SerialName("includeUncategorized")
    val includeUncategorized: Boolean,
    @SerialName("minAmount")
    val minAmount: Double?,
    @SerialName("maxAmount")
    val maxAmount: Double?,
    @SerialName("includeKeywords")
    val includeKeywords: List<String>,
    @SerialName("excludeKeywords")
    val excludeKeywords: List<String>,
    @SerialName("includedTagIds")
    val includedTagIds: List<String>,
    @SerialName("excludedTagIds")
    val excludedTagIds: List<String>,
    @SerialName("transfersAsIncomeExpense")
    val transfersAsIncomeExpense: Boolean,
)

@Immutable
@Serializable
sealed interface SavedReportPeriod {
    /** A fixed calendar month, e.g. March 2026. */
    @Serializable
    @SerialName("month")
    data class FixedMonth(
        @SerialName("month")
        val month: Int,
        @SerialName("year")
        val year: Int,
    ) : SavedReportPeriod

    /**
     * A month counted from the current one when the report is opened:
     * 0 is the current month, -1 the previous one.
     */
    @Serializable
    @SerialName("relative_month")
    data class RelativeMonth(
        @SerialName("offset")
        val offset: Int,
    ) : SavedReportPeriod

    /** A custom date range. A missing end means "from this date on". */
    @Serializable
    @SerialName("range")
    data class Range(
        @SerialName("fromEpochMillis")
        val fromEpochMillis: Long?,
        @SerialName("toEpochMillis")
        val toEpochMillis: Long?,
    ) : SavedReportPeriod

    /** The last N days, weeks, months or years, counted back from when it's opened. */
    @Serializable
    @SerialName("last_n")
    data class LastN(
        @SerialName("n")
        val n: Int,
        @SerialName("intervalType")
        val intervalType: IntervalType,
    ) : SavedReportPeriod

    /** Every transaction, up to the day it's opened. */
    @Serializable
    @SerialName("all_time")
    data object AllTime : SavedReportPeriod
}
