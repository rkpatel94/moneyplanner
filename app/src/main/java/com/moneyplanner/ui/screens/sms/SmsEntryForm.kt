package com.moneyplanner.ui.screens.sms

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.moneyplanner.domain.model.PaymentMethod
import com.moneyplanner.ui.components.ChipSelector
import com.moneyplanner.ui.components.LabelledTextField
import com.moneyplanner.ui.components.PrimaryActionButton
import com.moneyplanner.ui.components.SectionCard
import com.moneyplanner.ui.components.StatusPill
import com.moneyplanner.ui.screens.cards.CardPaymentController
import com.moneyplanner.ui.screens.expenses.AmountEntryBar
import com.moneyplanner.ui.screens.expenses.AmountHeroCard
import com.moneyplanner.ui.screens.expenses.CategoryPicker
import com.moneyplanner.ui.screens.expenses.DateCard
import com.moneyplanner.ui.screens.expenses.DescriptionField
import com.moneyplanner.ui.screens.expenses.ExpenseExtraFields
import com.moneyplanner.ui.screens.expenses.PaymentCard
import com.moneyplanner.ui.screens.expenses.PersonPicker
import com.moneyplanner.ui.screens.income.IncomeTypeField
import com.moneyplanner.ui.screens.income.PaidIntoField
import com.moneyplanner.ui.screens.income.RegularIncomeField
import com.moneyplanner.ui.theme.MoneyTheme

