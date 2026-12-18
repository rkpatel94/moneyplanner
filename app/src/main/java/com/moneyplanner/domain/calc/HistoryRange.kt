package com.moneyplanner.domain.calc

import com.moneyplanner.core.money.Money
import com.moneyplanner.core.money.sumOfMoney
import com.moneyplanner.domain.model.ExpenseLinkType
import com.moneyplanner.domain.model.FinancialSnapshot
import com.moneyplanner.domain.model.LedgerSourceType
import com.moneyplanner.domain.model.PersonLedgerEntry
import com.moneyplanner.domain.model.SettlementDirection
import com.moneyplanner.domain.model.SharedExpense
import java.time.LocalDate

/** The ready-made spans the delete-history option offers, each ending today. */
enum class HistoryPreset(val label: String) {
    LAST_7_DAYS("Last 7 days"),
    LAST_15_DAYS("Last 15 days"),
    LAST_MONTH("Last 1 month"),
    CUSTOM("Custom dates")
}

/** A span of days, both ends included. */
data class HistoryRange(val from: LocalDate, val to: LocalDate) {
    operator fun contains(date: LocalDate): Boolean = !date.isBefore(from) && !date.isAfter(to)
}

object HistoryRanges {

    /**
     * The days a preset covers, counting today as the last one: "last 7 days" is today and
     * the six before it, and "last month" runs from the day after this date last month.
     * A custom span needs both ends, the first on or before the last, or there is none.
     */
    fun rangeFor(
        preset: HistoryPreset,
        today: LocalDate,
        customFrom: LocalDate? = null,
        customTo: LocalDate? = null
    ): HistoryRange? = when (preset) {
        HistoryPreset.LAST_7_DAYS -> HistoryRange(today.minusDays(6), today)
        HistoryPreset.LAST_15_DAYS -> HistoryRange(today.minusDays(14), today)
        HistoryPreset.LAST_MONTH -> HistoryRange(today.minusMonths(1).plusDays(1), today)
        HistoryPreset.CUSTOM ->
            if (customFrom != null && customTo != null && !customFrom.isAfter(customTo)) {
                HistoryRange(customFrom, customTo)
            } else {
                null
            }
    }

    /**
     * What deleting [range] would remove, counted before anything is touched.
     *
     * Records that move or earmark money, dated inside the span. What the user has set up
     * — accounts, bills, loans, cards, people, goals — is never in it, and neither are
     * balance corrections, which hold the opening balances the rest is measured from.
     */
    fun countIn(
        snapshot: FinancialSnapshot,
        sharedExpenses: List<SharedExpense>,
        range: HistoryRange
    ): HistoryCounts {
        val expenses = snapshot.expenses.filter { it.date in range }
        val income = snapshot.incomeTransactions.filter { it.date in range }
        val settlements = snapshot.settlements.filter { it.date in range }
        val cardPayments = snapshot.creditCardPayments.filter { it.paidDate in range }
        val sharedBills = sharedExpenses.filter { it.date in range }
        val sharedIds = sharedBills.mapTo(HashSet()) { it.id }
        return HistoryCounts(
            // A shared bill's own payment goes with the bill, so it is counted once, as the
            // bill. Its money still left the account and stays in money out.
            expenses = expenses.count {
                !(it.linkType == ExpenseLinkType.SHARED_EXPENSE && it.linkId in sharedIds)
            },
            income = income.size,
            settlements = settlements.size,
            transfers = snapshot.transfers.count { it.date in range },
            cardPayments = cardPayments.size,
            savings = snapshot.contributions.count { it.date in range },
            personEntries = manualEntriesIn(snapshot.ledgerEntries, range).size,
            sharedBills = sharedBills.size,
            moneyIn = income.sumOfMoney { it.amount } +
                settlements.filter { it.direction == SettlementDirection.RECEIVED_FROM_THEM }.sumOfMoney { it.amount },
            moneyOut = expenses.filter { it.movesCash }.sumOfMoney { it.amount } +
                cardPayments.sumOfMoney { it.amount } +
                settlements.filter { it.direction == SettlementDirection.PAID_TO_THEM }.sumOfMoney { it.amount }
        )
    }

    /** "They owe me" and "I owe them" entries typed in by hand; split ones go with their bill. */
    fun manualEntriesIn(entries: List<PersonLedgerEntry>, range: HistoryRange): List<PersonLedgerEntry> =
        entries.filter { it.sourceType == LedgerSourceType.MANUAL && it.date in range }
}

/** How many records of each kind a span holds, and the money they moved. */
data class HistoryCounts(
    val expenses: Int = 0,
    val income: Int = 0,
    val settlements: Int = 0,
    val transfers: Int = 0,
    val cardPayments: Int = 0,
    val savings: Int = 0,
    val personEntries: Int = 0,
    val sharedBills: Int = 0,
    val moneyIn: Money = Money.ZERO,
    val moneyOut: Money = Money.ZERO
) {
    val total: Int
        get() = expenses + income + settlements + transfers + cardPayments + savings + personEntries + sharedBills

    val isEmpty: Boolean get() = total == 0

    /** Each non-empty kind as a short phrase, for the confirmation. */
    fun describe(): List<String> = listOfNotNull(
        plural(expenses, "expense"),
        plural(income, "income receipt"),
        plural(settlements, "payment to or from people", "payments to or from people"),
        plural(transfers, "transfer between accounts", "transfers between accounts"),
        plural(cardPayments, "card bill payment"),
        plural(savings, "savings entry", "savings entries"),
        plural(personEntries, "amount owed to or by someone", "amounts owed to or by someone"),
        plural(sharedBills, "shared bill")
    )

    private fun plural(n: Int, one: String, many: String = one + "s"): String? =
        if (n == 0) null else "$n ${if (n == 1) one else many}"
}
