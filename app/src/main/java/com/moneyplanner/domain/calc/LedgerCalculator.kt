package com.moneyplanner.domain.calc

import com.moneyplanner.core.money.Money
import com.moneyplanner.domain.model.FinancialSnapshot
import com.moneyplanner.domain.model.PaymentMethod
import com.moneyplanner.domain.model.SettlementDirection
import java.time.LocalDate

/**
 * Every movement of money, in order, with what each one left behind: the app's passbook.
 *
 * All transactions used to list expenses alone, so money coming in never appeared there and
 * nothing said which account a payment went through or what was left afterwards. This walks
 * every record that moves money — opening balances, corrections, income, expenses, payments
 * to and from people, transfers between accounts and card bill payments — in date order,
 * carrying a running balance for each account and for the total, so each row can say
 * "after this, HDFC held ₹X and you had ₹Y in all".
 *
 * The figures are the same derivation as [BalanceCalculator], applied one record at a time:
 * the total after the last record of a day is exactly that day's balance, and an account's
 * balance after its last record is exactly what the accounts screen shows for it.
 *
 * Within a day nothing records the time, so the order is fixed by kind: opening balances and
 * corrections first, then money in, transfers, money out, and last the records that move no
 * cash (card purchases and money set aside for goals). The day's closing figures do not
 * depend on that order; only the figures part-way through a day do.
 */
object LedgerCalculator {

    /** Every entry, oldest first, with running balances. */
    fun entries(snapshot: FinancialSnapshot): List<LedgerEntry> {
        val raw = rawEntries(snapshot).sortedWith(
            compareBy<RawEntry> { it.date }
                .thenBy { it.kind.dayOrder }
                .thenBy { it.recordId }
        )

        val balances = HashMap<Long, Money>()
        var total = Money.ZERO
        return raw.map { entry ->
            total += entry.totalChange
            entry.accountId?.let { id ->
                balances[id] = (balances[id] ?: Money.ZERO) + entry.accountChange
            }
            entry.toAccountId?.let { id ->
                balances[id] = (balances[id] ?: Money.ZERO) + entry.toAccountChange
            }
            LedgerEntry(
                kind = entry.kind,
                recordId = entry.recordId,
                date = entry.date,
                amount = entry.amount,
                title = entry.title,
                subtitle = entry.subtitle,
                totalChange = entry.totalChange,
                accountId = entry.accountId,
                accountChange = entry.accountChange,
                toAccountId = entry.toAccountId,
                cardId = entry.cardId,
                parentId = entry.parentId,
                categoryId = entry.categoryId,
                accountBalanceAfter = entry.accountId?.let { balances[it] },
                toAccountBalanceAfter = entry.toAccountId?.let { balances[it] },
                totalAfter = total
            )
        }
    }

    private data class RawEntry(
        val kind: LedgerKind,
        val recordId: Long,
        val date: LocalDate,
        /** The record's own amount, unsigned, whether or not it moves a balance. */
        val amount: Money,
        val title: String,
        val subtitle: String,
        val totalChange: Money,
        val accountId: Long? = null,
        val accountChange: Money = Money.ZERO,
        val toAccountId: Long? = null,
        val toAccountChange: Money = Money.ZERO,
        val cardId: Long? = null,
        val parentId: Long? = null,
        val categoryId: Long? = null
    )

