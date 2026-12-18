package com.moneyplanner

import com.moneyplanner.core.money.Money
import com.moneyplanner.domain.calc.BalanceCalculator
import com.moneyplanner.domain.calc.LedgerCalculator
import com.moneyplanner.domain.calc.LedgerKind
import com.moneyplanner.domain.model.Account
import com.moneyplanner.domain.model.AccountTransfer
import com.moneyplanner.domain.model.AccountType
import com.moneyplanner.domain.model.BalanceAdjustment
import com.moneyplanner.domain.model.CreditCardPayment
import com.moneyplanner.domain.model.FinancialSnapshot
import com.moneyplanner.domain.model.PaymentMethod
import com.moneyplanner.domain.model.SettlementDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The passbook behind All transactions.
 *
 * Its running figures are the balance derivation applied one record at a time, so what
 * matters most is that they never disagree with [BalanceCalculator]: at the end of any
 * day, the total after that day's last row is the day's balance, and an account's figure
 * after its last row is what the accounts screen shows for it.
 */
class LedgerCalculatorTest {

    private fun bank(id: Long, name: String, opening: Long) = Account(
        id = id,
        name = name,
        type = AccountType.BANK,
        openingBalance = rupees(opening),
        openingDate = date("2026-08-01")
    )

    /** A month with one of everything, and one record dated after today. */
    private fun busyMonth() = FinancialSnapshot(
        today = date("2026-08-20"),
        accounts = listOf(bank(1, "HDFC", 40_000), bank(2, "SBI", 10_000)),
        creditCards = listOf(creditCard(id = 1, outstanding = 0)),
        people = listOf(person(1)),
        goals = listOf(goal(1)),
        adjustments = listOf(
            BalanceAdjustment(
                id = 1,
                accountId = 2,
                delta = rupees(-500),
                date = date("2026-08-03"),
                reason = "Bank charges"
            )
        ),
        incomeTransactions = listOf(
            incomeTransaction(id = 1, amount = 55_000, date = "2026-08-01").copy(accountId = 1)
        ),
        expenses = listOf(
            expense(id = 1, amount = 1_200, date = "2026-08-01").assignedTo(1),
            expense(id = 2, amount = 800, date = "2026-08-05").assignedTo(2),
            expense(id = 3, amount = 2_500, date = "2026-08-06", method = PaymentMethod.CREDIT_CARD)
                .onCard(1),
            // Cash with no account: it leaves the total and no account.
            expense(id = 4, amount = 300, date = "2026-08-07", method = PaymentMethod.CASH),
            expense(id = 5, amount = 999, date = "2026-08-25").assignedTo(1)
        ),
        settlements = listOf(
            settlement(id = 1, amount = 1_000, date = "2026-08-10").copy(accountId = 2),
            settlement(
                id = 2,
                amount = 400,
                direction = SettlementDirection.PAID_TO_THEM,
                date = "2026-08-12"
            ).copy(accountId = 1)
        ),
        transfers = listOf(
            AccountTransfer(
                id = 1,
                fromAccountId = 1,
                toAccountId = 2,
                amount = rupees(5_000),
                date = date("2026-08-05")
            )
        ),
        creditCardPayments = listOf(
            CreditCardPayment(
                id = 1,
                cardId = 1,
                amount = rupees(2_500),
                paidDate = date("2026-08-15"),
                accountId = 2,
                notes = ""
            )
        ),
        contributions = listOf(contribution(id = 1, amount = 3_000, date = "2026-08-16"))
    )

    @Test
    fun `the total after each day's last row is that day's balance`() {
        val snap = busyMonth()
        val entries = LedgerCalculator.entries(snap)

        entries.groupBy { it.date }.forEach { (day, rows) ->
            assertEquals("total on $day", BalanceCalculator.balanceAsOf(snap, day), rows.last().totalAfter)
        }
    }

