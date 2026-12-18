package com.moneyplanner

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moneyplanner.core.money.Money
import com.moneyplanner.data.db.AppDatabase
import com.moneyplanner.data.db.DefaultData
import com.moneyplanner.data.repo.AnnualExpenseRepository
import com.moneyplanner.data.repo.BillRepository
import com.moneyplanner.data.repo.BudgetRepository
import com.moneyplanner.data.repo.CategoryRepository
import com.moneyplanner.data.repo.CreditCardRepository
import com.moneyplanner.data.repo.EmiRepository
import com.moneyplanner.data.repo.ExpenseRepository
import com.moneyplanner.data.repo.HistoryEraser
import com.moneyplanner.data.repo.IncomeRepository
import com.moneyplanner.data.repo.PaymentDefaults
import com.moneyplanner.data.repo.PeopleRepository
import com.moneyplanner.data.repo.ProfileRepository
import com.moneyplanner.data.repo.RecordRemover
import com.moneyplanner.data.repo.SavingsRepository
import com.moneyplanner.data.repo.SnapshotRepository
import com.moneyplanner.data.repo.TodayProvider
import com.moneyplanner.domain.calc.BalanceCalculator
import com.moneyplanner.domain.calc.HistoryRange
import com.moneyplanner.domain.calc.SplitParticipant
import com.moneyplanner.domain.model.Account
import com.moneyplanner.domain.model.AccountType
import com.moneyplanner.domain.model.BillAmountType
import com.moneyplanner.domain.model.CreditCard
import com.moneyplanner.domain.model.Emi
import com.moneyplanner.domain.model.Expense
import com.moneyplanner.domain.model.Frequency
import com.moneyplanner.domain.model.GoalPriority
import com.moneyplanner.domain.model.IncomeTransaction
import com.moneyplanner.domain.model.IncomeType
import com.moneyplanner.domain.model.LedgerDirection
import com.moneyplanner.domain.model.PaymentMethod
import com.moneyplanner.domain.model.RecurringBill
import com.moneyplanner.domain.model.Relation
import com.moneyplanner.domain.model.SavingsGoal
import com.moneyplanner.domain.model.Settlement
import com.moneyplanner.domain.model.SettlementDirection
import com.moneyplanner.domain.model.SplitType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * Deleting a span of history, against a real database.
 *
 * The records it removes are the halves of pairs — a bill payment and its expense, a card
 * payment and the figure it took off the card, a shared bill and the balances it created —
 * so what matters is that each goes with its other half, that nothing outside the span is
 * touched, and that what the user set up survives.
 */
@RunWith(AndroidJUnit4::class)
class HistoryEraserTest {

    private lateinit var database: AppDatabase
    private lateinit var profile: ProfileRepository
    private lateinit var income: IncomeRepository
    private lateinit var expenses: ExpenseRepository
    private lateinit var people: PeopleRepository
    private lateinit var bills: BillRepository
    private lateinit var emis: EmiRepository
    private lateinit var cards: CreditCardRepository
    private lateinit var savings: SavingsRepository
    private lateinit var snapshots: SnapshotRepository
    private lateinit var eraser: HistoryEraser
    private var categoryId: Long = 0
    private var hdfc: Long = 0
    private var sbi: Long = 0

    private val todayDate = LocalDate.of(2026, 8, 18)
    private val today = object : TodayProvider {
        override fun today(): LocalDate = todayDate
        override val todayFlow = flowOf(todayDate)
    }