    private fun rawEntries(snapshot: FinancialSnapshot): List<RawEntry> = buildList {
        val categories = snapshot.categoriesById
        val people = snapshot.peopleById
        val cards = snapshot.creditCards.associateBy { it.id }
        val goals = snapshot.goals.associate { it.id to it.name }

        snapshot.accounts.forEach { account ->
            add(
                RawEntry(
                    kind = LedgerKind.OPENING,
                    recordId = account.id,
                    date = account.openingDate,
                    amount = account.openingBalance.abs(),
                    title = "Opening balance",
                    subtitle = account.name,
                    totalChange = account.openingBalance,
                    accountId = account.id,
                    accountChange = account.openingBalance
                )
            )
        }

        snapshot.adjustments.forEach { adjustment ->
            add(
                RawEntry(
                    kind = LedgerKind.ADJUSTMENT,
                    recordId = adjustment.id,
                    date = adjustment.date,
                    amount = adjustment.delta.abs(),
                    title = "Balance correction",
                    subtitle = adjustment.reason,
                    totalChange = adjustment.delta,
                    accountId = adjustment.accountId,
                    accountChange = adjustment.delta
                )
            )
        }

        snapshot.incomeTransactions.forEach { receipt ->
            add(
                RawEntry(
                    kind = LedgerKind.INCOME,
                    recordId = receipt.id,
                    date = receipt.date,
                    amount = receipt.amount,
                    title = receipt.name.ifBlank { receipt.type.label },
                    subtitle = receipt.type.label,
                    totalChange = receipt.amount,
                    accountId = receipt.accountId,
                    accountChange = receipt.amount
                )
            )
        }

        snapshot.expenses.forEach { expense ->
            val category = categories[expense.categoryId]?.name
            val title = expense.description.ifBlank { category ?: "Expense" }
            if (expense.movesCash) {
                add(
                    RawEntry(
                        kind = LedgerKind.EXPENSE,
                        recordId = expense.id,
                        date = expense.date,
                        amount = expense.amount,
                        title = title,
                        subtitle = listOfNotNull(category, expense.paymentMethod.label).joinToString(" · "),
                        totalChange = -expense.amount,
                        accountId = expense.accountId,
                        accountChange = -expense.amount,
                        categoryId = expense.categoryId
                    )
                )
            } else {
                // Recorded on the day it happened but takes no cash until the card bill is
                // paid, so it moves no balance here; the payment does.
                val card = expense.creditCardId?.let { cards[it] }
                add(
                    RawEntry(
                        kind = LedgerKind.CARD_PURCHASE,
                        recordId = expense.id,
                        date = expense.date,
                        amount = expense.amount,
                        title = title,
                        subtitle = listOfNotNull(category, card?.name ?: PaymentMethod.CREDIT_CARD.label)
                            .joinToString(" · "),
                        totalChange = Money.ZERO,
                        cardId = expense.creditCardId,
                        categoryId = expense.categoryId
                    )
                )
            }
        }

        snapshot.settlements.forEach { settlement ->
            val name = people[settlement.personId]?.name ?: "Someone"
            val received = settlement.direction == SettlementDirection.RECEIVED_FROM_THEM
            val change = if (received) settlement.amount else -settlement.amount
            add(
                RawEntry(
                    kind = if (received) LedgerKind.SETTLEMENT_IN else LedgerKind.SETTLEMENT_OUT,
                    recordId = settlement.id,
                    date = settlement.date,
                    amount = settlement.amount,
                    title = if (received) "Received from $name" else "Paid $name",
                    subtitle = settlement.paymentMethod.label,
                    totalChange = change,
                    accountId = settlement.accountId,
                    accountChange = change,
                    parentId = settlement.personId
                )
            )
        }

        val accountNames = snapshot.accounts.associate { it.id to it.name }
        snapshot.transfers.forEach { transfer ->
            val from = accountNames[transfer.fromAccountId] ?: "An account"
            val to = accountNames[transfer.toAccountId] ?: "another account"
            add(
                RawEntry(
                    kind = LedgerKind.TRANSFER,
                    recordId = transfer.id,
                    date = transfer.date,
                    amount = transfer.amount,
                    title = "$from → $to",
                    subtitle = transfer.notes.ifBlank { "Moved between your accounts" },
                    // Neither earned nor spent: both accounts move, the total does not.
                    totalChange = Money.ZERO,
                    accountId = transfer.fromAccountId,
                    accountChange = -transfer.amount,
                    toAccountId = transfer.toAccountId,
                    toAccountChange = transfer.amount
                )
            )
        }

        snapshot.creditCardPayments.forEach { payment ->
            val card = cards[payment.cardId]
            add(
                RawEntry(
                    kind = LedgerKind.CARD_PAYMENT,
                    recordId = payment.id,
                    date = payment.paidDate,
                    amount = payment.amount,
                    title = "${card?.name ?: "Card"} bill paid",
                    subtitle = payment.paymentMethod.label,
                    totalChange = -payment.amount,
                    accountId = payment.accountId,
                    accountChange = -payment.amount,
                    cardId = payment.cardId
                )
            )
        }

        snapshot.contributions.forEach { contribution ->
            val goal = goals[contribution.goalId] ?: "a goal"
            add(
                RawEntry(
                    kind = LedgerKind.SAVING,
                    recordId = contribution.id,
                    date = contribution.date,
                    amount = contribution.amount.abs(),
                    title = if (contribution.amount.isNegative) "Taken from $goal" else "Set aside for $goal",
                    subtitle = "Stays in your balance, earmarked",
                    totalChange = Money.ZERO,
                    parentId = contribution.goalId
                )
            )
        }
    }
}

/**
 * The kinds of record a ledger row can be, and where each falls within a day.
 */
enum class LedgerKind(val label: String, val dayOrder: Int) {
    OPENING("Opening balance", 0),
    ADJUSTMENT("Correction", 1),
    INCOME("Income", 2),
    SETTLEMENT_IN("Received", 3),
    TRANSFER("Transfer", 4),
    EXPENSE("Expense", 5),
    CARD_PAYMENT("Card payment", 6),
    SETTLEMENT_OUT("Paid back", 7),
    CARD_PURCHASE("On card", 8),
    SAVING("Savings", 9)
}

/** One movement with the balances it left behind. */
data class LedgerEntry(
    val kind: LedgerKind,
    val recordId: Long,
    val date: LocalDate,
    /** The record's own amount, unsigned: what a card purchase cost, what a transfer moved. */
    val amount: Money,
    val title: String,
    val subtitle: String,
    /** How the total moved: positive in, negative out, zero for transfers and card purchases. */
    val totalChange: Money,
    /** The account the money moved through; for a transfer, the one it left. */
    val accountId: Long?,
    val accountChange: Money,
    /** For a transfer, the account it arrived in. */
    val toAccountId: Long?,
    /** The card, for a card purchase or a card bill payment. */
    val cardId: Long?,
    /** The person for a settlement, the goal for a savings entry. */
    val parentId: Long?,
    /** The category, for an expense or a card purchase. */
    val categoryId: Long?,
    val accountBalanceAfter: Money?,
    val toAccountBalanceAfter: Money?,
    val totalAfter: Money
) {
    /** Unique across kinds, since record ids repeat between tables. */
    val key: String get() = "${kind.name}-$recordId"

    val isIn: Boolean get() = totalChange.isPositive
    val isOut: Boolean get() = totalChange.isNegative

    /** True when the row touches [id], on either side of a transfer. */
    fun touches(id: Long): Boolean = accountId == id || toAccountId == id

    /** How [id]'s balance moved with this row. */
    fun changeFor(id: Long): Money = when (id) {
        toAccountId -> -accountChange
        accountId -> accountChange
        else -> Money.ZERO
    }

    /** [id]'s balance once this row is counted, or null when the row does not touch it. */
    fun balanceFor(id: Long): Money? = when (id) {
        toAccountId -> toAccountBalanceAfter
        accountId -> accountBalanceAfter
        else -> null
    }
}
