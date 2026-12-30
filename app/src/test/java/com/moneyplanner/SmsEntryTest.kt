package com.moneyplanner

import com.moneyplanner.core.money.Money
import com.moneyplanner.data.sms.SmsCandidate
import com.moneyplanner.data.sms.SmsSource
import com.moneyplanner.domain.model.Account
import com.moneyplanner.domain.model.AccountType
import com.moneyplanner.domain.model.CreditCard
import com.moneyplanner.domain.model.Expense
import com.moneyplanner.domain.model.FamilyMember
import com.moneyplanner.domain.model.IncomeTransaction
import com.moneyplanner.domain.model.IncomeType
import com.moneyplanner.domain.model.PaymentMethod
import com.moneyplanner.domain.model.Relation
import com.moneyplanner.domain.model.Vehicle
import com.moneyplanner.domain.model.VehicleType
import com.moneyplanner.domain.nlp.BankSmsParser
import com.moneyplanner.domain.nlp.ParsedSms
import com.moneyplanner.ui.screens.sms.SmsEntry
import com.moneyplanner.ui.screens.sms.SmsEntryEditor
import com.moneyplanner.ui.screens.sms.SmsEntryKind
import com.moneyplanner.ui.screens.sms.SmsImportPlan
import com.moneyplanner.ui.screens.sms.SmsImportPlanner
import com.moneyplanner.ui.screens.sms.SmsImportRow
import com.moneyplanner.ui.screens.sms.SmsReviewBuilder
import com.moneyplanner.ui.screens.sms.SmsReviewContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a bank message can be filled in as.
 *
 * An entry made from an SMS has every field its own form has, and two things have to hold.
 * One left alone is saved as exactly the record the app first proposed, so opening the form
 * to look changes nothing. And whatever is filled in reaches the record it belongs to: a
 * person or an account chosen here and dropped on the way to the database would look saved
 * and not be.
 */
class SmsEntryTest {

    private val hdfc = Account(
        id = 1, name = "HDFC Savings", type = AccountType.BANK,
        openingBalance = Money.ZERO, openingDate = date("2026-01-01"), sortOrder = 0
    )
    private val icici = hdfc.copy(id = 2, name = "ICICI Salary", sortOrder = 1)
    private val cash = hdfc.copy(id = 3, name = "Cash", type = AccountType.CASH, sortOrder = 2)
    private val regalia = creditCard(id = 7).copy(name = "HDFC Regalia", bank = "HDFC", lastFourDigits = "1234")
    private val amazonPay = creditCard(id = 8).copy(name = "Amazon Pay ICICI", bank = "ICICI", lastFourDigits = "9012")
    private val salary = incomeSource(id = 3, amount = 85_000, dayOfMonth = 1).copy(accountId = icici.id)
    private val food = category(id = 1, name = "Food")
    private val other = category(id = 2, name = "Other")
    private val ravi = person(id = 4, name = "Ravi")
    private val asha = FamilyMember(id = 5, name = "Asha", relation = Relation.WIFE, isSelf = false)
    private val swift = Vehicle(id = 6, name = "Swift", type = VehicleType.CAR)

    private val context = SmsReviewContext(
        categories = listOf(food, other),
        accounts = listOf(hdfc, icici, cash),
        creditCards = listOf(regalia, amazonPay),
        incomeSources = listOf(salary),
        people = listOf(ravi),
        familyMembers = listOf(asha),
        vehicles = listOf(swift)
    )
    private val nothingSetUp = SmsReviewContext(categories = listOf(food, other))

    private val upi =
        "Sent Rs.500.00\nFrom HDFC Bank A/C *1234\nTo SWIGGY LIMITED\nOn 16/11/26\n" +
            "Ref 631234567890\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808"
    private val cardSpend =
        "INR 2,499.00 spent using ICICI Bank Card XX9012 on 15-Nov-26 on IND*FLIPKART. " +
            "Avl Limit: INR 1,47,501.00."
    private val atm = "Rs.5000 withdrawn from A/c XX1234 at HDFC ATM on 15-11-26. Avl Bal Rs.20000"
    private val cardBill =
        "Rs.8,500.00 debited from A/c XX1234 on 10-11-26 towards ICICI Bank Credit Card " +
            "XX9012 payment. Avl Bal Rs.33,845.00"
    private val salaryCredit =
        "Dear Customer, Your A/C XXXXX4321 has been credited with Rs.85,000.00 on 31/10/26 by " +
            "NEFT from ACME TECHNOLOGIES PVT LTD. Avl Bal Rs.90,500.00 -SBI"
    private val credit =
        "Received Rs.1,250.00 in your Kotak Bank AC X5566 from priya@okicici on 15-11-26." +
            "UPI Ref:631234567890."

