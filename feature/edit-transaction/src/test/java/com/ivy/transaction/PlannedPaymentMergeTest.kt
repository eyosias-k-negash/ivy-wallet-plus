package com.ivy.transaction

import com.ivy.data.model.CategoryId
import com.ivy.data.model.Location
import com.ivy.data.model.TagId
import io.kotest.matchers.shouldBe
import org.junit.Test
import java.util.UUID

class PlannedPaymentMergeTest {

    private val groceries = CategoryId(UUID.randomUUID())
    private val rent = CategoryId(UUID.randomUUID())
    private val autoTag = TagId(UUID.randomUUID())
    private val homeTag = TagId(UUID.randomUUID())
    private val billsTag = TagId(UUID.randomUUID())
    private val bankBranch = Location(lat = 40.7128, lng = -74.0060)
    private val landlord = Location(lat = 34.0522, lng = -118.2437)

    private val sms = MergeableFields(
        title = "Example Bank debit",
        description = "Card ending 0000",
        categoryId = groceries,
        tagIds = listOf(autoTag),
        attachmentUrl = "/files/attachments/receipt.jpg",
        location = bankBranch,
    )

    private val planned = MergeableFields(
        title = "Rent",
        description = "December rent",
        categoryId = rent,
        tagIds = listOf(homeTag, billsTag),
        attachmentUrl = "/files/attachments/lease.jpg",
        location = landlord,
    )

    private val empty = MergeableFields(
        title = null,
        description = null,
        categoryId = null,
        tagIds = emptyList(),
        attachmentUrl = null,
        location = null,
    )

    @Test
    fun `planned title, category and tags win, SMS attachment and location win`() {
        val merged = PlannedPaymentMerge.merge(incoming = sms, planned = planned)

        merged shouldBe MergeableFields(
            title = "Rent",
            description = "Card ending 0000\nDecember rent",
            categoryId = rent,
            tagIds = listOf(homeTag, billsTag),
            attachmentUrl = "/files/attachments/receipt.jpg",
            location = bankBranch,
        )
    }

    @Test
    fun `SMS values are kept where the planned payment has none`() {
        val merged = PlannedPaymentMerge.merge(incoming = sms, planned = empty)

        merged shouldBe sms
    }

    @Test
    fun `a blank planned title doesn't replace the SMS title`() {
        val merged = PlannedPaymentMerge.merge(
            incoming = sms,
            planned = planned.copy(title = "  ")
        )

        merged.title shouldBe "Example Bank debit"
    }

    @Test
    fun `planned attachment and location fill in where the SMS has none`() {
        val merged = PlannedPaymentMerge.merge(incoming = empty, planned = planned)

        merged.attachmentUrl shouldBe "/files/attachments/lease.jpg"
        merged.location shouldBe landlord
    }

    @Test
    fun `planned tags replace the SMS tags instead of adding to them`() {
        val merged = PlannedPaymentMerge.merge(
            incoming = sms,
            planned = planned.copy(tagIds = listOf(billsTag))
        )

        merged.tagIds shouldBe listOf(billsTag)
    }

    @Test
    fun `descriptions are joined SMS first, skipping blank and repeated ones`() {
        PlannedPaymentMerge.concatDescriptions(" Card ending 0000 ", "December rent") shouldBe
                "Card ending 0000\nDecember rent"
        PlannedPaymentMerge.concatDescriptions(null, "December rent") shouldBe "December rent"
        PlannedPaymentMerge.concatDescriptions("Card ending 0000", "   ") shouldBe "Card ending 0000"
        PlannedPaymentMerge.concatDescriptions("Rent", "Rent") shouldBe "Rent"
        PlannedPaymentMerge.concatDescriptions(null, "") shouldBe null
    }

    @Test
    fun `reverting an untouched merge restores every field`() {
        val merged = PlannedPaymentMerge.merge(incoming = sms, planned = planned)

        PlannedPaymentMerge.revert(current = merged, before = sms, merged = merged) shouldBe sms
    }

    @Test
    fun `reverting keeps fields changed after the merge`() {
        val merged = PlannedPaymentMerge.merge(incoming = sms, planned = planned)
        val edited = merged.copy(
            title = "Rent for December",
            // The same tags in another order still count as the merged ones
            tagIds = listOf(billsTag, homeTag),
        )

        PlannedPaymentMerge.revert(current = edited, before = sms, merged = merged) shouldBe
                sms.copy(title = "Rent for December")
    }
}
