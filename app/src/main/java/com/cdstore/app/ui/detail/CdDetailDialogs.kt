// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.ui.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.cdstore.app.data.local.AppCurrency
import com.cdstore.app.data.local.CdCondition
import com.cdstore.app.data.local.CdEntity
import com.cdstore.app.ui.components.IsoDateTextField
import com.cdstore.app.util.PriceUtils
import java.time.LocalDate

@Composable
internal fun DeleteCdDialog(
    title: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove CD?") },
        text = {
            Text("Remove \"$title\" from your library? You can undo immediately from the collection snackbar.")
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) { Text("Remove") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun ConditionPickerDialog(
    title: String,
    currentCondition: CdCondition,
    onSelect: (CdCondition) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                CdCondition.entries.forEach { cond ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(cond) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = cond == currentCondition,
                            onClick = { onSelect(cond) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = cond.displayLabel, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RipStatusDialog(
    cd: CdEntity,
    onSave: (Boolean, String, String?) -> Unit,
    onDismiss: () -> Unit
) {
    var ripFormat by remember(cd.id, cd.ripFormat) { mutableStateOf(cd.ripFormat.ifBlank { "FLAC" }) }
    var ripDate by remember(cd.id, cd.rippedDate) {
        mutableStateOf(cd.rippedDate ?: LocalDate.now().toString())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Digital Rip Status") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("FLAC", "ALAC", "WAV", "MP3 320", "AAC").forEach { fmt ->
                        FilterChip(
                            selected = ripFormat.equals(fmt, ignoreCase = true),
                            onClick = { ripFormat = fmt },
                            label = { Text(fmt) }
                        )
                    }
                }
                OutlinedTextField(
                    value = ripFormat,
                    onValueChange = { ripFormat = it },
                    label = { Text("Format") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                IsoDateTextField(
                    value = ripDate,
                    onValueChange = { ripDate = it },
                    label = "Rip Date",
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(true, ripFormat, ripDate) }) { Text("Save Ripped") }
        },
        dismissButton = {
            Row {
                if (cd.isRipped) {
                    TextButton(onClick = { onSave(false, "", null) }) { Text("Mark Unripped") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
internal fun AmountInputDialog(
    title: String,
    fieldLabel: String,
    initialAmount: Double?,
    currency: AppCurrency,
    onSave: (Double?) -> Unit,
    onDismiss: () -> Unit
) {
    var amountText by remember(initialAmount) { mutableStateOf(PriceUtils.formatForInput(initialAmount)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = PriceUtils.filterDecimalInput(it) },
                label = { Text(fieldLabel) },
                prefix = { Text(PriceUtils.currencySymbol(currency)) },
                placeholder = { Text("0.00") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(onClick = { onSave(PriceUtils.parsePrice(amountText)) }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (initialAmount != null) {
                    TextButton(onClick = { onSave(null) }) { Text("Clear") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
internal fun PurchaseDetailsDialog(
    initialStore: String,
    initialDate: String?,
    onSave: (String?, String) -> Unit,
    onDismiss: () -> Unit
) {
    var store by remember(initialStore) { mutableStateOf(initialStore) }
    var date by remember(initialDate) { mutableStateOf(initialDate.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Purchase Details") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = store,
                    onValueChange = { store = it },
                    label = { Text("Where Bought / Source") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IsoDateTextField(
                        value = date,
                        onValueChange = { date = it },
                        label = "Purchase Date",
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { date = LocalDate.now().toString() }) {
                        Text("Today")
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(date, store) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun LoanCdDialog(
    cd: CdEntity,
    onSave: (String, String?) -> Unit,
    onDismiss: () -> Unit
) {
    var borrower by remember(cd.loanedTo) { mutableStateOf(cd.loanedTo) }
    var loanDate by remember(cd.loanedDate) {
        mutableStateOf(cd.loanedDate ?: LocalDate.now().toString())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Loan CD") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = borrower,
                    onValueChange = { borrower = it },
                    label = { Text("Loaned to (name)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                IsoDateTextField(
                    value = loanDate,
                    onValueChange = { loanDate = it },
                    label = "Date loaned",
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(borrower, loanDate) }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (cd.isLoanedOut) {
                    TextButton(onClick = { onSave("", null) }) { Text("Mark Returned") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MoveWishlistDialog(
    cd: CdEntity,
    currency: AppCurrency,
    onConfirm: (CdCondition, Double?, String) -> Unit,
    onDismiss: () -> Unit
) {
    var priceText by remember(cd.id) { mutableStateOf(PriceUtils.formatForInput(cd.purchasePrice)) }
    var locText by remember(cd.id) { mutableStateOf(cd.location) }
    var cond by remember(cd.id) {
        mutableStateOf(
            if (cd.condition == CdCondition.UNSPECIFIED) CdCondition.VERY_GOOD_PLUS else cd.condition
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to Collection") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = priceText,
                    onValueChange = { priceText = PriceUtils.filterDecimalInput(it) },
                    label = { Text("Price Paid") },
                    prefix = { Text(PriceUtils.currencySymbol(currency)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = locText,
                    onValueChange = { locText = it },
                    label = { Text("Shelf / Location") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CdCondition.entries.filter { it != CdCondition.UNSPECIFIED }.forEach { option ->
                        FilterChip(
                            selected = cond == option,
                            onClick = { cond = option },
                            label = { Text(option.shortLabel) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(cond, PriceUtils.parsePrice(priceText), locText) }) {
                Text("Move to Collection")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
internal fun LogPlayNoteDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Log Play with Note") },
        text = {
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Listening note (optional)") },
                placeholder = { Text("e.g., Headphones, Living room amp, Car") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(onClick = { onConfirm(note.trim()) }) { Text("Log Play") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
