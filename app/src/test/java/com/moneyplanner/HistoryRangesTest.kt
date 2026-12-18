package com.moneyplanner

import com.moneyplanner.domain.calc.HistoryCounts
import com.moneyplanner.domain.calc.HistoryPreset
import com.moneyplanner.domain.calc.HistoryRange
import com.moneyplanner.domain.calc.HistoryRanges
import com.moneyplanner.domain.model.AccountTransfer
import com.moneyplanner.domain.model.BalanceAdjustment
import com.moneyplanner.domain.model.CreditCardPayment
import com.moneyplanner.domain.model.ExpenseLinkType
import com.moneyplanner.domain.model.FinancialSnapshot
import com.moneyplanner.domain.model.LedgerSourceType
import com.moneyplanner.domain.model.PaymentMethod
import com.moneyplanner.domain.model.SettlementDirection
import com.moneyplanner.domain.model.SharedExpense
import com.moneyplanner.domain.model.SplitType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The spans the delete-history option offers, and what it says a span holds. */
class HistoryRangesTest {

    private val today = date("2026-12-04")

    @Test
    fun `the presets end today and count today as one of their days`() {
        assertEquals(
            HistoryRange(date("2026-11-28"), today),
            HistoryRanges.rangeFor(HistoryPreset.LAST_7_DAYS, today)
        )
        assertEquals(
            HistoryRange(date("2026-11-20"), today),
            HistoryRanges.rangeFor(HistoryPreset.LAST_15_DAYS, today)
        )
        assertEquals(
            HistoryRange(date("2026-11-05"), today),
            HistoryRanges.rangeFor(HistoryPreset.LAST_MONTH, today)
        )
    }

    @Test
    fun `a month back from the end of a long month starts on its first day`() {
        // A month before 31 March is 28 February, so the span starts on 1 March.
        assertEquals(
            HistoryRange(date("2026-03-01"), date("2026-03-31")),
            HistoryRanges.rangeFor(HistoryPreset.LAST_MONTH, date("2026-03-31"))
        )
    }

    @Test
    fun `custom dates need both ends, in order`() {
        assertNull(HistoryRanges.rangeFor(HistoryPreset.CUSTOM, today))
        assertNull(HistoryRanges.rangeFor(HistoryPreset.CUSTOM, today, customFrom = date("2026-11-01")))
        assertNull(
            HistoryRanges.rangeFor(HistoryPreset.CUSTOM, today, date("2026-11-10"), date("2026-11-09"))
        )
        assertEquals(
            HistoryRange(date("2026-11-10"), date("2026-11-10")),
            HistoryRanges.rangeFor(HistoryPreset.CUSTOM, today, date("2026-11-10"), date("2026-11-10"))
        )
    }

    @Test
    fun `both ends of a span are inside it`() {
        val range = HistoryRange(date("2026-11-10"), date("2026-11-12"))

        assertTrue(date("2026-11-10") in range)
        assertTrue(date("2026-11-12") in range)
        assertFalse(date("2026-11-09") in range)
        assertFalse(date("2026-11-13") in range)
    }

    @Test
    fun `counting takes only what is dated inside the span`() {
        val range = HistoryRange(date("2026-11-28"), today)
        val snap = FinancialSnapshot(
            today = today,
            accounts = listOf(account(opening = 20_000)),
            // Kept whatever its date: corrections hold the balances the rest is measured from.
            adjustments = listOf(
                BalanceAdjustment(id = 1, accountId = 1, delta = rupees(700), date = date("2026-11-30"), reason = "")
            ),
            incomeTransactions = listOf(
                incomeTransaction(id = 1, amount = 50_000, date = "2026-12-01"),
                incomeTransaction(id = 2, amount = 50_000, date = "2026-11-01")
            ),
            expenses = listOf(
                expense(id = 1, amount = 400, date = "2026-11-28"),
                expense(id = 2, amount = 900, date = "2026-12-04", method = PaymentMethod.CREDIT_CARD),
                expense(id = 3, amount = 600, date = "2026-11-27"),
                expense(
                    id = 4,
                    amount = 1_500,
                    date = "2026-12-02",
                    linkType = ExpenseLinkType.SHARED_EXPENSE,
                    linkId = 7
                )
            ),
            settlements = listOf(
                settlement(id = 1, amount = 250, date = "2026-12-02"),
                settlement(id = 2, amount = 100, direction = SettlementDirection.PAID_TO_THEM, date = "2026-12-03")
            ),
            transfers = listOf(
                AccountTransfer(id = 1, fromAccountId = 1, toAccountId = 2, amount = rupees(1_000), date = date("2026-12-01"))
            ),
            creditCardPayments = listOf(
                CreditCardPayment(id = 1, cardId = 1, amount = rupees(2_000), paidDate = date("2026-12-03"), accountId = null, notes = "")
            ),
            contributions = listOf(contribution(id = 1, amount = 500, date = "2026-12-01")),
            ledgerEntries = listOf(
                ledgerEntry(id = 1, amount = 300, date = "2026-12-01"),
                ledgerEntry(id = 2, amount = 750, date = "2026-12-02")
                    .copy(sourceType = LedgerSourceType.SHARED_EXPENSE, sourceId = 7),
                ledgerEntry(id = 3, amount = 300, date = "2026-11-01")
            )
        )
        val shared = listOf(
            SharedExpense(
                id = 7,
                description = "Dinner",
                totalAmount = rupees(1_500),
                date = date("2026-12-02"),
                categoryId = null,
                splitType = SplitType.EQUAL,
                paidByPersonId = null,
                notes = ""
            )
        )

        val counts = HistoryRanges.countIn(snap, shared, range)

        assertEquals("the shared bill's own payment is counted once, as the bill", 2, counts.expenses)
        assertEquals(1, counts.income)
        assertEquals(2, counts.settlements)
        assertEquals(1, counts.transfers)
        assertEquals(1, counts.cardPayments)
        assertEquals(1, counts.savings)
        assertEquals("entries from a split go with their bill", 1, counts.personEntries)
        assertEquals(1, counts.sharedBills)
        assertEquals(10, counts.total)
        // The salary and the money received back.
        assertEquals(rupees(50_250), counts.moneyIn)
        // Cash spending, the shared bill, the card bill and the money paid back. The card
        // purchase is not counted: it takes no cash until its bill is paid.
        assertEquals(rupees(400 + 1_500 + 2_000 + 100), counts.moneyOut)
    }

    @Test
    fun `the summary names each kind present, singular or plural`() {
        val counts = HistoryCounts(expenses = 1, income = 2, savings = 2, personEntries = 1)

        assertEquals(
            listOf(
                "1 expense",
                "2 income receipts",
                "2 savings entries",
                "1 amount owed to or by someone"
            ),
            counts.describe()
        )
        assertEquals(6, counts.total)
        assertTrue(HistoryCounts().isEmpty)
    }
}