    @Test
    fun `each account's figure after its last row is that account's balance`() {
        val snap = busyMonth()
        val entries = LedgerCalculator.entries(snap)

        entries.map { it.date }.distinct().forEach { day ->
            val expected = BalanceCalculator.accountBalancesAsOf(snap, day).rows
                .associate { it.account.id to it.balance }
            snap.accounts.forEach { account ->
                val last = entries.last { !it.date.isAfter(day) && it.touches(account.id) }
                assertEquals("${account.name} on $day", expected[account.id], last.balanceFor(account.id))
            }
        }
    }

    @Test
    fun `a transfer moves both accounts and leaves the total alone`() {
        val transfer = LedgerCalculator.entries(busyMonth()).single { it.kind == LedgerKind.TRANSFER }

        assertEquals("HDFC → SBI", transfer.title)
        assertEquals(Money.ZERO, transfer.totalChange)
        assertEquals(rupees(-5_000), transfer.changeFor(1))
        assertEquals(rupees(5_000), transfer.changeFor(2))
        // HDFC: 40,000 opening + 55,000 salary - 1,200 spent, then 5,000 out.
        assertEquals(rupees(88_800), transfer.balanceFor(1))
        // SBI: 10,000 opening - 500 charges, then 5,000 in.
        assertEquals(rupees(14_500), transfer.balanceFor(2))
    }

    @Test
    fun `a card purchase keeps its amount but moves no balance until the bill is paid`() {
        val entries = LedgerCalculator.entries(busyMonth())

        val purchase = entries.single { it.kind == LedgerKind.CARD_PURCHASE }
        assertEquals(rupees(2_500), purchase.amount)
        assertEquals(Money.ZERO, purchase.totalChange)
        assertEquals(1L, purchase.cardId)
        assertNull(purchase.accountId)

        val payment = entries.single { it.kind == LedgerKind.CARD_PAYMENT }
        assertEquals(rupees(-2_500), payment.totalChange)
        assertEquals(2L, payment.accountId)
        assertEquals(1L, payment.cardId)
    }

    @Test
    fun `money set aside for a goal stays in the balance`() {
        val saving = LedgerCalculator.entries(busyMonth()).single { it.kind == LedgerKind.SAVING }

        assertEquals(rupees(3_000), saving.amount)
        assertEquals(Money.ZERO, saving.totalChange)
        assertEquals("Set aside for New phone", saving.title)
    }

    @Test
    fun `within a day money comes in before it goes out`() {
        val firstDay = LedgerCalculator.entries(busyMonth()).filter { it.date == date("2026-08-01") }

        assertEquals(
            listOf(LedgerKind.OPENING, LedgerKind.OPENING, LedgerKind.INCOME, LedgerKind.EXPENSE),
            firstDay.map { it.kind }
        )
    }

    @Test
    fun `a payment with no account moves the total and no account`() {
        val entries = LedgerCalculator.entries(busyMonth())
        val index = entries.indexOfFirst { it.kind == LedgerKind.EXPENSE && it.recordId == 4L }
        val cash = entries[index]

        assertNull(cash.accountId)
        assertNull(cash.accountBalanceAfter)
        assertEquals(rupees(-300), cash.totalChange)
        assertEquals(entries[index - 1].totalAfter - rupees(300), cash.totalAfter)
    }

    @Test
    fun `a record dated after today comes last, with the balance it will leave`() {
        val snap = busyMonth()
        val last = LedgerCalculator.entries(snap).last()

        assertEquals(5L, last.recordId)
        assertEquals(date("2026-08-25"), last.date)
        assertEquals(BalanceCalculator.balanceAsOf(snap, date("2026-08-25")), last.totalAfter)
    }

    @Test
    fun `the same id in two tables gives two different keys`() {
        val keys = LedgerCalculator.entries(busyMonth()).map { it.key }

        assertEquals(keys.size, keys.toSet().size)
    }
}
