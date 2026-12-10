package com.ivy.transaction

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ivy.base.model.TransactionType
import com.ivy.data.model.TransactionId
import com.ivy.design.api.LocalTimeFormatter
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.legacy.IvyWalletComponentPreview
import com.ivy.legacy.utils.format
import com.ivy.ui.R
import com.ivy.ui.time.TimeFormatter
import com.ivy.wallet.ui.theme.components.IvyIcon
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import java.time.Instant
import java.util.UUID

private const val DropdownWidthFraction = 0.9f

/** A pending planned payment that the transaction on the edit screen can be merged with */
@Immutable
@Suppress("DataClassTypedIDs") // Detekt can't tell that TransactionId is typed
data class PendingPlannedPayment(
    val id: TransactionId,
    val type: TransactionType,
    /** The planned payment's title, else its category's name */
    val title: String?,
    val amount: Double,
    val currency: String,
    val dueDate: Instant,
    val overdue: Boolean,
)

/**
 * Picks a pending planned payment to merge into the transaction, so the payment isn't
 * recorded twice. Merging happens when the transaction is saved.
 */
@Composable
fun PlannedPaymentMergePane(
    plannedPayments: ImmutableList<PendingPlannedPayment>,
    selected: PendingPlannedPayment?,
    editMode: Boolean,
    onSelect: (TransactionId?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(UI.shapes.r4)
                    .background(UI.colors.medium, UI.shapes.r4)
                    .clickable { expanded = true }
                    .padding(vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(Modifier.width(16.dp))

                IvyIcon(icon = R.drawable.ic_planned_payments)

                Spacer(Modifier.width(8.dp))

                val titleStyle = UI.typo.b2.style(
                    color = UI.colors.pureInverse,
                    fontWeight = FontWeight.Bold
                )
                if (selected != null) {
                    PlannedPaymentText(
                        modifier = Modifier.weight(1f),
                        payment = selected,
                        titleStyle = titleStyle,
                        detailsStyle = UI.typo.nC.style(
                            color = UI.colors.mediumInverse,
                            fontWeight = FontWeight.Normal
                        )
                    )
                } else {
                    Text(
                        modifier = Modifier.weight(1f),
                        text = stringResource(R.string.merge_with_planned_payment),
                        style = titleStyle
                    )
                }

                Spacer(Modifier.width(8.dp))

                IvyIcon(
                    modifier = Modifier.height(12.dp),
                    icon = R.drawable.ic_expandarrow,
                    tint = UI.colors.pureInverse
                )

                Spacer(Modifier.width(24.dp))
            }

            PlannedPaymentsDropdown(
                expanded = expanded,
                plannedPayments = plannedPayments,
                hasSelection = selected != null,
                onSelect = {
                    expanded = false
                    onSelect(it)
                },
                onDismiss = { expanded = false }
            )
        }

        if (selected != null) {
            Spacer(Modifier.height(8.dp))

            Text(
                modifier = Modifier.padding(horizontal = 24.dp),
                text = stringResource(
                    if (editMode) {
                        R.string.planned_payment_merge_hint_edit
                    } else {
                        R.string.planned_payment_merge_hint_new
                    }
                ),
                style = UI.typo.nC.style(
                    color = UI.colors.mediumInverse,
                    fontWeight = FontWeight.Normal
                )
            )
        }
    }
}

@Composable
private fun PlannedPaymentsDropdown(
    expanded: Boolean,
    plannedPayments: ImmutableList<PendingPlannedPayment>,
    hasSelection: Boolean,
    onSelect: (TransactionId?) -> Unit,
    onDismiss: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(DropdownWidthFraction)
    ) {
        if (plannedPayments.isEmpty()) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.no_pending_planned_payments)) },
                onClick = onDismiss,
                enabled = false
            )
        }

        plannedPayments.forEach { payment ->
            DropdownMenuItem(
                text = {
                    PlannedPaymentText(
                        payment = payment,
                        titleStyle = LocalTextStyle.current.copy(fontWeight = FontWeight.Bold),
                        detailsStyle = LocalTextStyle.current
                    )
                },
                onClick = { onSelect(payment.id) }
            )
        }

        if (hasSelection) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.dont_merge)) },
                onClick = { onSelect(null) }
            )
        }
    }
}

/** The title, then for example "1,200.00 USD · Dec 1, 2026 · Overdue" */
@Composable
private fun PlannedPaymentText(
    payment: PendingPlannedPayment,
    titleStyle: TextStyle,
    detailsStyle: TextStyle,
    modifier: Modifier = Modifier,
) {
    val date = with(LocalTimeFormatter.current) {
        payment.dueDate.formatLocal(TimeFormatter.Style.DateOnly(includeWeekDay = false))
    }
    val status = stringResource(if (payment.overdue) R.string.overdue else R.string.upcoming)

    Column(modifier = modifier) {
        Text(
            text = payment.title ?: stringResource(R.string.planned_payment),
            style = titleStyle
        )
        Text(
            text = "${payment.amount.format(payment.currency)} ${payment.currency} · $date · $status",
            style = detailsStyle
        )
    }
}

@Preview
@Composable
private fun Preview_PlannedPaymentMergePane() {
    val payment = PendingPlannedPayment(
        id = TransactionId(UUID.randomUUID()),
        type = TransactionType.EXPENSE,
        title = "Rent",
        amount = 1200.0,
        currency = "USD",
        dueDate = Instant.parse("2026-12-01T12:00:00Z"),
        overdue = true,
    )
    IvyWalletComponentPreview {
        PlannedPaymentMergePane(
            plannedPayments = persistentListOf(payment),
            selected = payment,
            editMode = true,
            onSelect = {}
        )
    }
}
