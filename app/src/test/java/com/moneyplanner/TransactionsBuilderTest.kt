package com.moneyplanner

import com.moneyplanner.domain.calc.LedgerKind
import com.moneyplanner.domain.model.Account
import com.moneyplanner.domain.model.AccountTransfer
import com.moneyplanner.domain.model.AccountType
import com.moneyplanner.domain.model.FinancialSnapshot
import com.moneyplanner.domain.model.PaymentMethod
import com.moneyplanner.ui.screens.expenses.AccountFilter
import com.moneyplanner.ui.screens.expenses.FlowFilter
import com.moneyplanner.ui.screens.expenses.TransactionFilters
import com.moneyplanner.ui.screens.expenses.TransactionsBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

/**
 * The All transactions list and its summary.
 *
 * The summary has to add up the way a passbook does: opening + money in - money out is the
 * balance. Two things used to break that: a starting balance counted as money in, and a
 * record dated after today counted in "balance now".
 */
class TransactionsBuilderTest {

    private val hdfc = AccountFilter.Account(1, "HDFC")
    private val sbi = AccountFilter.Account(2, "SBI")
    private val december = YearMonth.of(2026, 12)
    private val november = YearMonth.of(2026, 11)

    private fun bank(id: Long, name: String, opening: Long) = Account(
        id = id,
        name = name,
        type = AccountType.BANK,
        openingBalance = rupees(opening),
        openingDate = date("2026-11-01")
    )

    private val snapshot = FinancialSnapshot(
        today = date("2026-12-04"),
        accounts = listOf(bank(1, "HDFC", 40_000), bank(2, "SBI", 10_000)),
        creditCards = listOf(creditCard(id = 1, outstanding = 0)),
        categories = listOf(category(1, "Food"), category(2, "Shopping"), category(3, "Education")),
        incomeTransactions = listOf(
            incomeTransaction(id = 1, amount = 50_000, date = "2026-11-01").copy(accountId = 1)
        ),
        expenses = listOf(
            expense(id = 1, amount = 15_000, date = "2026-11-05", categoryId = 2).assignedTo(1),
            expense(id = 2, amount = 2_000, date = "2026-11-12", method = PaymentMethod.CREDIT_CARD).onCard(1),
            expense(id = 3, amount = 300, date = "2026-11-15", categoryId = 2, method = PaymentMethod.CASH),
            expense(id = 4, amount = 400, date = "2026-12-02", categoryId = 1).assignedTo(1),
            expense(id = 5, amount = 5_000, date = "2026-12-10", categoryId = 3).assignedTo(1)
        ),
        transfers = listOf(
            AccountTransfer(id = 1, fromAccountId = 1, toAccountId = 2, amount = rupees(5_000), date = date("2026-11-10"))
        )
    )

    private fun build(
        month: YearMonth?,
        account: AccountFilter = AccountFilter.All,
        flow: FlowFilter = FlowFilter.ALL,
        categoryId: Long? = null
    ) = TransactionsBuilder.build(snapshot, TransactionFilters(month, account, flow, categoryId))

    @Test
    fun `this month's balance now leaves out what is dated after today`() {
        val state = build(december)

        // November ended on 40,000 + 10,000 + 50,000 - 15,000 - 300.
        assertEquals(rupees(84_700), state.opening)
        assertEquals(rupees(0), state.moneyIn)
        assertEquals(rupees(400), state.moneyOut)
        assertEquals(rupees(84_300), state.balanceNow)
        assertEquals(1, state.upcomingCount)
        assertEquals(rupees(-5_000), state.upcomingNet)
        assertEquals(rupees(79_300), state.closing)
    }

    @Test
    fun `a starting balance opens the account rather than counting as money in`() {
        val state = build(month = null, account = hdfc)

        assertEquals(rupees(40_000), state.opening)
        assertEquals(rupees(50_000), state.moneyIn)
        // Rent, the transfer to SBI and lunch; the school fees are still to come.
        assertEquals(rupees(20_400), state.moneyOut)
        assertEquals(rupees(69_600), state.balanceNow)
        assertEquals(state.opening!! + state.moneyIn - state.moneyOut, state.balanceNow)
        assertEquals(rupees(64_600), state.closing)
    }

    @Test
    fun `a past month ends on its closing balance, with nothing upcoming`() {
        val state = build(november, account = sbi)

        assertEquals(rupees(10_000), state.opening)
        assertEquals(rupees(5_000), state.moneyIn)
        assertEquals(rupees(0), state.moneyOut)
        assertNull(state.balanceNow)
        assertEquals(0, state.upcomingCount)
        assertEquals(rupees(15_000), state.closing)
    }

    @Test
    fun `a transfer is money out of one account and into the other`() {
        val fromHdfc = build(november, account = hdfc).rows.single { it.entry.kind == LedgerKind.TRANSFER }
        val intoSbi = build(november, account = sbi).rows.single { it.entry.kind == LedgerKind.TRANSFER }
        val combined = build(november).rows.single { it.entry.kind == LedgerKind.TRANSFER }

        assertEquals(rupees(-5_000), fromHdfc.amount)
        assertEquals(rupees(5_000), intoSbi.amount)
        assertEquals(rupees(0), combined.amount)
        assertTrue(combined.movesNoCash)
        assertEquals("HDFC → SBI", combined.accountLabel)
        assertEquals(listOf("HDFC", "SBI"), combined.balancesAfter.map { it.accountName })
    }

    @Test
    fun `the account filter offers each account, cards, and what has no account`() {
        val options = build(december).accountOptions

        assertEquals(listOf(AccountFilter.All, hdfc, sbi, AccountFilter.Cards, AccountFilter.NoAccount), options)
    }

    @Test
    fun `no account shows only money that moved through no account`() {
        val rows = build(month = null, account = AccountFilter.NoAccount).rows

        assertEquals(listOf(3L), rows.map { it.entry.recordId })
        assertEquals("No account", rows.single().accountLabel)
    }

    @Test
    fun `cards shows card activity`() {
        val rows = build(month = null, account = AccountFilter.Cards).rows

        assertEquals(listOf(LedgerKind.CARD_PURCHASE), rows.map { it.entry.kind })
        assertEquals("HDFC Card", rows.single().accountLabel)
    }

    @Test
    fun `money in lists what came in, not starting balances`() {
        val rows = build(month = null, flow = FlowFilter.IN).rows

        assertEquals(listOf(LedgerKind.INCOME), rows.map { it.entry.kind })
    }

    @Test
    fun `rows come newest first`() {
        val dates = build(month = null).rows.map { it.entry.date }

        assertEquals(dates.sortedDescending(), dates)
        assertTrue(build(month = null).rows.first().isUpcoming)
    }

    @Test
    fun `a category filter hides balances that would no longer add up`() {
        val state = build(december, categoryId = 1)

        assertEquals(listOf(4L), state.rows.map { it.entry.recordId })
        assertNull(state.opening)
        assertNull(state.balanceNow)
        assertNull(state.closing)
        assertEquals(rupees(400), state.moneyOut)
    }
}
