package com.moneyplanner

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moneyplanner.core.money.Money
import com.moneyplanner.data.db.AppDatabase
import com.moneyplanner.data.db.DefaultData
import com.moneyplanner.data.db.dao.ExpenseMetadataDao
import com.moneyplanner.data.db.entity.TagEntity
import com.moneyplanner.data.repo.CreditCardRepository
import com.moneyplanner.data.repo.ExpenseMetadataRepository
import com.moneyplanner.data.repo.ExpenseRepository
import com.moneyplanner.data.repo.FamilyRepository
import com.moneyplanner.data.repo.IncomeRepository
import com.moneyplanner.data.repo.PaymentDefaults
import com.moneyplanner.data.repo.PeopleRepository
import com.moneyplanner.data.repo.ProfileRepository
import com.moneyplanner.data.repo.TodayProvider
import com.moneyplanner.data.repo.VehicleRepository
import com.moneyplanner.domain.model.Account
import com.moneyplanner.domain.model.AccountTransfer
import com.moneyplanner.domain.model.AccountType
import com.moneyplanner.domain.model.CreditCard
import com.moneyplanner.domain.model.CreditCardPayment
import com.moneyplanner.domain.model.Expense
import com.moneyplanner.domain.model.Frequency
import com.moneyplanner.domain.model.IncomeSource
import com.moneyplanner.domain.model.IncomeTransaction
import com.moneyplanner.domain.model.IncomeType
import com.moneyplanner.domain.model.PaymentMethod
import com.moneyplanner.domain.model.Relation
import com.moneyplanner.domain.model.Vehicle
import com.moneyplanner.domain.model.VehicleType
import com.moneyplanner.ui.screens.sms.SmsEntry
import com.moneyplanner.ui.screens.sms.SmsEntryKind
import com.moneyplanner.ui.screens.sms.SmsEntryWriter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * Saving entries made from bank messages, against a real database.
 *
 * The form can ask for every field there is, and it counts for nothing if one is dropped on
 * the way to its table. So each test fills an entry in and reads the record back whole.
 */
@RunWith(AndroidJUnit4::class)
class SmsEntryWriterTest {

    private lateinit var database: AppDatabase
    private lateinit var profile: ProfileRepository
    private lateinit var income: IncomeRepository
    private lateinit var expenses: ExpenseRepository
    private lateinit var cards: CreditCardRepository
    private lateinit var metadata: ExpenseMetadataRepository
    private lateinit var writer: SmsEntryWriter
    private var categoryId: Long = 0
    private var hdfc: Long = 0
    private var sbi: Long = 0

    private val today = object : TodayProvider {
        private val date = LocalDate.of(2026, 8, 18)
        override fun today(): LocalDate = date
        override val todayFlow = flowOf(date)
    }
    private val day = LocalDate.of(2026, 8, 14)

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
        cards = CreditCardRepository(database.creditCardDao(), database, today, defaults, database.expenseDao())
        metadata = ExpenseMetadataRepository(database.expenseMetadataDao(), expenses, database)
        writer = SmsEntryWriter(metadata, income, profile, cards)

