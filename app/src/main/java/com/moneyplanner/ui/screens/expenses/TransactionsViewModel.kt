package com.moneyplanner.ui.screens.expenses

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moneyplanner.core.money.Money
import com.moneyplanner.core.money.sumOfMoney
import com.moneyplanner.data.repo.SnapshotRepository
import com.moneyplanner.data.repo.TodayProvider
import com.moneyplanner.di.DefaultDispatcher
import com.moneyplanner.domain.calc.LedgerCalculator
import com.moneyplanner.domain.calc.LedgerEntry
import com.moneyplanner.domain.calc.LedgerKind
import com.moneyplanner.domain.model.Category
import com.moneyplanner.domain.model.CategoryType
import com.moneyplanner.domain.model.FinancialSnapshot
import com.moneyplanner.ui.nav.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject

/**
 * All transactions: every movement of money, in and out, with the account it went through
 * and what was left afterwards, filtered by account.
 *
 * It used to list expenses alone, so salary and repayments never appeared, nothing said which
 * account paid, and there was no way to see one bank's movements on their own. Each row now
 * names its account and shows that account's balance and the overall total once it is
 * counted, like a passbook, and the header gives the period's opening and closing balance
 * for whatever is selected.
 *
 * Opened from the dashboard's "no account" route, it starts on the records with no account,
 * from every month, since those can sit anywhere in the history.
 */
@HiltViewModel
class TransactionsViewModel @Inject constructor(
    snapshotRepository: SnapshotRepository,
    private val today: TodayProvider,
    savedStateHandle: SavedStateHandle,
    @DefaultDispatcher computation: CoroutineDispatcher
) : ViewModel() {

    private val unassignedOnly: Boolean = savedStateHandle.get<Boolean>(Routes.ARG_UNASSIGNED) ?: false

    private val filters = MutableStateFlow(
        TransactionFilters(
            month = if (unassignedOnly) null else YearMonth.from(today.today()),
            account = if (unassignedOnly) AccountFilter.NoAccount else AccountFilter.All
        )
    )

    val state: StateFlow<TransactionsState> = combine(snapshotRepository.snapshot, filters) { snapshot, filters ->
        TransactionsBuilder.build(snapshot, filters, unassignedOnly)
    }
        .flowOn(computation)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = TransactionsState(filters = filters.value, unassignedOnly = unassignedOnly)
        )

    fun previousMonth() = filters.update { f -> f.copy(month = (f.month ?: currentMonth()).minusMonths(1)) }
    fun nextMonth() = filters.update { f -> f.copy(month = (f.month ?: currentMonth()).plusMonths(1)) }
    fun showAllTime(all: Boolean) = filters.update { it.copy(month = if (all) null else currentMonth()) }
    fun selectAccount(filter: AccountFilter) = filters.update { it.copy(account = filter) }
    fun selectFlow(flow: FlowFilter) = filters.update { it.copy(flow = flow) }
    fun selectCategory(id: Long?) = filters.update { it.copy(categoryId = id) }

    private fun currentMonth(): YearMonth = YearMonth.from(today.today())
}

/** The list and its summary for one set of filters: pure, so it can be tested without a screen. */
internal object TransactionsBuilder {

