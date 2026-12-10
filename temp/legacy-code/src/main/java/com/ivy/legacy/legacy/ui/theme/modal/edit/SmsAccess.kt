// Matches the other legacy modals in this folder
@file:Suppress("InvalidPackageDeclaration")

package com.ivy.wallet.ui.theme.modal.edit

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** Lets the SMS list match senders saved as contact names. */
val SMS_PICKER_PERMISSIONS = listOf(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS)

/**
 * Returns a function that runs `show` once the app can read SMS, asking for the missing
 * `permissions` first. Only READ_SMS is required; the others add detail to the SMS list.
 */
@Composable
fun rememberSmsAccess(): (permissions: List<String>, show: () -> Unit) -> Unit {
    val context = LocalContext.current
    var showAfterSmsAccess by remember { mutableStateOf<() -> Unit>({}) }
    val smsAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
        onResult = {
            if (context.hasPermission(Manifest.permission.READ_SMS)) {
                showAfterSmsAccess()
            } else {
                Toast.makeText(context, "Allow SMS access to pick a message", Toast.LENGTH_LONG).show()
            }
        }
    )
    return { permissions, show ->
        val missing = permissions.filterNot { context.hasPermission(it) }
        if (missing.isEmpty()) {
            show()
        } else {
            showAfterSmsAccess = show
            smsAccessLauncher.launch(missing.toTypedArray())
        }
    }
}
