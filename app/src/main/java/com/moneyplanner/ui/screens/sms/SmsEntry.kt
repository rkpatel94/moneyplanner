package com.moneyplanner.ui.screens.sms

import com.moneyplanner.core.money.Money
import com.moneyplanner.core.time.periodKey
import com.moneyplanner.domain.calc.IncomeReceiptPeriod
import com.moneyplanner.domain.model.AccountType
import com.moneyplanner.domain.model.Expense
import com.moneyplanner.domain.model.IncomeSource
import com.moneyplanner.domain.model.IncomeTransaction
import com.moneyplanner.domain.model.IncomeType
import com.moneyplanner.domain.model.PaymentMethod
import com.moneyplanner.domain.nlp.ParsedSms
import com.moneyplanner.ui.screens.expenses.ExpenseEditorOptions
import com.moneyplanner.ui.screens.expenses.toEditableText
import java.time.LocalDate

/** What an entry is recorded as. Read from the message first, and the user's to change. */
enum class SmsEntryKind(val label: String) {
    EXPENSE("Expense"),
    INCOME("Income"),
    TRANSFER("Transfer"),
    CARD_BILL("Card bill")
}

/**
 * One bank message as an entry the user can fill in.
 *
 * It has the fields the app's own forms have: everything Add expense asks for, everything
 * Record money received asks for, and the few that a transfer or a card bill needs. All four
 * sets are filled in from the message at the start, so changing what an entry is recorded as
 * never moves or empties a field, and changing it back finds everything as it was.
 *
 * An entry left alone is saved as the record [SmsImportPlanner] proposed for the message.
 */
