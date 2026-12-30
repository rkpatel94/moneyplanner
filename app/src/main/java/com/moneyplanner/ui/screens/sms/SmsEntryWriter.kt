package com.moneyplanner.ui.screens.sms

import com.moneyplanner.data.repo.CreditCardRepository
import com.moneyplanner.data.repo.ExpenseMetadataRepository
import com.moneyplanner.data.repo.IncomeRepository
import com.moneyplanner.data.repo.ProfileRepository
import javax.inject.Inject

/**
 * Saves a reviewed entry as the record it was filled in as.
 *
 * Each kind goes through the same call the app's own form for it uses, so what is imported
 * cannot be told apart from what is typed in: a card bill lowers what is owed on the card,
 * and a salary stops the forecast expecting it.
 */
class SmsEntryWriter @Inject constructor(
    private val expenseMetadataRepository: ExpenseMetadataRepository,
    private val incomeRepository: IncomeRepository,
    private val profileRepository: ProfileRepository,
    private val creditCardRepository: CreditCardRepository
) {
    /**
     * @param fallbackCategoryId where an expense goes when no category was picked for it.
     * @return false, with nothing written, when the entry has something missing.
     */
    suspend fun write(entry: SmsEntry, fallbackCategoryId: Long?): Boolean {
        val amount = entry.amount ?: return false
        when (entry.kind) {
            SmsEntryKind.EXPENSE -> {
                val expense = entry.toExpense(fallbackCategoryId) ?: return false
                expenseMetadataRepository.addWithTags(expense, entry.tags)
            }
            SmsEntryKind.INCOME -> {
                // Looked up now, so a receipt is never linked to an income since deleted.
                val source = entry.income.sourceId?.let { incomeRepository.getSource(it) }
                val receipt = entry.toIncome(source) ?: return false
                incomeRepository.addTransaction(receipt)
            }
            SmsEntryKind.TRANSFER -> {
                profileRepository.transfer(
                    fromAccountId = entry.transfer.fromAccountId ?: return false,
                    toAccountId = entry.transfer.toAccountId ?: return false,
                    amount = amount,
                    on = entry.date,
                    notes = entry.notes.trim()
                ) ?: return false
            }
            SmsEntryKind.CARD_BILL -> {
                // The card as it is now, since the payment is taken off its current figure.
                val card = entry.cardBill.cardId?.let { creditCardRepository.getById(it) }
                    ?: return false
                creditCardRepository.payBill(
                    card = card,
                    amount = amount,
                    paidOn = entry.date,
                    paymentMethod = entry.cardBill.paymentMethod,
                    accountId = entry.cardBill.accountId,
                    notes = entry.notes.trim()
                )
            }
        }
        return true
    }
}