    private fun parse(body: String): ParsedSms {
        val parsed = BankSmsParser.parse(body, date("2026-11-16"))
        assertTrue("should parse: ${parsed.ignoredReason}", parsed.isTransaction)
        return parsed
    }

    private fun proposalFor(body: String, with: SmsReviewContext = context): SmsImportPlan {
        val parsed = parse(body)
        return SmsImportPlanner.plan(parsed, parsed.date!!, with)
    }

    private fun entryFor(body: String, with: SmsReviewContext = context): SmsEntry {
        val parsed = parse(body)
        return SmsEntry.from(parsed, parsed.date!!, proposalFor(body, with), with)
    }

    /** The row [body] arrives as in the review list. */
    private fun rowFor(body: String, with: SmsReviewContext = context): SmsImportRow {
        val received = SmsCandidate(
            smsId = 1, sender = "VM-HDFCBK", receivedOn = date("2026-11-16"),
            parsed = parse(body), source = SmsSource.INBOX
        )
        return SmsReviewBuilder.add(emptyList(), listOf(received), with).rows.single()
    }

    // ---- Filled in from the message ----------------------------------------------------------

    @Test
    fun `a upi payment opens with the expense fields filled in`() {
        val entry = entryFor(upi)

        assertEquals(SmsEntryKind.EXPENSE, entry.kind)
        assertEquals(rupees(500), entry.amount)
        assertEquals(parse(upi).suggestedDescription(), entry.description)
        assertEquals(date("2026-11-16"), entry.date)
        assertEquals(food.id, entry.expense.categoryId)
        assertEquals(PaymentMethod.UPI, entry.expense.paymentMethod)
        assertEquals(hdfc.id, entry.expense.accountId)
        assertNull(entry.expense.creditCardId)
    }

    @Test
    fun `a card purchase opens on its card and on no account`() {
        val entry = entryFor(cardSpend)

        assertEquals(SmsEntryKind.EXPENSE, entry.kind)
        assertEquals(PaymentMethod.CREDIT_CARD, entry.expense.paymentMethod)
        assertEquals(amazonPay.id, entry.expense.creditCardId)
        assertNull(entry.expense.accountId)
    }

    @Test
    fun `a salary opens as income linked to its regular income`() {
        val entry = entryFor(salaryCredit)

        assertEquals(SmsEntryKind.INCOME, entry.kind)
        assertEquals("Salary", entry.description)
        assertEquals(IncomeType.SALARY, entry.income.type)
        assertEquals(salary.id, entry.income.sourceId)
        // The account that income is paid into, not simply the first bank.
        assertEquals(icici.id, entry.income.accountId)
    }

    @Test
    fun `a salary with no account of its own goes to the bank the alert is about`() {
        val unplaced = context.copy(incomeSources = listOf(salary.copy(accountId = null)))
        assertEquals(hdfc.id, entryFor(salaryCredit, unplaced).income.accountId)
    }

    @Test
    fun `other money in opens as a one-off receipt into the bank`() {
        val entry = entryFor(credit)

        assertEquals(SmsEntryKind.INCOME, entry.kind)
        assertEquals(IncomeType.OTHER, entry.income.type)
        assertNull(entry.income.sourceId)
        assertEquals(hdfc.id, entry.income.accountId)
    }

    @Test
    fun `an entry left alone is saved as what the app first proposed`() {
        // With nothing set up as well, where a row can name no account and no card.
        listOf(context, nothingSetUp).forEach { setUp ->
            listOf(upi, cardSpend, atm, cardBill, salaryCredit, credit).forEach { body ->
                val proposed = proposalFor(body, setUp)
                // A warning is about whether to import, not about what is written.
                val written = if (proposed is SmsImportPlan.BankDebit) proposed.copy(caution = null) else proposed
                assertEquals(written, entryFor(body, setUp).plan(parse(body), setUp))
            }
        }
    }

    // ---- Recording it as something else -------------------------------------------------------

    @Test
    fun `a payment switched to income starts on the same bank account`() {
        val entry = entryFor(upi).copy(kind = SmsEntryKind.INCOME)
        assertEquals(SmsImportPlan.OtherIncome(hdfc), entry.plan(parse(upi), context))
    }

    @Test
    fun `money in switched to an expense starts on the bank account`() {
        val entry = entryFor(credit).copy(kind = SmsEntryKind.EXPENSE)
        assertEquals(SmsImportPlan.BankDebit(PaymentMethod.UPI, hdfc), entry.plan(parse(credit), context))
    }