        database.categoryDao().insertAll(DefaultData.categories())
        categoryId = database.categoryDao().getAll().first().id
        hdfc = profile.addAccount(bank("HDFC"))
        sbi = profile.addAccount(bank("SBI"))
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun everyFieldOfAnExpenseIsSaved() = runBlocking {
        val ravi = PeopleRepository(database.peopleDao(), database.expenseDao(), database, today)
            .addPerson("Ravi", Relation.FRIEND, null, "")
        val asha = FamilyRepository(database.familyDao()).add("Asha", Relation.WIFE)
        val swift = VehicleRepository(database.vehicleDao())
            .add(Vehicle(id = 0, name = "Swift", type = VehicleType.CAR))

        val entry = entry(SmsEntryKind.EXPENSE, "450.50").copy(
            expense = SmsEntry.ExpenseDetails(
                categoryId = categoryId,
                paymentMethod = PaymentMethod.WALLET,
                accountId = sbi,
                personId = ravi,
                familyMemberId = asha,
                vehicleId = swift,
                tagsText = "office, lunch"
            )
        )
        assertTrue(writer.write(entry, fallbackCategoryId = null))

        val saved = expenses.all.first().single()
        assertEquals(
            Expense(
                id = saved.id,
                amount = Money(45_050),
                description = "Swiggy dinner",
                categoryId = categoryId,
                date = day,
                paymentMethod = PaymentMethod.WALLET,
                accountId = sbi,
                personId = ravi,
                vehicleId = swift,
                familyMemberId = asha,
                notes = "Team lunch"
            ),
            saved
        )
        assertEquals(listOf("lunch", "office"), metadata.tagsForExpense(saved.id))
    }

    @Test
    fun anExpenseWhoseTagsCannotBeSavedIsNotSavedEither() = runBlocking {
        // The message stays in the list to be tried again. Had the expense been kept, trying
        // again would record the same money twice.
        val refusing = object : ExpenseMetadataDao by database.expenseMetadataDao() {
            override suspend fun insertTag(tag: TagEntity): Long = error("the tag was refused")
        }
        val failing = SmsEntryWriter(
            ExpenseMetadataRepository(refusing, expenses, database), income, profile, cards
        )
        val entry = entry(SmsEntryKind.EXPENSE, "450").copy(
            expense = SmsEntry.ExpenseDetails(categoryId = categoryId, tagsText = "office")
        )

        assertTrue(runCatching { failing.write(entry, categoryId) }.isFailure)
        assertTrue(expenses.all.first().isEmpty())
    }

    @Test
    fun aReceiptOfARegularIncomeSettlesTheMonthItWasFor() = runBlocking {
        val salary = income.addSource(salaryDueOnTheFirst())
        val entry = entry(SmsEntryKind.INCOME, "85000").copy(
            // In the bank on the last day of July, for the salary due on 1 August.
            date = LocalDate.of(2026, 7, 31),
            description = "August pay",
            income = SmsEntry.IncomeDetails(type = IncomeType.SALARY, sourceId = salary, accountId = sbi)
        )
        assertTrue(writer.write(entry, categoryId))

        val saved = income.transactions.first().single()
        assertEquals(
            IncomeTransaction(
                id = saved.id,
                sourceId = salary,
                name = "August pay",
                type = IncomeType.SALARY,
                amount = Money.ofRupees(85_000),
                date = LocalDate.of(2026, 7, 31),
                accountId = sbi,
                periodKey = "2026-08",
                notes = "Team lunch"
            ),
            saved
        )
    }

    @Test
    fun aReceiptOfAnIncomeDeletedSinceIsSavedAsAOneOff() = runBlocking {
        val salary = income.addSource(salaryDueOnTheFirst())
        val entry = entry(SmsEntryKind.INCOME, "85000").copy(
            income = SmsEntry.IncomeDetails(type = IncomeType.SALARY, sourceId = salary, accountId = sbi)
        )
        income.deleteSource(salary)
        assertTrue(writer.write(entry, categoryId))

        val saved = income.transactions.first().single()
        assertNull(saved.sourceId)
        assertNull(saved.periodKey)
        assertEquals(sbi, saved.accountId)
    }

    @Test
    fun aCardBillLowersTheCardAndLeavesTheAccountChosen() = runBlocking {
        val card = cards.add(regalia(outstanding = 8_000))
        val entry = entry(SmsEntryKind.CARD_BILL, "3000").copy(
            cardBill = SmsEntry.CardBillDetails(
                cardId = card, accountId = sbi, paymentMethod = PaymentMethod.UPI
            )
        )
        assertTrue(writer.write(entry, categoryId))

        assertEquals(Money.ofRupees(5_000), cards.getById(card)!!.currentOutstanding)
        val saved = cards.payments.first().single()
        assertEquals(
            CreditCardPayment(
                id = saved.id,
                cardId = card,
                amount = Money.ofRupees(3_000),
                paidDate = day,
                accountId = sbi,
                notes = "Team lunch",
                paymentMethod = PaymentMethod.UPI
            ),
            saved
        )
        assertTrue("paying a card is not spending", expenses.all.first().isEmpty())
    }

