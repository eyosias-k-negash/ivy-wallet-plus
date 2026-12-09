// Matches the other legacy modals in this folder
@file:Suppress("InvalidPackageDeclaration")

package com.ivy.wallet.ui.theme.modal.edit

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.legacy.datamodel.Account
import com.ivy.legacy.sms.ParsedSmsTransaction
import com.ivy.legacy.sms.SmsAccountMatcher
import com.ivy.legacy.sms.SmsAccountParse
import com.ivy.wallet.ui.theme.modal.IvyModal
import com.ivy.wallet.ui.theme.modal.ModalTitle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Lets the user pick an SMS from the inbox and reads it into a new transaction, with the SMS
 * settings of the account whose sender matches it, like the SMS receiver does.
 */
// IvyModal places itself in the screen's box and takes no modifier
@Suppress("ModifierMissing")
@SuppressLint("ComposeModifierMissing")
@Deprecated("Old design system. Use `:ivy-design` and Material3")
@Composable
fun BoxScope.LoadSmsTransactionModal(
    visible: Boolean,
    accounts: ImmutableList<Account>,
    /** Tried first when more than one account takes the SMS. */
    selectedAccountId: UUID?,
    dismiss: () -> Unit,
    onLoad: (account: Account, transaction: ParsedSmsTransaction) -> Unit,
) {
    val context = LocalContext.current
    val modalId = remember { UUID.randomUUID() }

    var inbox by remember { mutableStateOf<List<InboxSms>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf(TextFieldValue("")) }
    var onlyMatching by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()

    // Accounts without a sender can't be matched to an SMS, so they're left out.
    val senderRules = remember(accounts) {
        accounts.filter { !it.smsSenderPhone.isNullOrBlank() }
            .map { SmsSenderRule(it.smsSenderPhone.orEmpty(), it.smsSubscriptionId, label = it.name) }
            .toImmutableList()
    }

    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        query = TextFieldValue("")
        problem = null
        onlyMatching = senderRules.isNotEmpty()
        try {
            inbox = withContext(Dispatchers.IO) { loadInboxSms(context) }
            loadError = null
        } catch (e: SecurityException) {
            loadError = "Can't read SMS: ${e.message}"
        }
    }

    IvyModal(
        id = modalId,
        visible = visible,
        dismiss = dismiss,
        PrimaryAction = {},
        scrollState = null,
        includeActionsRowPadding = false,
    ) {
        Spacer(Modifier.height(32.dp))

        ModalTitle(text = "Load from SMS")

        Spacer(Modifier.height(8.dp))

        Text(
            modifier = Modifier.padding(horizontal = 32.dp),
            text = if (senderRules.isEmpty()) {
                "No account has an SMS sender yet. Set one in an account's SMS settings, so its " +
                    "regexes can read that bank's SMS."
            } else {
                "Pick an SMS from your bank. It's read with the SMS settings of the account whose " +
                    "sender matches, and fills in the amount, type, account, date and description. " +
                    "A title you've typed is kept."
            },
            style = UI.typo.c.style(color = UI.colors.gray, fontWeight = FontWeight.Medium)
        )

        problem?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                modifier = Modifier.padding(horizontal = 32.dp),
                text = it,
                style = UI.typo.c.style(color = UI.colors.red, fontWeight = FontWeight.Bold)
            )
        }

        Spacer(Modifier.height(16.dp))

        SmsPicker(
            inbox = inbox,
            loadError = loadError,
            query = query,
            onQueryChange = { query = it },
            senderRules = senderRules,
            onlyMatching = onlyMatching,
            onOnlyMatchingChange = { onlyMatching = it },
            listState = listState,
            onSelect = { sms ->
                val parse = SmsAccountMatcher.parse(
                    accounts = accounts,
                    sender = sms.address,
                    contactName = sms.contactName,
                    subscriptionId = sms.knownSubscriptionId,
                    body = sms.body,
                    receivedAtMillis = sms.dateMillis,
                    preferredAccountId = selectedAccountId,
                )
                val transaction = parse?.result?.transaction
                if (parse != null && transaction != null) {
                    onLoad(parse.account, transaction)
                    dismiss()
                } else {
                    problem = loadProblem(sms, parse)
                }
            }
        )
    }
}

/** Why [sms] gave no transaction: no account takes it, or [parse]'s account can't read it. */
private fun loadProblem(sms: InboxSms, parse: SmsAccountParse?): String = if (parse == null) {
    "No account's SMS sender and SIM match this SMS from ${sms.contactName ?: sms.address}. " +
        "Set the sender in the account's SMS settings."
} else {
    "${parse.account.name}'s SMS settings can't read this SMS: " +
        "${parse.result.failure?.replaceFirstChar { it.lowercase() }}. " +
        "\"Test with an SMS\" in the account shows why."
}