    @Test
    fun `a withdrawal switched to an expense is cash taken from the bank`() {
        val entry = entryFor(atm).copy(kind = SmsEntryKind.EXPENSE)
        assertEquals(
            SmsImportPlan.BankDebit(PaymentMethod.DEBIT_CARD, hdfc, isCashWithdrawal = true),
            entry.plan(parse(atm), context)
        )
    }

    @Test
    fun `a payment switched to a transfer goes to the other bank account`() {
        val entry = entryFor(upi).copy(kind = SmsEntryKind.TRANSFER)
        assertEquals(SmsImportPlan.Transfer(from = hdfc, to = icici), entry.plan(parse(upi), context))
    }

    @Test
    fun `money in switched to a transfer arrives in the bank account`() {
        val entry = entryFor(credit).copy(kind = SmsEntryKind.TRANSFER)
        assertEquals(SmsImportPlan.Transfer(from = icici, to = hdfc), entry.plan(parse(credit), context))
    }

    @Test
    fun `a payment switched to a card bill settles the only card there is`() {
        val oneCard = context.copy(creditCards = listOf(regalia))
        val entry = entryFor(upi, oneCard).copy(kind = SmsEntryKind.CARD_BILL)
        assertEquals(SmsImportPlan.CardBillPayment(regalia, hdfc), entry.plan(parse(upi), oneCard))
    }

    // ---- Changing the fields -------------------------------------------------------------------

    @Test
    fun `paying by cash moves the expense to the cash account`() {
        val entry = entryFor(upi).paidBy(PaymentMethod.CASH, context.options)
        assertEquals(PaymentMethod.CASH, entry.expense.paymentMethod)
        assertEquals(cash.id, entry.expense.accountId)
    }

    @Test
    fun `an account the user picked is not moved by the payment method`() {
        val entry = entryFor(upi).spentFrom(icici.id).paidBy(PaymentMethod.CASH, context.options)
        assertEquals(icici.id, entry.expense.accountId)
    }

    @Test
    fun `paying by credit card picks the only card, and changing away drops it`() {
        val oneCard = context.copy(creditCards = listOf(regalia))
        val onCard = entryFor(upi, oneCard).paidBy(PaymentMethod.CREDIT_CARD, oneCard.options)
        assertEquals(regalia.id, onCard.expense.creditCardId)
        assertNull(onCard.expense.accountId)

        val back = onCard.paidBy(PaymentMethod.UPI, oneCard.options)
        assertNull(back.expense.creditCardId)
        assertEquals(hdfc.id, back.expense.accountId)
    }

    @Test
    fun `with several cards the user says which`() {
        assertNull(entryFor(upi).paidBy(PaymentMethod.CREDIT_CARD, context.options).expense.creditCardId)
    }

    @Test
    fun `how a card bill was paid moves its account until the user picks one`() {
        val bill = entryFor(cardBill)
        assertEquals(PaymentMethod.BANK_TRANSFER, bill.cardBill.paymentMethod)
        assertEquals(hdfc.id, bill.cardBill.accountId)

        val inCash = bill.billPaidBy(PaymentMethod.CASH, context.options)
        assertEquals(PaymentMethod.CASH, inCash.cardBill.paymentMethod)
        assertEquals(cash.id, inCash.cardBill.accountId)

        val fromIcici = bill.billPaidFrom(icici.id).billPaidBy(PaymentMethod.CASH, context.options)
        assertEquals(icici.id, fromIcici.cardBill.accountId)
    }

    @Test
    fun `linking a regular income brings its name, type and account`() {
        val linked = entryFor(credit).partOf(salary, parse(credit), context.options)

        assertEquals(salary.id, linked.income.sourceId)
        assertEquals(IncomeType.SALARY, linked.income.type)
        assertEquals(icici.id, linked.income.accountId)
        assertEquals("Salary", linked.description)
    }

    @Test
    fun `an income paid into a closed account leaves the receipt on an open one`() {
        // Its account is not one the form can offer, or one a balance would still show.
        val closed = salary.copy(accountId = 99)
        val linked = entryFor(credit).partOf(closed, parse(credit), context.options)
        assertEquals(hdfc.id, linked.income.accountId)

        val matched = entryFor(salaryCredit, context.copy(incomeSources = listOf(closed)))
        assertEquals(hdfc.id, matched.income.accountId)
    }