/**
 * One bank message with every field an entry can have.
 *
 * The fields are the ones on Add expense and Record money received, and are the same
 * components, so an entry that came from a message can say as much as one typed by hand.
 * All of them are on show: the message has already filled in the basics, so somebody who
 * opens this is here for the rest. The message itself stays at the top to check against.
 *
 * Done puts the entry back in the review list. It is saved with the others, by Import.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SmsEntryForm(
    editor: SmsEntryEditor,
    onChange: ((SmsEntry) -> SmsEntry) -> Unit,
    onDone: () -> Unit,
    onClose: () -> Unit
) {
    val entry = editor.entry
    val colors = MoneyTheme.colors
    val focusManager = LocalFocusManager.current
    // Down to begin with: the amount came with the message, and is rarely what needs changing.
    var keypadUp by rememberSaveable { mutableStateOf(false) }
    val hideKeypadOnFocus = Modifier.onFocusChanged { if (it.isFocused) keypadUp = false }

    BackHandler(onBack = onClose)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Entry details") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "Close without keeping changes")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.primary
                )
            )
        },
        bottomBar = {
            AmountEntryBar(
                amountText = entry.amountText,
                keypadUp = keypadUp,
                onAmountChange = { typed -> onChange { it.copy(amountText = typed) } }
            ) {
                PrimaryActionButton(text = "Done", onClick = onDone, trailingIcon = Icons.Default.Check)
                Spacer(Modifier.height(8.dp))
                // Said here as well as beside its field, which may be scrolled out of sight.
                val problem = editor.problems.first
                Text(
                    problem ?: "Nothing is saved until you import",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (problem == null) colors.textTertiary else MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SectionCard(containerColor = colors.sunken) {
                val message = editor.row.candidate
                Text(
                    if (message.isFromInbox) "Message from ${message.sender}" else "The message you pasted",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textSecondary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    message.parsed.originalText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }

            editor.row.warning?.let { warning ->
                StatusPill(
                    text = warning,
                    containerColor = colors.warningContainer,
                    contentColor = colors.onWarningContainer
                )
            }

            ChipSelector(
                label = "Record as",
                options = editor.kinds,
                selected = entry.kind,
                onSelect = { kind -> onChange { it.copy(kind = kind) } },
                optionLabel = { it.label }
            )

            AmountHeroCard(
                typed = entry.amountText,
                parsed = entry.amount,
                error = editor.problems.amount,
                active = keypadUp,
                onActivate = {
                    focusManager.clearFocus()
                    keypadUp = true
                }
            )

            if (entry.hasDescription) {
                DescriptionField(
                    value = entry.description,
                    onValueChange = { text -> onChange { it.named(text) } },
                    modifier = hideKeypadOnFocus,
                    placeholder = if (entry.kind == SmsEntryKind.INCOME) "What was it?" else "What was it for?"
                )
            }

            DateCard(
                date = entry.date,
                onDateChange = { date -> onChange { it.copy(date = date) } },
                caption = "DATE"
            )

            when (entry.kind) {
                SmsEntryKind.EXPENSE -> ExpenseFields(editor, onChange, hideKeypadOnFocus)
                SmsEntryKind.INCOME -> IncomeFields(editor, onChange)
                SmsEntryKind.TRANSFER -> TransferFields(editor, onChange)
                SmsEntryKind.CARD_BILL -> CardBillFields(editor, onChange)
            }

            // An expense has its notes among its other details, as on Add expense.
            if (entry.kind != SmsEntryKind.EXPENSE) {
                LabelledTextField(
                    value = entry.notes,
                    onValueChange = { text -> onChange { it.copy(notes = text) } },
                    label = "Notes",
                    singleLine = false,
                    imeAction = ImeAction.Done,
                    modifier = hideKeypadOnFocus
                )
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ExpenseFields(
    editor: SmsEntryEditor,
    onChange: ((SmsEntry) -> SmsEntry) -> Unit,
    fieldModifier: Modifier
) {
    val entry = editor.entry
    val expense = entry.expense
    val options = editor.options
    fun change(edit: (SmsEntry.ExpenseDetails) -> SmsEntry.ExpenseDetails) =
        onChange { it.copy(expense = edit(it.expense)) }

    Column {
        CategoryPicker(
            categories = options.categories,
            selected = expense.categoryId,
            onSelect = { id -> change { it.copy(categoryId = id) } },
            error = null
        )
        if (expense.categoryId == null) {
            Spacer(Modifier.height(6.dp))
            Text(
                "Goes under Other unless you pick one.",
                style = MaterialTheme.typography.bodySmall,
                color = MoneyTheme.colors.textSecondary
            )
        }
    }

    PaymentCard(
        method = expense.paymentMethod,
        accountId = expense.accountId,
        creditCardId = expense.creditCardId,
        options = options,
        onSelectMethod = { method -> onChange { it.paidBy(method, options) } },
        onSelectAccount = { id -> onChange { it.spentFrom(id) } },
        onSelectCard = { id -> change { it.copy(creditCardId = id) } }
    )

    PersonPicker(
        people = options.people,
        selected = expense.personId,
        onSelect = { id -> change { it.copy(personId = id) } }
    )

    SectionCard {
        ExpenseExtraFields(
            options = options,
            familyMemberId = expense.familyMemberId,
            vehicleId = expense.vehicleId,
            notes = entry.notes,
            tagsText = expense.tagsText,
            onSelectFamilyMember = { id -> change { it.copy(familyMemberId = id) } },
            onSelectVehicle = { id -> change { it.copy(vehicleId = id) } },
            onNotesChange = { text -> onChange { it.copy(notes = text) } },
            onTagsChange = { text -> change { it.copy(tagsText = text) } },
            fieldModifier = fieldModifier
        )
    }
}

@Composable
private fun IncomeFields(editor: SmsEntryEditor, onChange: ((SmsEntry) -> SmsEntry) -> Unit) {
    val income = editor.entry.income
    fun change(edit: (SmsEntry.IncomeDetails) -> SmsEntry.IncomeDetails) =
        onChange { it.copy(income = edit(it.income)) }

    IncomeTypeField(
        type = income.type,
        onSelect = { type -> change { it.copy(type = type) } }
    )
    RegularIncomeField(
        sources = editor.incomeSources,
        sourceId = income.sourceId,
        onSelect = { id ->
            val source = editor.incomeSources.firstOrNull { it.id == id }
            onChange { it.partOf(source, editor.row.candidate.parsed, editor.options) }
        }
    )
    PaidIntoField(
        accounts = editor.options.accounts,
        accountId = income.accountId,
        onSelect = { id -> change { it.copy(accountId = id) } }
    )
}

@Composable
private fun TransferFields(editor: SmsEntryEditor, onChange: ((SmsEntry) -> SmsEntry) -> Unit) {
    val transfer = editor.entry.transfer
    val accounts = editor.options.accounts
    fun change(edit: (SmsEntry.TransferDetails) -> SmsEntry.TransferDetails) =
        onChange { it.copy(transfer = edit(it.transfer)) }

    ChipSelector(
        label = "From",
        options = accounts,
        selected = accounts.firstOrNull { it.id == transfer.fromAccountId },
        onSelect = { account -> change { it.copy(fromAccountId = account.id) } },
        optionLabel = { it.name }
    )
    ChipSelector(
        label = "To",
        options = accounts,
        selected = accounts.firstOrNull { it.id == transfer.toAccountId },
        onSelect = { account -> change { it.copy(toAccountId = account.id) } },
        optionLabel = { it.name }
    )
    editor.problems.transfer?.let { ProblemText(it) }
    Text(
        "Moving money between your own accounts is neither income nor an expense.",
        style = MaterialTheme.typography.bodySmall,
        color = MoneyTheme.colors.textSecondary
    )
}

@Composable
private fun CardBillFields(editor: SmsEntryEditor, onChange: ((SmsEntry) -> SmsEntry) -> Unit) {
    val bill = editor.entry.cardBill
    val options = editor.options

    ChipSelector(
        label = "Bill for",
        options = options.creditCards,
        selected = options.creditCards.firstOrNull { it.id == bill.cardId },
        onSelect = { card -> onChange { it.copy(cardBill = it.cardBill.copy(cardId = card.id)) } },
        optionLabel = { it.name }
    )
    editor.problems.card?.let { ProblemText(it) }
    ChipSelector<PaymentMethod>(
        label = "Paid by",
        options = CardPaymentController.METHODS,
        selected = bill.paymentMethod,
        onSelect = { method -> onChange { it.billPaidBy(method, options) } },
        optionLabel = { it.label }
    )
    if (options.accounts.isNotEmpty()) {
        ChipSelector(
            label = "From account",
            options = options.accounts,
            selected = options.accounts.firstOrNull { it.id == bill.accountId },
            onSelect = { account -> onChange { it.billPaidFrom(account.id) } },
            optionLabel = { it.name }
        )
    }
}

@Composable
private fun ProblemText(message: String) {
    Text(
        message,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error
    )
}
