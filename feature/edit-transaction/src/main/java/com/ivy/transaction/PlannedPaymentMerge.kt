package com.ivy.transaction

import com.ivy.data.model.CategoryId
import com.ivy.data.model.Location
import com.ivy.data.model.TagId

/**
 * The fields of a transaction that merging a pending planned payment into it can change.
 */
@Suppress("DataClassTypedIDs") // Detekt can't tell that CategoryId and TagId are typed
data class MergeableFields(
    val title: String?,
    val description: String?,
    val categoryId: CategoryId?,
    val tagIds: List<TagId>,
    val attachmentUrl: String?,
    val location: Location?,
)

/**
 * Merges a pending planned payment into the transaction on the edit screen, usually one
 * created from a bank SMS, so the payment isn't recorded twice.
 *
 * The transaction on screen is the incoming side and the planned payment's transaction the
 * planned side. For each field, the source that wins is used if it has a value, otherwise the
 * other source's value is kept:
 *
 * - Account and attachment: incoming wins. The account isn't in [MergeableFields] because the
 *   transaction on screen always has one, so it never changes.
 * - Category, tags and title: planned wins. Tags are replaced as a set, not combined.
 * - Description: both, the incoming one first, each on its own line.
 * - Location: incoming wins.
 *
 * Amount, date and type aren't merged either: the incoming transaction is what really happened.
 */
object PlannedPaymentMerge {

    fun merge(incoming: MergeableFields, planned: MergeableFields): MergeableFields =
        MergeableFields(
            title = planned.title.takeUnless { it.isNullOrBlank() } ?: incoming.title,
            description = concatDescriptions(incoming.description, planned.description),
            categoryId = planned.categoryId ?: incoming.categoryId,
            tagIds = planned.tagIds.ifEmpty { incoming.tagIds },
            attachmentUrl = incoming.attachmentUrl ?: planned.attachmentUrl,
            location = incoming.location ?: planned.location,
        )

    /**
     * Joins both descriptions, the incoming one first. Blank ones are left out, and two equal
     * ones are kept once.
     */
    fun concatDescriptions(incoming: String?, planned: String?): String? =
        listOfNotNull(incoming, planned)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(separator = "\n")
            .ifEmpty { null }

    /**
     * Undoes a merge when another planned payment, or none, is picked. A field goes back to
     * its value [before] the merge if it still has its [merged] value. A field changed since
     * the merge keeps the change.
     */
    fun revert(
        current: MergeableFields,
        before: MergeableFields,
        merged: MergeableFields,
    ): MergeableFields = MergeableFields(
        title = if (current.title == merged.title) before.title else current.title,
        description = if (current.description == merged.description) {
            before.description
        } else {
            current.description
        },
        categoryId = if (current.categoryId == merged.categoryId) {
            before.categoryId
        } else {
            current.categoryId
        },
        tagIds = if (current.tagIds.toSet() == merged.tagIds.toSet()) {
            before.tagIds
        } else {
            current.tagIds
        },
        attachmentUrl = if (current.attachmentUrl == merged.attachmentUrl) {
            before.attachmentUrl
        } else {
            current.attachmentUrl
        },
        location = if (current.location == merged.location) before.location else current.location,
    )
}