    fun build(
        snapshot: FinancialSnapshot,
        filters: TransactionFilters,
        unassignedOnly: Boolean = false
    ): TransactionsState {
        val ledger = LedgerCalculator.entries(snapshot)
        val accountNames = snapshot.accounts.associate { it.id to it.name }
        val cardNames = snapshot.creditCards.associate { it.id to it.name }

        // Every account that has ever moved money, closed ones included, so a closed
        // account's history can still be looked at on its own.
        val usedAccounts = ledger.flatMap { listOfNotNull(it.accountId, it.toAccountId) }.toSet()
        val accountOptions = buildList {
            add(AccountFilter.All)
            snapshot.accounts
                .filter { !it.isArchived || it.id in usedAccounts }
                .sortedBy { it.sortOrder }
                .forEach { add(AccountFilter.Account(it.id, it.name)) }
            if (ledger.any { it.kind == LedgerKind.CARD_PURCHASE || it.kind == LedgerKind.CARD_PAYMENT }) {
                add(AccountFilter.Cards)
            }
            if (ledger.any(::hasNoAccount) || filters.account == AccountFilter.NoAccount) {
                add(AccountFilter.NoAccount)
            }
        }
        // A filter for an account that no longer exists falls back to everything.
        val account = filters.account.takeIf { it in accountOptions } ?: AccountFilter.All

        val inPeriod: (LedgerEntry) -> Boolean = { entry ->
            filters.month == null || YearMonth.from(entry.date) == filters.month
        }
        val forAccount: (LedgerEntry) -> Boolean = { entry ->
            when (account) {
                AccountFilter.All -> true
                is AccountFilter.Account -> entry.touches(account.id)
                AccountFilter.Cards -> entry.kind == LedgerKind.CARD_PURCHASE || entry.kind == LedgerKind.CARD_PAYMENT
                AccountFilter.NoAccount -> hasNoAccount(entry)
            }
        }

        val rows = ledger
            .filter { inPeriod(it) && forAccount(it) }
            .map { entry -> row(entry, account, accountNames, cardNames, snapshot.today) }
            .filter { row ->
                // An account's starting balance is where it began, not money that moved.
                when (filters.flow) {
                    FlowFilter.ALL -> true
                    FlowFilter.IN -> row.amount.isPositive && row.entry.kind != LedgerKind.OPENING
                    FlowFilter.OUT -> row.amount.isNegative && row.entry.kind != LedgerKind.OPENING
                }
            }
            .filter { row -> filters.categoryId == null || row.entry.categoryId == filters.categoryId }
            .asReversed()

        // Opening and closing balances only mean something for one account or for the total.
        val balanceOf: ((LedgerEntry) -> Money?)? = when (account) {
            AccountFilter.All -> { entry -> entry.totalAfter }
            is AccountFilter.Account -> { entry -> entry.balanceFor(account.id) }
            else -> null
        }
        val beforePeriod = balanceOf?.let { of ->
            if (filters.month == null) {
                Money.ZERO
            } else {
                ledger.lastOrNull { it.date < filters.month.atDay(1) && forAccount(it) }?.let(of) ?: Money.ZERO
            }
        }
        val closing = balanceOf?.let { of ->
            val periodEnd = filters.month?.atEndOfMonth() ?: LocalDate.MAX
            ledger.lastOrNull { !it.date.isAfter(periodEnd) && forAccount(it) }?.let(of) ?: Money.ZERO
        }

        // A period that includes today splits at today: what has happened makes up money in,
        // money out and the balance now, and what is recorded for later dates is shown on
        // its own, so "balance now" is never a figure that counts next week's rent.
        val includesToday = filters.month == null || filters.month == YearMonth.from(snapshot.today)
        val happened = if (includesToday) rows.filterNot { it.isUpcoming } else rows
        val upcoming = if (includesToday) rows.filter { it.isUpcoming } else emptyList()
        val balanceNow = if (includesToday) {
            balanceOf?.let { of ->
                ledger.lastOrNull { !it.date.isAfter(snapshot.today) && forAccount(it) }?.let(of) ?: Money.ZERO
            }
        } else {
            null
        }
        val balancesApply = filters.categoryId == null && filters.flow == FlowFilter.ALL

        // Starting balances dated inside the period belong with the opening figure rather
        // than with money in, so the summary reads opening + in - out = balance.
        val starts = happened.filter { it.entry.kind == LedgerKind.OPENING }
        val flows = happened.filter { it.entry.kind != LedgerKind.OPENING }
        val opening = beforePeriod?.let { it + starts.sumOfMoney { row -> row.amount } }

        return TransactionsState(
            filters = filters.copy(account = account),
            accountOptions = accountOptions,
            rows = rows,
            moneyIn = flows.filter { it.amount.isPositive }.sumOfMoney { it.amount },
            moneyOut = flows.filter { it.amount.isNegative }.sumOfMoney { it.amount }.abs(),
            upcomingCount = upcoming.size,
            upcomingNet = upcoming.sumOfMoney { it.amount },
            opening = opening.takeIf { balancesApply },
            balanceNow = balanceNow.takeIf { balancesApply },
            closing = closing.takeIf { balancesApply },
            categories = snapshot.categories.filter { it.type == CategoryType.EXPENSE && !it.isArchived },
            today = snapshot.today,
            unassignedOnly = unassignedOnly,
            isLoading = false
        )
    }

