package com.moneyplanner.ui.screens.expenses

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.SouthWest
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moneyplanner.core.money.IndianFormat
import com.moneyplanner.core.time.DateUtil
import com.moneyplanner.domain.calc.LedgerKind
import com.moneyplanner.ui.components.ChipSelector
import com.moneyplanner.ui.components.DropdownField
import com.moneyplanner.ui.components.EmptyState
import com.moneyplanner.ui.components.MoneyText
import com.moneyplanner.ui.components.MonthSelector
import com.moneyplanner.ui.components.SectionCard
import com.moneyplanner.ui.components.StatusPill
import com.moneyplanner.ui.components.SummaryRow
import com.moneyplanner.ui.theme.MoneyTheme
import java.time.YearMonth

/**
 * All transactions: every movement of money, in and out, newest first.
 *
 * Each row says which account the money went through and what that account and the total
 * held once it was counted. Filters across the top pick one account, the cards, or what has
 * no account; whether to show money in, out or both; and a spending category. The header
 * gives the period's opening and closing balance for whatever is selected.
 *
 * Opened from the dashboard's "no account" route it starts on those records, from every month.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionsScreen(
    onBack: () -> Unit,
    onAddExpense: () -> Unit,
    onEditExpense: (Long) -> Unit,
    onEditIncome: (Long) -> Unit = {},
    onEditSettlement: (personId: Long, settlementId: Long) -> Unit = { _, _ -> },
    onEditTransfer: (Long) -> Unit = {},
    onEditContribution: (goalId: Long, contributionId: Long) -> Unit = { _, _ -> },
    onOpenCard: (Long) -> Unit = {},
    onOpenAccounts: () -> Unit = {},
    viewModel: TransactionsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("All transactions") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { padding ->
        val open: (TransactionRow) -> Unit = { row ->
            val entry = row.entry
            when (entry.kind) {
                LedgerKind.EXPENSE, LedgerKind.CARD_PURCHASE -> onEditExpense(entry.recordId)
                LedgerKind.INCOME -> onEditIncome(entry.recordId)
                LedgerKind.SETTLEMENT_IN, LedgerKind.SETTLEMENT_OUT ->
                    entry.parentId?.let { onEditSettlement(it, entry.recordId) }
                LedgerKind.TRANSFER -> onEditTransfer(entry.recordId)
                LedgerKind.SAVING -> entry.parentId?.let { onEditContribution(it, entry.recordId) }
                LedgerKind.CARD_PAYMENT -> entry.cardId?.let(onOpenCard)
                LedgerKind.OPENING, LedgerKind.ADJUSTMENT -> onOpenAccounts()
            }
        }

        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, top = 4.dp, end = 20.dp, bottom = 104.dp)
        ) {
            item(key = "filters") {
                Filters(state, viewModel)
                Spacer(Modifier.height(12.dp))
            }

            item(key = "summary") {
                Summary(state)
                Spacer(Modifier.height(8.dp))
            }

            if (state.rows.isEmpty() && !state.isLoading) {
                item(key = "empty") {
                    EmptyState(
                        icon = Icons.AutoMirrored.Filled.ReceiptLong,
                        title = "Nothing here",
                        message = when (val month = state.filters.month) {
                            null -> "No money matches these filters."
                            else -> "No money matches these filters in ${DateUtil.formatMonth(month)}."
                        },
                        actionLabel = "Add an expense",
                        onAction = onAddExpense
                    )
                }
            }

            items(state.rows, key = { it.entry.key }) { row ->
                TransactionRowItem(row = row, showYear = state.filters.month == null, onClick = { open(row) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@Composable
private fun Filters(state: TransactionsState, viewModel: TransactionsViewModel) {
    val filters = state.filters
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val month = filters.month
        if (month != null) {
            MonthSelector(
                month = month,
                currentMonth = YearMonth.from(state.today),
                onPrevious = viewModel::previousMonth,
                onNext = viewModel::nextMonth
            )
        }
        TextButton(onClick = { viewModel.showAllTime(month != null) }) {
            Text(if (month != null) "Show every month" else "Show one month at a time")
        }

        ChipSelector(
            label = "Account",
            options = state.accountOptions,
            selected = filters.account,
            onSelect = viewModel::selectAccount,
            optionLabel = { it.label }
        )
        ChipSelector(
            options = FlowFilter.entries,
            selected = filters.flow,
            onSelect = viewModel::selectFlow,
            optionLabel = { it.label }
        )
        if (state.categories.isNotEmpty()) {
            DropdownField(
                value = filters.categoryId,
                options = listOf<Long?>(null) + state.categories.map { it.id },
                onSelect = viewModel::selectCategory,
                label = "Spending category",
                optionLabel = { id ->
                    if (id == null) "Every category" else state.categories.firstOrNull { it.id == id }?.name ?: "Category"
                }
            )
        }
    }
}

/** The period at a glance: what it started with, what came in and went out, what it ended on. */
@Composable
private fun Summary(state: TransactionsState) {
    val colors = MoneyTheme.colors
    val period = state.filters.month?.let { DateUtil.formatMonth(it) } ?: "Every month"
    SectionCard(title = "${state.filters.account.label} · $period") {
        val upcomingLabel = if (state.upcomingCount == 1) "1 upcoming" else "${state.upcomingCount} upcoming"
        state.opening?.let { SummaryRow("Opening balance", it) }
        SummaryRow("Money in", state.moneyIn, amountColor = colors.positive)
        SummaryRow("Money out", state.moneyOut, amountColor = colors.negative)
        when {
            state.balanceNow != null -> {
                HorizontalDivider(color = colors.borderSubtle, modifier = Modifier.padding(vertical = 4.dp))
                SummaryRow("Balance now", state.balanceNow, emphasise = true)
                if (state.upcomingCount > 0) {
                    SummaryRow(
                        label = upcomingLabel,
                        amount = state.upcomingNet,
                        supporting = "Dated after today",
                        colorBySign = true,
                        showSign = true
                    )
                    state.closing?.let { SummaryRow("After upcoming", it) }
                }
            }
            state.closing != null -> {
                HorizontalDivider(color = colors.borderSubtle, modifier = Modifier.padding(vertical = 4.dp))
                SummaryRow("Closing balance", state.closing, emphasise = true)
            }
            state.upcomingCount > 0 -> SummaryRow(
                label = upcomingLabel,
                amount = state.upcomingNet,
                supporting = "Dated after today",
                colorBySign = true,
                showSign = true
            )
        }
        if (state.opening == null && state.closing == null &&
            state.filters.account.let { it is AccountFilter.All || it is AccountFilter.Account }
        ) {
            Text(
                "Balances are shown when no category or in/out filter is set.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
    }
}

@Composable
private fun TransactionRowItem(row: TransactionRow, showYear: Boolean, onClick: () -> Unit) {
    val colors = MoneyTheme.colors
    val entry = row.entry
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.Top
    ) {
        KindIcon(row)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (if (showYear) DateUtil.formatDate(entry.date) else DateUtil.formatDayMonth(entry.date)) +
                    " · " + row.accountLabel,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            // What was left once this was counted: the account it went through, then the total.
            val after = buildList {
                row.balancesAfter.forEach { add("${it.accountName} ${IndianFormat.format(it.balance)}") }
                add("Total ${IndianFormat.format(row.totalAfter)}")
            }.joinToString(" · ")
            Text(
                "After: $after",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textTertiary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            when {
                row.movesNoCash -> {
                    MoneyText(entry.amount, color = colors.textSecondary)
                    Text(
                        when (entry.kind) {
                            LedgerKind.CARD_PURCHASE -> "On card"
                            LedgerKind.SAVING -> "Set aside"
                            else -> "Moved"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textTertiary
                    )
                }
                else -> MoneyText(
                    row.amount,
                    showSign = true,
                    color = if (row.amount.isPositive) colors.positive else colors.negative
                )
            }
            if (row.isUpcoming) {
                Spacer(Modifier.height(4.dp))
                StatusPill(text = "Upcoming")
            }
        }
    }
}

@Composable
private fun KindIcon(row: TransactionRow) {
    val colors = MoneyTheme.colors
    val (icon, tint) = when (row.entry.kind) {
        LedgerKind.OPENING -> Icons.Default.AccountBalance to colors.textSecondary
        LedgerKind.ADJUSTMENT -> Icons.Default.Tune to colors.textSecondary
        LedgerKind.TRANSFER -> Icons.Default.SwapHoriz to MaterialTheme.colorScheme.primary
        LedgerKind.CARD_PURCHASE, LedgerKind.CARD_PAYMENT -> Icons.Default.CreditCard to MaterialTheme.colorScheme.primary
        LedgerKind.SAVING -> Icons.Default.Savings to colors.textSecondary
        else -> if (row.amount.isPositive) {
            Icons.Default.SouthWest to colors.positive
        } else {
            Icons.Default.NorthEast to colors.negative
        }
    }
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon as ImageVector, contentDescription = row.entry.kind.label, tint = tint, modifier = Modifier.size(20.dp))
    }
}
