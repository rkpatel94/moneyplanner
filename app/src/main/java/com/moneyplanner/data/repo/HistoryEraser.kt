package com.moneyplanner.data.repo

import androidx.room.withTransaction
import com.moneyplanner.data.db.AppDatabase
import com.moneyplanner.domain.calc.HistoryCounts
import com.moneyplanner.domain.calc.HistoryRange
import com.moneyplanner.domain.calc.HistoryRanges
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deletes everything recorded between two dates, the "delete history" option in Settings.
 *
 * Each record goes through the repository that owns its event, never straight from its
 * table: a paid bill's expense undoes that period so the bill is expected again rather than
 * left paid with the money back in the balance; a shared bill takes its split and the
 * balances it created; a card payment puts what it took off the card back on. The whole
 * span is one transaction, so a failure part-way leaves every record as it was.
 *
 * What the user has set up stays: accounts, bills, loans, cards, people and goals. So do
 * balance corrections, since one of them is usually the opening balance everything else is
 * measured from, and deleting it would make every balance afterwards wrong.
 */
@Singleton
class HistoryEraser @Inject constructor(
    private val database: AppDatabase,
    private val snapshotRepository: SnapshotRepository,
    private val recordRemover: RecordRemover,
    private val incomeRepository: IncomeRepository,
    private val peopleRepository: PeopleRepository,
    private val profileRepository: ProfileRepository,
    private val cardRepository: CreditCardRepository,
    private val savingsRepository: SavingsRepository,
    private val billRepository: BillRepository,
    private val emiRepository: EmiRepository,
    private val annualRepository: AnnualExpenseRepository
) {

    suspend fun preview(range: HistoryRange): HistoryCounts =
        HistoryRanges.countIn(snapshotRepository.snapshot.first(), peopleRepository.sharedExpenses.first(), range)

    /** Deletes what [preview] counted, and returns those counts. */
    suspend fun erase(range: HistoryRange): HistoryCounts {
        // Read before the transaction opens, so the reads never wait on the write lock.
        val snapshot = snapshotRepository.snapshot.first()
        val shared = peopleRepository.sharedExpenses.first()
        val counts = HistoryRanges.countIn(snapshot, shared, range)
        if (counts.isEmpty) return counts

        database.withTransaction {
            // Shared bills first: each takes its own expense and balances with it.
            shared.filter { it.date in range }.forEach { peopleRepository.deleteSharedExpense(it.id) }

            // A linked expense is undone through its bill, EMI or yearly expense. Deleting a
            // record twice is harmless, which matters here: undoing a period removes every
            // expense for it, and the loop may then reach one of those.
            snapshot.expenses.filter { it.date in range }.forEach { recordRemover.deleteExpense(it) }

            // Payments whose expense was moved to another date still leave this span.
            snapshot.billPayments.filter { it.paidDate in range }
                .forEach { billRepository.undoPayment(it.billId, it.periodKey) }
            val emis = snapshot.emis.associateBy { it.id }
            snapshot.emiPayments.filter { it.paidDate in range }.forEach { payment ->
                emis[payment.emiId]?.let { emiRepository.undoInstallment(it, payment.installmentNumber) }
            }
            snapshot.annualExpensePayments.filter { it.paidDate in range }
                .forEach { annualRepository.undoPayment(it.annualExpenseId, it.year) }

            HistoryRanges.manualEntriesIn(snapshot.ledgerEntries, range)
                .forEach { peopleRepository.deleteEntry(it.id) }
            snapshot.settlements.filter { it.date in range }.forEach { peopleRepository.deleteSettlement(it.id) }
            snapshot.incomeTransactions.filter { it.date in range }.forEach { incomeRepository.deleteTransaction(it.id) }
            snapshot.transfers.filter { it.date in range }.forEach { profileRepository.deleteTransfer(it.id) }
            snapshot.creditCardPayments.filter { it.paidDate in range }.forEach { cardRepository.deletePayment(it.id) }
            snapshot.contributions.filter { it.date in range }.forEach { savingsRepository.deleteContribution(it.id) }
        }
        return counts
    }
}