data class SmsEntry(
    val kind: SmsEntryKind,
    val amountText: String,
    /** What it was for, or for income who or what it came from. */
    val description: String,
    val date: LocalDate,
    val notes: String,
    /** True once the user has typed a description, which stops the app renaming the entry. */
    val descriptionTouched: Boolean = false,
    val expense: ExpenseDetails = ExpenseDetails(),
    val income: IncomeDetails = IncomeDetails(),
    val transfer: TransferDetails = TransferDetails(),
    val cardBill: CardBillDetails = CardBillDetails()
) {
    data class ExpenseDetails(
        val categoryId: Long? = null,
        val paymentMethod: PaymentMethod = PaymentMethod.UPI,
        val accountId: Long? = null,
        /** Once the account is picked by hand, changing the method stops moving it. */
        val accountTouched: Boolean = false,
        val creditCardId: Long? = null,
        val personId: Long? = null,
        val familyMemberId: Long? = null,
        val vehicleId: Long? = null,
        /** Comma-separated, as in the expense form. */
        val tagsText: String = ""
    )

    data class IncomeDetails(
        val type: IncomeType = IncomeType.OTHER,
        /** The regular income this is a receipt of, or null for a one-off. */
        val sourceId: Long? = null,
        val accountId: Long? = null
    )

    data class TransferDetails(val fromAccountId: Long? = null, val toAccountId: Long? = null)

    data class CardBillDetails(
        val cardId: Long? = null,
        val accountId: Long? = null,
        val accountTouched: Boolean = false,
        val paymentMethod: PaymentMethod = PaymentMethod.BANK_TRANSFER
    )

    /** The amount, once what is typed reads as one above zero. */
    val amount: Money? get() = Money.parseOrNull(amountText)?.takeIf { it.isPositive }

    val tags: List<String>
        get() = expense.tagsText.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /** Transfers and card bills have no description of their own, only a note. */
    val hasDescription: Boolean
        get() = kind == SmsEntryKind.EXPENSE || kind == SmsEntryKind.INCOME

    // ---- Changing the fields -------------------------------------------------------------

    fun named(text: String): SmsEntry = copy(description = text, descriptionTouched = true)

    /** The payment method, with the account and card that follow from it as in the expense form. */
    fun paidBy(method: PaymentMethod, options: ExpenseEditorOptions): SmsEntry = copy(
        expense = expense.copy(
            paymentMethod = method,
            accountId = if (expense.accountTouched) expense.accountId else options.defaultAccountFor(method),
            creditCardId = options.cardFor(method, expense.creditCardId)
        )
    )

    fun spentFrom(accountId: Long?): SmsEntry =
        copy(expense = expense.copy(accountId = accountId, accountTouched = true))

    /**
     * Links the receipt to a regular income, or with null makes it a one-off again.
     *
     * The income brings its name, its type and the account it is paid into, since that is
     * nearly always what landed. A name the user typed stays, and so does the account when
     * the income's own has been closed.
     */
    fun partOf(source: IncomeSource?, parsed: ParsedSms, options: ExpenseEditorOptions): SmsEntry {
        val account = options.accounts.firstOrNull { it.id == source?.accountId }
        return copy(
            description = if (descriptionTouched) {
                description
            } else {
                source?.name ?: parsed.suggestedDescription()
            },
            income = income.copy(
                sourceId = source?.id,
                type = source?.type ?: income.type,
                accountId = account?.id ?: income.accountId
            )
        )
    }

    /** How a card bill was paid, which moves the account it came from unless the user picked one. */
    fun billPaidBy(method: PaymentMethod, options: ExpenseEditorOptions): SmsEntry = copy(
        cardBill = cardBill.copy(
            paymentMethod = method,
            accountId = if (cardBill.accountTouched) cardBill.accountId else options.defaultAccountFor(method)
        )
    )

    fun billPaidFrom(accountId: Long?): SmsEntry =
        copy(cardBill = cardBill.copy(accountId = accountId, accountTouched = true))

    // ---- What it becomes -----------------------------------------------------------------

    /**
     * What importing the entry as it stands will write, or null while something it cannot do
     * without is missing. See [problems].
     */
    fun plan(
        parsed: ParsedSms,
        context: SmsReviewContext,
        receipts: Map<SourcePeriod, Int> =
            SmsImportPlanner.receiptsByPeriod(context.incomeTransactions)
    ): SmsImportPlan? = when (kind) {
        SmsEntryKind.EXPENSE -> if (expense.paymentMethod == PaymentMethod.CREDIT_CARD) {
            SmsImportPlan.CardSpend(context.card(expense.creditCardId), parsed.cardTail)
        } else {
            SmsImportPlan.BankDebit(
                method = expense.paymentMethod,
                account = context.account(expense.accountId),
                isCashWithdrawal = parsed.isAtmWithdrawal
            )
        }
        SmsEntryKind.INCOME -> {
            val source = context.incomeSources.firstOrNull { it.id == income.sourceId }
            if (source == null) {
                SmsImportPlan.OtherIncome(context.account(income.accountId))
            } else {
                val period = IncomeReceiptPeriod.settledBy(source, date)
                SmsImportPlan.ScheduledIncome(
                    source = source,
                    period = period,
                    caution = SmsImportPlanner.alreadyReceived(source, period, date, receipts)
                )
            }
        }
        SmsEntryKind.TRANSFER -> {
            val from = context.account(transfer.fromAccountId)
            val to = context.account(transfer.toAccountId)
            if (from != null && to != null) SmsImportPlan.Transfer(from, to) else null
        }
        SmsEntryKind.CARD_BILL -> context.card(cardBill.cardId)?.let { card ->
            SmsImportPlan.CardBillPayment(card, context.account(cardBill.accountId))
        }
    }

    /**
     * The expense to save, or null when it has no amount or nothing to be filed under.
     *
     * Only one of the account and the card is kept: a card purchase leaves the bank when
     * the bill is paid, not today.
     */
    fun toExpense(fallbackCategoryId: Long?): Expense? {
        val onCard = expense.paymentMethod == PaymentMethod.CREDIT_CARD
        return Expense(
            id = 0,
            amount = amount ?: return null,
            description = description.trim(),
            categoryId = expense.categoryId ?: fallbackCategoryId ?: return null,
            date = date,
            paymentMethod = expense.paymentMethod,
            accountId = expense.accountId.takeUnless { onCard },
            creditCardId = expense.creditCardId.takeIf { onCard },
            personId = expense.personId,
            vehicleId = expense.vehicleId,
            familyMemberId = expense.familyMemberId,
            notes = notes.trim()
        )
    }

    /**
     * The receipt to save, or null when it has no amount.
     *
     * @param source the regular income it is linked to, as it is now. The receipt carries the
     *        month it settles, so the forecast stops expecting that month's payment.
     */
    fun toIncome(source: IncomeSource?): IncomeTransaction? {
        return IncomeTransaction(
            id = 0,
            sourceId = source?.id,
            name = description.trim().ifBlank { income.type.label },
            type = income.type,
            amount = amount ?: return null,
            date = date,
            accountId = income.accountId,
            periodKey = source?.let { IncomeReceiptPeriod.settledBy(it, date).periodKey() },
            notes = notes.trim()
        )
    }

    /** What has to be put right before this can be saved, for the kind it is recorded as. */
    fun problems(): SmsEntryProblems = SmsEntryProblems(
        amount = if (amount == null) "Enter an amount greater than zero" else null,
        transfer = when {
            kind != SmsEntryKind.TRANSFER -> null
            transfer.fromAccountId == null || transfer.toAccountId == null -> "Choose both accounts"
            transfer.fromAccountId == transfer.toAccountId -> "Choose two different accounts"
            else -> null
        },
        card = if (kind == SmsEntryKind.CARD_BILL && cardBill.cardId == null) {
            "Choose which card this bill was for"
        } else {
            null
        }
    )

    /**
     * What the user filled in that the plan's summary does not already say, so an entry can
     * be checked in the list without opening it again.
     */
    fun extras(context: SmsReviewContext): List<String> = buildList {
        when (kind) {
            SmsEntryKind.EXPENSE -> {
                context.people.firstOrNull { it.id == expense.personId }?.let { add("With ${it.name}") }
                context.familyMembers.firstOrNull { it.id == expense.familyMemberId }
                    ?.let { add("For ${it.name}") }
                context.vehicles.firstOrNull { it.id == expense.vehicleId }?.let { add(it.name) }
                if (tags.isNotEmpty()) add(tags.joinToString(" ") { "#$it" })
            }
            SmsEntryKind.INCOME -> {
                val source = context.incomeSources.firstOrNull { it.id == income.sourceId }
                if (income.type != (source?.type ?: IncomeType.OTHER)) add(income.type.label)
                if (source != null) context.account(income.accountId)?.let { add("Into ${it.name}") }
            }
            SmsEntryKind.TRANSFER -> {
                // The summary of a cash withdrawal names only the cash side.
                val from = context.account(transfer.fromAccountId)
                val toCash = context.account(transfer.toAccountId)?.type == AccountType.CASH
                if (toCash && from != null && from.id != context.defaultBankAccount?.id) {
                    add("From ${from.name}")
                }
            }
            SmsEntryKind.CARD_BILL ->
                if (cardBill.paymentMethod != PaymentMethod.BANK_TRANSFER) {
                    add("Paid by ${cardBill.paymentMethod.label}")
                }
        }
        notes.trim().takeIf { it.isNotEmpty() && it != IMPORT_NOTE && it != WITHDRAWAL_NOTE }?.let(::add)
    }

    companion object {
        const val IMPORT_NOTE = "Imported from an SMS alert"
        const val WITHDRAWAL_NOTE = "Cash withdrawal, imported from an SMS alert"

        /** The entry a message starts as: [plan] with every field its forms have filled in. */
        fun from(
            parsed: ParsedSms,
            on: LocalDate,
            plan: SmsImportPlan,
            context: SmsReviewContext
        ): SmsEntry {
            val source = (plan as? SmsImportPlan.ScheduledIncome)?.source
            val bank = context.defaultBankAccount
            return SmsEntry(
                kind = when (plan) {
                    is SmsImportPlan.CardSpend, is SmsImportPlan.BankDebit -> SmsEntryKind.EXPENSE
                    is SmsImportPlan.ScheduledIncome, is SmsImportPlan.OtherIncome -> SmsEntryKind.INCOME
                    is SmsImportPlan.Transfer -> SmsEntryKind.TRANSFER
                    is SmsImportPlan.CardBillPayment -> SmsEntryKind.CARD_BILL
                },
                amountText = parsed.amount?.toEditableText().orEmpty(),
                description = source?.name ?: parsed.suggestedDescription(),
                date = on,
                notes = if (plan is SmsImportPlan.Transfer) WITHDRAWAL_NOTE else IMPORT_NOTE,
                expense = expenseFrom(parsed, plan, context),
                income = IncomeDetails(
                    type = source?.type ?: IncomeType.OTHER,
                    sourceId = source?.id,
                    accountId = (context.account(source?.accountId) ?: bank)?.id
                ),
                transfer = transferFrom(parsed, plan, context),
                cardBill = CardBillDetails(
                    cardId = SmsImportPlanner.cardFor(parsed, context.creditCards)?.id
                        ?: context.options.creditCards.singleOrNull()?.id,
                    accountId = bank?.id,
                    paymentMethod = SmsImportPlanner.methodFor(parsed)
                )
            )
        }

        private fun expenseFrom(
            parsed: ParsedSms,
            plan: SmsImportPlan,
            context: SmsReviewContext
        ): ExpenseDetails {
            val categoryId = SmsReviewBuilder.suggestCategory(parsed, context.categories)
            return when (plan) {
                is SmsImportPlan.CardSpend -> ExpenseDetails(
                    categoryId = categoryId,
                    paymentMethod = PaymentMethod.CREDIT_CARD,
                    creditCardId = plan.card?.id
                )
                is SmsImportPlan.BankDebit -> ExpenseDetails(
                    categoryId = categoryId,
                    paymentMethod = plan.method,
                    accountId = plan.account?.id
                )
                else -> ExpenseDetails(
                    categoryId = categoryId,
                    paymentMethod = SmsImportPlanner.methodFor(parsed),
                    accountId = context.defaultBankAccount?.id
                )
            }
        }

        /** The bank the alert is from on one side, and the likeliest other account on the other. */
        private fun transferFrom(
            parsed: ParsedSms,
            plan: SmsImportPlan,
            context: SmsReviewContext
        ): TransferDetails {
            if (plan is SmsImportPlan.Transfer) return TransferDetails(plan.from.id, plan.to.id)
            val bank = context.defaultBankAccount
            val other = context.accounts.firstOrNull { it.id != bank?.id && it.type != AccountType.CASH }
                ?: context.cashAccount
            return if (parsed.isDebit) {
                TransferDetails(fromAccountId = bank?.id, toAccountId = other?.id)
            } else {
                TransferDetails(fromAccountId = other?.id, toAccountId = bank?.id)
            }
        }
    }
}

/** What stops an entry being saved, each shown beside the field it is about. */
data class SmsEntryProblems(
    val amount: String? = null,
    val transfer: String? = null,
    val card: String? = null
) {
    /** The one to put right first, in the order the form asks for them. */
    val first: String? get() = amount ?: transfer ?: card

    val none: Boolean get() = first == null
}