    /** The last seven days, today included. */
    private val lastWeek = HistoryRange(LocalDate.of(2026, 8, 12), todayDate)
    private fun inside(day: Int): LocalDate = LocalDate.of(2026, 8, day)
    private val before: LocalDate = LocalDate.of(2026, 8, 5)

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).build()

        val defaults = PaymentDefaults(database.categoryDao(), database.profileDao())
        profile = ProfileRepository(database.profileDao(), database.categoryDao(), database.familyDao(), today)
        income = IncomeRepository(database.incomeDao(), today)
        expenses = ExpenseRepository(database.expenseDao(), today)
        people = PeopleRepository(database.peopleDao(), database.expenseDao(), database, today)
        bills = BillRepository(
            database.billDao(), database.expenseDao(), database, today, defaults, database.creditCardDao()
        )
        emis = EmiRepository(database.emiDao(), database.expenseDao(), database, today, defaults)
        val annuals = AnnualExpenseRepository(
            database.annualExpenseDao(), database.expenseDao(), database, today, defaults
        )
        cards = CreditCardRepository(database.creditCardDao(), database, today, defaults, database.expenseDao())
        savings = SavingsRepository(database.savingsDao(), today)
        snapshots = SnapshotRepository(
            profile, CategoryRepository(database.categoryDao()), income, expenses, people, emis, cards,
            bills, annuals, savings, BudgetRepository(database.budgetDao(), today), today, Dispatchers.Default
        )
        eraser = HistoryEraser(
            database, snapshots, RecordRemover(expenses, bills, emis, annuals, people),
            income, people, profile, cards, savings, bills, emis, annuals
        )

        database.categoryDao().insertAll(DefaultData.categories())
        categoryId = database.categoryDao().getAll().first().id
        hdfc = profile.addAccount(bank("HDFC", 50_000))
        sbi = profile.addAccount(bank("SBI", 10_000))
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun deletingAWeekRemovesItsRecordsAndKeepsEverythingElse() = runBlocking {
        val rent = bills.getById(bills.add(rentBill()))!!
        val cardId = cards.add(card(outstanding = 8_000))
        val amit = people.addPerson("Amit", Relation.FRIEND, null, "")
        val goalId = savings.add(goal())

        // Before the span: all of this stays.
        expenses.add(spent(600, before, hdfc))
        income.addTransaction(receipt(55_000, before, hdfc))
        bills.markPaid(rent, LocalDate.of(2026, 7, 5), rupees(13_000), LocalDate.of(2026, 7, 5), accountId = hdfc)
        people.addSimpleObligation(amit, rupees(900), LedgerDirection.THEY_OWE_ME, "Tickets", before, null, "")
        savings.contribute(goalId, rupees(1_000), on = before)

        // Inside it: all of this goes.
        expenses.add(spent(400, inside(13), hdfc))
        income.addTransaction(receipt(2_000, inside(14), sbi))
        profile.transfer(hdfc, sbi, rupees(5_000), on = inside(15))
        bills.markPaid(rent, LocalDate.of(2026, 8, 5), rupees(13_000), inside(12), accountId = hdfc)
        cards.payBill(cards.getById(cardId)!!, rupees(3_000), paidOn = inside(14), accountId = sbi)
        people.addSettlement(
            Settlement(0, amit, rupees(700), SettlementDirection.RECEIVED_FROM_THEM, inside(16), PaymentMethod.UPI, hdfc, "")
        )
        people.addSimpleObligation(amit, rupees(300), LedgerDirection.THEY_OWE_ME, "Lunch", inside(16), null, "")
        people.saveSharedExpense(
            description = "Dinner",
            totalAmount = rupees(3_000),
            date = inside(17),
            categoryId = categoryId,
            splitType = SplitType.EQUAL,
            participants = listOf(SplitParticipant(personId = null), SplitParticipant(personId = amit)),
            paidByPersonId = null,
            notes = ""
        )
        savings.contribute(goalId, rupees(2_000), on = inside(18))
        // A correction is dated today, inside the span, and still stays.
        profile.reconcileBalance(computedBalance = Money.ZERO, statedBalance = rupees(250))

        assertEquals(rupees(5_000), cards.getById(cardId)!!.currentOutstanding)

        val preview = eraser.preview(lastWeek)
        val erased = eraser.erase(lastWeek)

        assertEquals("what was shown is what was deleted", preview, erased)
        assertEquals("the ₹400 and August's rent", 2, erased.expenses)
        assertEquals(1, erased.sharedBills)
        assertEquals(9, erased.total)

        val after = snapshots.snapshot.first()
        assertTrue(after.expenses.none { it.date in lastWeek })
        assertEquals(listOf(rupees(13_000), rupees(600)), after.expenses.sortedBy { it.date }.map { it.amount })
        assertEquals(listOf(rupees(55_000)), after.incomeTransactions.map { it.amount })
        assertTrue(after.transfers.isEmpty())
        assertEquals("August's rent is due again", listOf("2026-07"), after.billPayments.map { it.periodKey })
        assertTrue(after.creditCardPayments.isEmpty())
        assertEquals(
            "the payment's amount goes back on the card",
            rupees(8_000),
            cards.getById(cardId)!!.currentOutstanding
        )
        assertTrue(after.settlements.isEmpty())
        assertEquals(
            "the split's balances go with the bill; the older manual entry stays",
            listOf("Tickets"),
            after.ledgerEntries.map { it.description }
        )
        assertTrue(people.sharedExpenses.first().isEmpty())
        assertEquals(listOf(rupees(1_000)), after.contributions.map { it.amount })

        // What the user set up stays, and so does the correction.
        assertEquals(2, after.accounts.size)
        assertEquals(1, after.bills.size)
        assertEquals(1, after.creditCards.size)
        assertEquals(1, after.people.size)
        assertEquals(1, after.goals.size)
        assertEquals(1, after.adjustments.size)

        // As if the week had never been recorded: 60,000 opening + 250 correction
        // + 55,000 salary - 600 spent - 13,000 July rent.
        assertEquals(rupees(101_650), BalanceCalculator.currentBalance(after))
    }

    @Test
    fun anInstallmentPaidInTheSpanIsDueAgain() = runBlocking {
        val emi = emis.getById(emis.add(bikeEmi()))!!
        emis.payInstallment(emi, 7, rupees(4_500), paidOn = LocalDate.of(2026, 7, 5), categoryId = categoryId, accountId = hdfc)
        emis.payInstallment(emi, 8, rupees(4_500), paidOn = inside(14), categoryId = categoryId, accountId = hdfc)

        eraser.erase(lastWeek)

        val after = snapshots.snapshot.first()
        assertEquals(listOf(7), after.emiPayments.map { it.installmentNumber })
        assertEquals(listOf(LocalDate.of(2026, 7, 5)), after.expenses.map { it.date })
        assertEquals(1, after.emis.size)
    }

    @Test
    fun aSpanWithNothingInItDeletesNothing() = runBlocking {
        expenses.add(spent(600, before, hdfc))

        val counts = eraser.erase(lastWeek)

        assertTrue(counts.isEmpty)
        assertEquals(1, snapshots.snapshot.first().expenses.size)
    }

    private fun rupees(amount: Long) = Money.ofRupees(amount)

    private fun bank(name: String, opening: Long) = Account(
        id = 0,
        name = name,
        type = AccountType.BANK,
        openingBalance = rupees(opening),
        openingDate = LocalDate.of(2026, 1, 1)
    )

    private fun spent(amount: Long, on: LocalDate, accountId: Long) = Expense(
        id = 0,
        amount = rupees(amount),
        description = "Groceries",
        categoryId = categoryId,
        date = on,
        paymentMethod = PaymentMethod.UPI,
        accountId = accountId
    )

    private fun receipt(amount: Long, on: LocalDate, accountId: Long) = IncomeTransaction(
        id = 0,
        sourceId = null,
        name = "Salary",
        type = IncomeType.SALARY,
        amount = rupees(amount),
        date = on,
        accountId = accountId,
        periodKey = null,
        notes = ""
    )

    private fun rentBill() = RecurringBill(
        id = 0,
        name = "Rent",
        categoryId = categoryId,
        amountType = BillAmountType.FIXED,
        amount = rupees(13_000),
        minAmount = null,
        maxAmount = null,
        dueDayOfMonth = 5,
        frequency = Frequency.MONTHLY,
        startDate = LocalDate.of(2026, 1, 1),
        endDate = null,
        paymentMethod = PaymentMethod.UPI,
        autoDebit = false,
        isEssential = true,
        isActive = true,
        notes = ""
    )

    private fun card(outstanding: Long) = CreditCard(
        id = 0,
        name = "HDFC Card",
        bank = "HDFC",
        lastFourDigits = "1234",
        creditLimit = rupees(100_000),
        currentOutstanding = rupees(outstanding),
        minimumDue = rupees(outstanding / 20),
        statementDayOfMonth = 1,
        dueDayOfMonth = 15,
        isActive = true,
        notes = "",
        lastUpdated = null
    )

    private fun goal() = SavingsGoal(
        id = 0,
        name = "New phone",
        targetAmount = rupees(50_000),
        targetDate = null,
        priority = GoalPriority.MEDIUM,
        isEmergencyFund = false,
        isAchieved = false,
        notes = ""
    )

    private fun bikeEmi() = Emi(
        id = 0,
        name = "Bike EMI",
        categoryId = null,
        principal = rupees(150_000),
        emiAmount = rupees(4_500),
        interestRatePercent = null,
        startDate = LocalDate.of(2026, 1, 1),
        firstDueDate = LocalDate.of(2026, 1, 5),
        frequency = Frequency.MONTHLY,
        totalInstallments = 36,
        openingPaidInstallments = 0,
        vehicleId = null,
        accountReference = "",
        autoDebit = false,
        isActive = true,
        notes = ""
    )
}
