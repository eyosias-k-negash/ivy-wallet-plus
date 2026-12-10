package com.ivy.legacy.sms

import com.ivy.base.model.TransactionType
import com.ivy.legacy.datamodel.Account
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.Test

class SmsAccountMatcherTest {

    private val amountRegex = """USD\s*([\d,.]+)"""

    private fun account(
        name: String,
        sender: String?,
        simId: Int? = null,
        listening: Boolean = false,
        regex: String? = amountRegex,
    ) = Account(
        name = name,
        color = 0,
        smsSenderPhone = sender,
        smsSubscriptionId = simId,
        smsAutoListenEnabled = listening,
        smsParsingRegex = regex,
    )

    private fun candidates(
        accounts: List<Account>,
        sender: String = "BANK",
        contactName: String? = null,
        simId: Int? = null,
        preferred: Account? = null,
    ) = SmsAccountMatcher.candidates(accounts, sender, contactName, simId, preferred?.id).map { it.name }

    @Test
    fun `an empty or missing sender filter matches no SMS`() {
        val accounts = listOf(account("Blank", ""), account("Spaces", "  "), account("None", null))

        candidates(accounts) shouldBe emptyList()
    }

    @Test
    fun `the sender filter matches the number or the contact name`() {
        val accounts = listOf(account("Bank", "bank"), account("Saved", "My Bank"), account("Other", "Telco"))

        candidates(accounts, sender = "BANK") shouldBe listOf("Bank")
        candidates(accounts, sender = "+251900", contactName = "My Bank Alerts") shouldBe listOf("Bank", "Saved")
    }

    @Test
    fun `an account on another SIM doesn't take the SMS, unless the SIM is unknown`() {
        val accounts = listOf(account("Sim1", "BANK", simId = 1), account("Sim2", "BANK", simId = 2))

        candidates(accounts, simId = 2) shouldBe listOf("Sim2")
        candidates(accounts, simId = null) shouldBe listOf("Sim1", "Sim2")
    }

    @Test
    fun `the picked account comes first, then accounts that listen for SMS`() {
        val quiet = account("Quiet", "BANK")
        val listening = account("Listening", "BANK", listening = true)
        val picked = account("Picked", "BANK")
        val accounts = listOf(quiet, listening, picked)

        candidates(accounts) shouldBe listOf("Listening", "Quiet", "Picked")
        candidates(accounts, preferred = picked) shouldBe listOf("Picked", "Listening", "Quiet")
    }

    @Test
    fun `parse reads the SMS with the matching account's settings`() {
        val accounts = listOf(account("Telco", "TELCO"), account("Bank", "BANK"))

        val parse = SmsAccountMatcher.parse(
            accounts = accounts,
            sender = "BANK",
            contactName = null,
            subscriptionId = null,
            body = "Your account was debited with USD 1,250.50 at Shop.",
            receivedAtMillis = 1_000L,
            preferredAccountId = null,
        ).shouldNotBeNull()

        parse.account.name shouldBe "Bank"
        val transaction = parse.result.transaction.shouldNotBeNull()
        transaction.amount shouldBe 1250.50
        transaction.type shouldBe TransactionType.EXPENSE
        transaction.dateTimeMillis shouldBe 1_000L
    }

    @Test
    fun `parse skips an account whose settings can't read the SMS`() {
        val broken = account("Broken", "BANK", regex = """GBP\s*([\d.]+)""")
        val working = account("Working", "BANK")

        val parse = SmsAccountMatcher.parse(
            accounts = listOf(broken, working),
            sender = "BANK",
            contactName = null,
            subscriptionId = null,
            body = "USD 30 credited.",
            receivedAtMillis = 0L,
            preferredAccountId = broken.id,
        ).shouldNotBeNull()

        parse.account.name shouldBe "Working"
        parse.result.transaction.shouldNotBeNull().type shouldBe TransactionType.INCOME
    }

    @Test
    fun `parse gives the best account's failure when none can read the SMS`() {
        val picked = account("Picked", "BANK", regex = """GBP\s*([\d.]+)""")
        val other = account("Other", "BANK", regex = """EUR\s*([\d.]+)""")

        val parse = SmsAccountMatcher.parse(
            accounts = listOf(other, picked),
            sender = "BANK",
            contactName = null,
            subscriptionId = null,
            body = "USD 30 credited.",
            receivedAtMillis = 0L,
            preferredAccountId = picked.id,
        ).shouldNotBeNull()

        parse.account.name shouldBe "Picked"
        parse.result.transaction.shouldBeNull()
        parse.result.failure shouldBe "Master regex didn't match"
    }

    @Test
    fun `parse is null when no account takes the SMS`() {
        SmsAccountMatcher.parse(
            accounts = listOf(account("Bank", "BANK")),
            sender = "TELCO",
            contactName = null,
            subscriptionId = null,
            body = "USD 30 credited.",
            receivedAtMillis = 0L,
            preferredAccountId = null,
        ).shouldBeNull()
    }

    @Test
    fun `the account's capture menu is passed to the parser`() {
        val rules = Account(
            name = "Bank",
            color = 0,
            smsParsingRegex = "m",
            useMultiRegex = true,
            smsIncomeRegex = "i",
            smsExpenseRegex = "e",
            smsAmountRegex = "a",
            smsDateTimeRegex = "d",
            smsDescriptionRegex = "s",
            smsBalanceRegex = "b",
            smsFeeRegex = "f",
            smsCaptureDate = false,
            smsCaptureDescription = false,
            smsCaptureBalance = false,
            smsCaptureFee = true,
        ).smsParsingRules()

        rules shouldBe SmsParsingRules(
            masterRegex = "m",
            useMultiRegex = true,
            incomeRegex = "i",
            expenseRegex = "e",
            amountRegex = "a",
            dateTimeRegex = "d",
            descriptionRegex = "s",
            balanceRegex = "b",
            feeRegex = "f",
            captureDate = false,
            captureDescription = false,
            captureBalance = false,
            captureFee = true,
        )
    }
}