    private fun row(
        entry: LedgerEntry,
        filter: AccountFilter,
        accountNames: Map<Long, String>,
        cardNames: Map<Long, String>,
        today: LocalDate
    ): TransactionRow {
        val accountLabel = when {
            entry.kind == LedgerKind.TRANSFER ->
                "${accountNames[entry.accountId] ?: "Account"} → ${accountNames[entry.toAccountId] ?: "account"}"
            entry.kind == LedgerKind.CARD_PURCHASE ->
                entry.cardId?.let { cardNames[it] } ?: "Card not chosen"
            entry.accountId != null -> accountNames[entry.accountId] ?: "Closed account"
            entry.kind == LedgerKind.SAVING -> "Savings goal"
            else -> "No account"
        }
        // In one account's view a transfer is money in or out of that account; in the
        // combined view it is neither, since the total does not move.
        val amount = when (filter) {
            is AccountFilter.Account -> entry.changeFor(filter.id)
            else -> entry.totalChange
        }
        val balances = when (filter) {
            is AccountFilter.Account -> listOfNotNull(
                entry.balanceFor(filter.id)?.let { BalanceAfter(accountNames[filter.id] ?: "Account", it) }
            )
            else -> listOfNotNull(
                entry.accountBalanceAfter?.let { BalanceAfter(accountNames[entry.accountId] ?: "Account", it) },
                entry.toAccountBalanceAfter?.let { BalanceAfter(accountNames[entry.toAccountId] ?: "Account", it) }
            )
        }
        return TransactionRow(
            entry = entry,
            accountLabel = accountLabel,
            amount = amount,
            movesNoCash = entry.kind == LedgerKind.CARD_PURCHASE || entry.kind == LedgerKind.SAVING ||
                (entry.kind == LedgerKind.TRANSFER && filter !is AccountFilter.Account),
            balancesAfter = balances,
            totalAfter = entry.totalAfter,
            isUpcoming = entry.date.isAfter(today)
        )
    }

    /** Money that moved through no account the app can name, or a card purchase with no card. */
    private fun hasNoAccount(entry: LedgerEntry): Boolean = when (entry.kind) {
        LedgerKind.CARD_PURCHASE -> entry.cardId == null
        LedgerKind.TRANSFER, LedgerKind.SAVING, LedgerKind.OPENING -> false
        else -> entry.accountId == null
    }
}

/** Which money the list shows: everything, one account, card activity, or what has no account. */
sealed interface AccountFilter {
    val label: String

    data object All : AccountFilter {
        override val label = "All accounts"
    }

    data class Account(val id: Long, val name: String) : AccountFilter {
        override val label get() = name
    }

    data object Cards : AccountFilter {
        override val label = "Cards"
    }

    data object NoAccount : AccountFilter {
        override val label = "No account"
    }
}

enum class FlowFilter(val label: String) { ALL("In and out"), IN("Money in"), OUT("Money out") }

data class TransactionFilters(
    /** The month shown, or null for every month. */
    val month: YearMonth? = YearMonth.now(),
    val account: AccountFilter = AccountFilter.All,
    val flow: FlowFilter = FlowFilter.ALL,
    val categoryId: Long? = null
)

/** An account's balance once a row is counted. */
data class BalanceAfter(val accountName: String, val balance: Money)

data class TransactionRow(
    val entry: LedgerEntry,
    /** Where the money went through: an account, "HDFC → Cash", a card, or "No account". */
    val accountLabel: String,
    /** Signed for the view: positive in, negative out. */
    val amount: Money,
    /** A transfer in the combined view, a card purchase or a savings entry: no balance moves. */
    val movesNoCash: Boolean,
    val balancesAfter: List<BalanceAfter>,
    val totalAfter: Money,
    /** Recorded for a later date: counted in the running balances, not yet happened. */
    val isUpcoming: Boolean
)

data class TransactionsState(
    val filters: TransactionFilters = TransactionFilters(),
    val accountOptions: List<AccountFilter> = listOf(AccountFilter.All),
    /** Newest first. */
    val rows: List<TransactionRow> = emptyList(),
    /** What came in during the period, up to today when the period includes today. */
    val moneyIn: Money = Money.ZERO,
    /** What went out during the period, up to today when the period includes today. */
    val moneyOut: Money = Money.ZERO,
    /** Rows in a period that includes today that are dated after it. */
    val upcomingCount: Int = 0,
    /** Their net effect: negative when more is due to go out than come in. */
    val upcomingNet: Money = Money.ZERO,
    /** Balance before the period, for the total or one account; null where it means nothing. */
    val opening: Money? = null,
    /** Balance today, when the period includes today; on the same terms as [opening]. */
    val balanceNow: Money? = null,
    /** Balance at the end of the period, upcoming rows included; on the same terms as [opening]. */
    val closing: Money? = null,
    val categories: List<Category> = emptyList(),
    val today: LocalDate = LocalDate.now(),
    val unassignedOnly: Boolean = false,
    val isLoading: Boolean = true
)