    @Test
    fun `unlinking a regular income goes back to what the message called it`() {
        val parsed = parse(credit)
        val unlinked = entryFor(credit).partOf(salary, parsed, context.options).partOf(null, parsed, context.options)

        assertNull(unlinked.income.sourceId)
        assertEquals(parsed.suggestedDescription(), unlinked.description)
    }

    @Test
    fun `a name the user typed survives linking a regular income`() {
        val entry = entryFor(credit).named("November pay").partOf(salary, parse(credit), context.options)
        assertEquals("November pay", entry.description)
    }

    @Test
    fun `a card no longer in use is still offered when the message names it`() {
        val retired = context.copy(creditCards = listOf(regalia, amazonPay.copy(isActive = false)))
        val entry = entryFor(cardSpend, retired)

        assertEquals(listOf(regalia.id), retired.options.creditCards.map { it.id })
        assertEquals(listOf(regalia.id, amazonPay.id), retired.optionsFor(entry).creditCards.map { it.id })
    }

    // ---- What is saved -------------------------------------------------------------------------

    @Test
    fun `everything filled in for an expense reaches the record`() {
        val opened = entryFor(upi)
        val entry = opened.named(" Swiggy dinner ").copy(
            amountText = "450.50",
            date = date("2026-11-15"),
            notes = " Team lunch ",
            expense = opened.expense.copy(
                categoryId = other.id,
                paymentMethod = PaymentMethod.WALLET,
                accountId = icici.id,
                personId = ravi.id,
                familyMemberId = asha.id,
                vehicleId = swift.id,
                tagsText = "office, lunch"
            )
        )

        assertEquals(
            Expense(
                id = 0,
                amount = Money(45_050),
                description = "Swiggy dinner",
                categoryId = other.id,
                date = date("2026-11-15"),
                paymentMethod = PaymentMethod.WALLET,
                accountId = icici.id,
                creditCardId = null,
                personId = ravi.id,
                vehicleId = swift.id,
                familyMemberId = asha.id,
                notes = "Team lunch"
            ),
            entry.toExpense(fallbackCategoryId = food.id)
        )
        assertEquals(listOf("office", "lunch"), entry.tags)
    }

    @Test
    fun `a card purchase is not also taken from an account`() {
        // An account picked before switching to the card would otherwise stay on the record.
        val entry = entryFor(upi).spentFrom(icici.id).paidBy(PaymentMethod.CREDIT_CARD, context.options)
        assertNull(entry.toExpense(fallbackCategoryId = other.id)!!.accountId)
    }

    @Test
    fun `an expense with no category picked goes under the fallback`() {
        val opened = entryFor(upi)
        val entry = opened.copy(expense = opened.expense.copy(categoryId = null))

        assertEquals(other.id, entry.toExpense(fallbackCategoryId = other.id)!!.categoryId)
        assertNull("nothing to file it under", entry.toExpense(fallbackCategoryId = null))
    }

    @Test
    fun `everything filled in for income reaches the record`() {
        val opened = entryFor(credit)
        val entry = opened.named(" Logo design ").copy(
            amountText = "1300",
            date = date("2026-11-14"),
            notes = " Invoice 12 ",
            income = opened.income.copy(type = IncomeType.FREELANCE, accountId = icici.id)
        )

        assertEquals(
            IncomeTransaction(
                id = 0,
                sourceId = null,
                name = "Logo design",
                type = IncomeType.FREELANCE,
                amount = rupees(1_300),
                date = date("2026-11-14"),
                accountId = icici.id,
                periodKey = null,
                notes = "Invoice 12"
            ),
            entry.toIncome(source = null)
        )
    }

    @Test
    fun `a linked receipt is stamped with the month it was for`() {
        // Paid on the last day of October for the salary due on 1 November.
        val record = entryFor(salaryCredit).toIncome(salary)!!

        assertEquals(date("2026-10-31"), record.date)
        assertEquals(salary.id, record.sourceId)
        assertEquals("2026-11", record.periodKey)
    }

    @Test
    fun `income with no name is saved under its type`() {
        val entry = entryFor(credit).named("  ")
        assertEquals("Other", entry.toIncome(source = null)!!.name)
    }

    // ---- What has to be fixed first ------------------------------------------------------------

    @Test
    fun `an entry needs an amount above zero`() {
        assertTrue(entryFor(upi).problems().none)
        listOf("", "0", ".").forEach { typed ->
            assertNotNull("\"$typed\"", entryFor(upi).copy(amountText = typed).problems().amount)
        }
    }