    @Test
    fun aTransferIsSavedBetweenTheTwoAccounts() = runBlocking {
        val entry = entry(SmsEntryKind.TRANSFER, "5000").copy(
            transfer = SmsEntry.TransferDetails(fromAccountId = sbi, toAccountId = hdfc)
        )
        assertTrue(writer.write(entry, categoryId))

        val saved = profile.transfers.first().single()
        assertEquals(
            AccountTransfer(
                id = saved.id,
                fromAccountId = sbi,
                toAccountId = hdfc,
                amount = Money.ofRupees(5_000),
                date = day,
                notes = "Team lunch"
            ),
            saved
        )
    }

    @Test
    fun anEntryWithSomethingMissingSavesNothing() = runBlocking {
        // Complete for every kind but for the amount, so that it is the amount each one refuses.
        val noAmount = entry(SmsEntryKind.EXPENSE, "").copy(
            transfer = SmsEntry.TransferDetails(fromAccountId = sbi, toAccountId = hdfc),
            cardBill = SmsEntry.CardBillDetails(cardId = cards.add(regalia(outstanding = 8_000)))
        )
        SmsEntryKind.entries.forEach { kind ->
            assertFalse("$kind with no amount", writer.write(noAmount.copy(kind = kind), categoryId))
        }
        assertFalse("no category", writer.write(entry(SmsEntryKind.EXPENSE, "10"), fallbackCategoryId = null))
        assertFalse("no accounts", writer.write(entry(SmsEntryKind.TRANSFER, "10"), categoryId))
        assertFalse("no card", writer.write(entry(SmsEntryKind.CARD_BILL, "10"), categoryId))
        val toItself = SmsEntry.TransferDetails(fromAccountId = hdfc, toAccountId = hdfc)
        assertFalse(
            "one account twice",
            writer.write(entry(SmsEntryKind.TRANSFER, "10").copy(transfer = toItself), categoryId)
        )

        assertTrue(expenses.all.first().isEmpty())
        assertTrue(income.transactions.first().isEmpty())
        assertTrue(profile.transfers.first().isEmpty())
        assertTrue(cards.payments.first().isEmpty())
    }

    private fun entry(kind: SmsEntryKind, amount: String) = SmsEntry(
        kind = kind, amountText = amount, description = "Swiggy dinner", date = day, notes = "Team lunch"
    )

    private fun bank(name: String) = Account(
        id = 0, name = name, type = AccountType.BANK,
        openingBalance = Money.ofRupees(50_000), openingDate = LocalDate.of(2026, 1, 1)
    )

    private fun salaryDueOnTheFirst() = IncomeSource(
        id = 0, name = "Salary", type = IncomeType.SALARY, amount = Money.ofRupees(85_000),
        dayOfMonth = 1, frequency = Frequency.MONTHLY, startDate = LocalDate.of(2026, 1, 1),
        endDate = null, annualIncrementPercent = 0.0, accountId = hdfc, isActive = true, notes = ""
    )

    private fun regalia(outstanding: Long) = CreditCard(
        id = 0, name = "Regalia", bank = "HDFC", lastFourDigits = "1234",
        creditLimit = Money.ofRupees(100_000), currentOutstanding = Money.ofRupees(outstanding),
        minimumDue = Money.ZERO, statementDayOfMonth = 1, dueDayOfMonth = 15,
        isActive = true, notes = "", lastUpdated = null
    )
}
