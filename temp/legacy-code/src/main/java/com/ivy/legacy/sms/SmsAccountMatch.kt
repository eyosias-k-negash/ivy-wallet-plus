package com.ivy.legacy.sms

import com.ivy.legacy.datamodel.Account
import java.util.UUID

/** The regexes and Capture menu saved on this account. */
fun Account.smsParsingRules(): SmsParsingRules = SmsParsingRules(
    masterRegex = smsParsingRegex,
    useMultiRegex = useMultiRegex,
    incomeRegex = smsIncomeRegex,
    expenseRegex = smsExpenseRegex,
    amountRegex = smsAmountRegex,
    dateTimeRegex = smsDateTimeRegex,
    descriptionRegex = smsDescriptionRegex,
    balanceRegex = smsBalanceRegex,
    feeRegex = smsFeeRegex,
    captureDate = smsCaptureDate,
    captureDescription = smsCaptureDescription,
    captureBalance = smsCaptureBalance,
    captureFee = smsCaptureFee,
)

/** An SMS read with the SMS settings of [account]. */
data class SmsAccountParse(
    val account: Account,
    val result: SmsParseResult,
)

/** Finds the account an SMS from the inbox belongs to, for loading it into a new transaction. */
object SmsAccountMatcher {
    /**
     * Whether [account] takes SMS from [sender] on the SIM [subscriptionId].
     *
     * Same sender and SIM checks as the receiver, except that an empty sender filter matches
     * nothing here: accounts saved from the form store "" when no sender was set, and those
     * would otherwise claim every SMS. Auto-listen doesn't have to be on.
     */
    fun accepts(account: Account, sender: String, contactName: String?, subscriptionId: Int?): Boolean {
        val senderFilter = account.smsSenderPhone
        val senderOk = !senderFilter.isNullOrBlank() && SmsParser.senderMatches(senderFilter, sender, contactName)
        // An SMS without SIM info may have come in on the account's SIM.
        val simOk = account.smsSubscriptionId == null || subscriptionId == null ||
            account.smsSubscriptionId == subscriptionId
        return senderOk && simOk
    }

    /**
     * The accounts that take the SMS, best first: [preferredAccountId] (the one already picked),
     * then accounts that listen for SMS, then the rest in their usual order.
     */
    fun candidates(
        accounts: List<Account>,
        sender: String,
        contactName: String?,
        subscriptionId: Int?,
        preferredAccountId: UUID?,
    ): List<Account> = accounts
        .filter { accepts(it, sender, contactName, subscriptionId) }
        .sortedWith(compareBy({ it.id != preferredAccountId }, { !it.smsAutoListenEnabled }))

    /**
     * Reads the SMS with each candidate's SMS settings and returns the first that gives a
     * transaction, else the best candidate's failure. Null when no account takes the SMS.
     */
    @Suppress("LongParameterList")
    fun parse(
        accounts: List<Account>,
        sender: String,
        contactName: String?,
        subscriptionId: Int?,
        body: String,
        receivedAtMillis: Long,
        preferredAccountId: UUID?,
    ): SmsAccountParse? {
        val parses = candidates(accounts, sender, contactName, subscriptionId, preferredAccountId)
            .asSequence()
            .map { account ->
                SmsAccountParse(
                    account = account,
                    result = SmsParser.parse(
                        body = body,
                        rules = account.smsParsingRules(),
                        accountName = account.name,
                        receivedAtMillis = receivedAtMillis,
                    )
                )
            }
        var first: SmsAccountParse? = null
        for (parse in parses) {
            if (parse.result.transaction != null) return parse
            if (first == null) first = parse
        }
        return first
    }
}