    @Test
    fun `a transfer needs two different accounts`() {
        val entry = entryFor(atm)
        assertTrue(entry.problems().none)

        val missing = entry.copy(transfer = entry.transfer.copy(toAccountId = null))
        assertEquals("Choose both accounts", missing.problems().transfer)

        val same = entry.copy(transfer = entry.transfer.copy(toAccountId = entry.transfer.fromAccountId))
        assertEquals("Choose two different accounts", same.problems().transfer)
    }

    @Test
    fun `a card bill needs its card`() {
        // Two cards and a message that names neither: the app does not guess.
        val entry = entryFor(upi).copy(kind = SmsEntryKind.CARD_BILL)
        assertNotNull(entry.problems().card)
        assertTrue(entry.copy(cardBill = entry.cardBill.copy(cardId = regalia.id)).problems().none)
    }

    @Test
    fun `a problem on a kind that is not chosen does not hold the entry back`() {
        // No accounts to transfer between and no card to pay, which an expense does not need.
        assertTrue(entryFor(upi, nothingSetUp).problems().none)
    }

    @Test
    fun `the first thing missing is what is said beside Done`() {
        val opened = entryFor(cardBill)
        assertNull(opened.problems().first)

        val onNoCard = opened.copy(cardBill = opened.cardBill.copy(cardId = null))
        assertEquals("Choose which card this bill was for", onNoCard.problems().first)
        // In the order the form asks for them.
        assertEquals("Enter an amount greater than zero", onNoCard.copy(amountText = "").problems().first)
    }

    // ---- Checking a row without opening it -----------------------------------------------------

    @Test
    fun `a row lists what was added beyond its headline`() {
        val opened = entryFor(upi)
        assertEquals(emptyList<String>(), opened.extras(context))

        val filled = opened.copy(
            notes = "Team lunch",
            expense = opened.expense.copy(
                personId = ravi.id, familyMemberId = asha.id, vehicleId = swift.id, tagsText = "office, lunch"
            )
        )
        assertEquals(
            listOf("With Ravi", "For Asha", "Swift", "#office #lunch", "Team lunch"),
            filled.extras(context)
        )
    }

    @Test
    fun `an income row lists its type and where a regular income went`() {
        val opened = entryFor(credit)
        val freelance = opened.copy(income = opened.income.copy(type = IncomeType.FREELANCE))
        assertEquals(listOf("Freelance"), freelance.extras(context))

        // The headline names the income and its month, but not the account.
        assertEquals(listOf("Into ICICI Salary"), entryFor(salaryCredit).extras(context))
    }

    @Test
    fun `a card bill row says how it was paid when that is not a bank transfer`() {
        val opened = entryFor(cardBill)
        assertEquals(emptyList<String>(), opened.extras(context))
        assertEquals(
            listOf("Paid by UPI"),
            opened.billPaidBy(PaymentMethod.UPI, context.options).extras(context)
        )
    }

    @Test
    fun `a withdrawal row names its bank only when it is not the usual one`() {
        // Its headline reads "Cash withdrawal → Cash", which leaves the bank out.
        val opened = entryFor(atm)
        assertEquals(emptyList<String>(), opened.extras(context))

        val fromIcici = opened.copy(transfer = opened.transfer.copy(fromAccountId = icici.id))
        assertEquals(listOf("From ICICI Salary"), fromIcici.extras(context))
    }

    // ---- What the form offers ------------------------------------------------------------------

    @Test
    fun `a transfer is offered with two accounts and a card bill with a card`() {
        fun kindsWith(accounts: List<Account>, cards: List<CreditCard>): List<SmsEntryKind> {
            val setUp = context.copy(accounts = accounts, creditCards = cards)
            val row = rowFor(upi, setUp)
            return SmsEntryEditor(row, row.entry, setUp.optionsFor(row.entry), setUp.incomeSources).kinds
        }

        assertEquals(SmsEntryKind.entries.toList(), kindsWith(listOf(hdfc, icici), listOf(regalia)))
        assertEquals(
            "one account has nowhere to move money to",
            listOf(SmsEntryKind.EXPENSE, SmsEntryKind.INCOME),
            kindsWith(listOf(hdfc), emptyList())
        )
    }

    @Test
    fun `a row is headed by its description, or by the message for a move of money`() {
        val spent = rowFor(upi)
        assertEquals("Team lunch", spent.copy(entry = spent.entry.named(" Team lunch ")).title)
        assertEquals("left blank", "Swiggy Limited", spent.copy(entry = spent.entry.named(" ")).title)

        // A transfer has no description field, so one typed before switching to it is not shown.
        val moved = spent.copy(entry = spent.entry.named("Team lunch").copy(kind = SmsEntryKind.TRANSFER))
        assertEquals("Swiggy Limited", moved.title)
    }
}
