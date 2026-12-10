package com.ivy.reports

import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ivy.design.api.LocalTimeConverter
import com.ivy.design.api.LocalTimeFormatter
import com.ivy.design.api.LocalTimeProvider
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.domain.reports.SavedReport
import com.ivy.domain.reports.SavedReportPeriod
import com.ivy.legacy.IvyWalletPreview
import com.ivy.legacy.data.model.TimePeriod
import com.ivy.legacy.ivyWalletCtx
import com.ivy.legacy.utils.capitalizeLocal
import com.ivy.legacy.utils.selectEndTextFieldValue
import com.ivy.ui.R
import com.ivy.wallet.ui.theme.Gray
import com.ivy.wallet.ui.theme.components.IvyCheckboxWithText
import com.ivy.wallet.ui.theme.components.IvyTitleTextField
import com.ivy.wallet.ui.theme.modal.DeleteModal
import com.ivy.wallet.ui.theme.modal.IvyModal
import com.ivy.wallet.ui.theme.modal.ModalDelete
import com.ivy.wallet.ui.theme.modal.ModalSave
import java.util.UUID
import kotlin.math.absoluteValue

/**
 * Saves the filter on screen under a name, or edits [activeReport] when one is open.
 *
 * @param period the filter's period, which decides whether the month option is shown.
 */
@Suppress("LongMethod")
@Composable
internal fun BoxWithConstraintsScope.SaveReportModal(
    visible: Boolean,
    period: TimePeriod?,
    activeReport: SavedReport?,
    dismiss: () -> Unit,
    onSave: (name: String, rollingMonth: Boolean, asNew: Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val modalId = remember { UUID.randomUUID() }
    val isMonthPeriod = period?.month != null

    var name by remember { mutableStateOf(TextFieldValue("")) }
    var rollingMonth by remember { mutableStateOf(true) }
    var asNew by remember { mutableStateOf(false) }
    var deleteModalVisible by remember { mutableStateOf(false) }

    // Start from the open report's settings every time the modal is shown.
    LaunchedEffect(visible) {
        if (visible) {
            name = selectEndTextFieldValue(activeReport?.name ?: "")
            rollingMonth = activeReport == null ||
                activeReport.period is SavedReportPeriod.RelativeMonth
            asNew = false
        }
    }

    IvyModal(
        id = modalId,
        visible = visible,
        dismiss = dismiss,
        SecondaryActions = if (activeReport != null) {
            {
                Spacer(Modifier.width(12.dp))
                ModalDelete {
                    deleteModalVisible = true
                }
            }
        } else {
            null
        },
        PrimaryAction = {
            ModalSave(enabled = name.text.isNotBlank()) {
                onSave(name.text, isMonthPeriod && rollingMonth, asNew)
                dismiss()
            }
        }
    ) {
        Spacer(Modifier.height(32.dp))

        Text(
            modifier = Modifier.padding(start = 32.dp),
            text = if (activeReport == null) {
                stringResource(R.string.save_report)
            } else {
                stringResource(R.string.edit_saved_report)
            },
            style = UI.typo.b1.style(
                fontWeight = FontWeight.ExtraBold,
                color = UI.colors.pureInverse
            )
        )

        Spacer(Modifier.height(32.dp))

        IvyTitleTextField(
            modifier = Modifier.padding(horizontal = 32.dp),
            dividerModifier = Modifier.padding(horizontal = 24.dp),
            value = name,
            hint = stringResource(R.string.report_name)
        ) {
            name = it
        }

        if (isMonthPeriod && period != null) {
            Spacer(Modifier.height(24.dp))

            IvyCheckboxWithText(
                modifier = Modifier.padding(horizontal = 20.dp),
                text = stringResource(R.string.saved_report_move_with_calendar),
                checked = rollingMonth
            ) {
                rollingMonth = it
            }

            MonthPeriodDescription(
                modifier = Modifier.padding(start = 64.dp, end = 32.dp),
                period = period,
                rollingMonth = rollingMonth
            )
        }

        if (activeReport != null) {
            Spacer(Modifier.height(16.dp))

            IvyCheckboxWithText(
                modifier = Modifier.padding(horizontal = 20.dp),
                text = stringResource(R.string.save_as_new_report),
                checked = asNew
            ) {
                asNew = it
            }
        }

        Spacer(Modifier.height(48.dp))
    }

    if (activeReport != null) {
        DeleteModal(
            visible = deleteModalVisible,
            title = stringResource(R.string.delete_saved_report_question),
            description = stringResource(R.string.delete_saved_report_warning, activeReport.name),
            dismiss = { deleteModalVisible = false }
        ) {
            onDelete()
            deleteModalVisible = false
            dismiss()
        }
    }
}

/**
 * Says which month the saved report will open on. It shows the text itself, rather than
 * returning it, so the Compose stability check treats it as skippable.
 */
@Composable
private fun MonthPeriodDescription(
    period: TimePeriod,
    rollingMonth: Boolean,
    modifier: Modifier = Modifier,
) {
    val startDayOfMonth = ivyWalletCtx().startDayOfMonth
    val timeProvider = LocalTimeProvider.current
    val relative = period.toSavedPeriod(
        rollingMonth = true,
        currentMonth = TimePeriod.currentMonth(startDayOfMonth),
        now = timeProvider.utcNow(),
    ) as? SavedReportPeriod.RelativeMonth
    val offset = relative?.offset ?: 0
    val month = period.toDisplayLong(
        startDateOfMonth = startDayOfMonth,
        timeProvider = timeProvider,
        timeConverter = LocalTimeConverter.current,
        timeFormatter = LocalTimeFormatter.current,
    ).capitalizeLocal()
    val year = period.year
    val fixedMonth = if (startDayOfMonth == 1 && year != null && year.toString() !in month) {
        "$month $year"
    } else {
        month
    }

    Text(
        modifier = modifier,
        text = when {
            !rollingMonth -> stringResource(R.string.saved_report_opens_fixed_month, fixedMonth)
            offset == 0 -> stringResource(R.string.saved_report_opens_current_month)
            offset == -1 -> stringResource(R.string.saved_report_opens_previous_month)
            offset == 1 -> stringResource(R.string.saved_report_opens_next_month)
            offset < 0 -> pluralStringResource(
                R.plurals.saved_report_opens_months_before,
                offset.absoluteValue,
                offset.absoluteValue
            )

            else -> pluralStringResource(R.plurals.saved_report_opens_months_after, offset, offset)
        },
        style = UI.typo.c.style(
            color = Gray,
            fontWeight = FontWeight.Medium
        )
    )
}

@Preview
@Composable
private fun Preview() {
    IvyWalletPreview {
        SaveReportModal(
            visible = true,
            period = null,
            activeReport = null,
            dismiss = {},
            onSave = { _, _, _ -> },
            onDelete = {}
        )
    }
}
