package com.moneyplanner.ui.screens.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moneyplanner.core.money.Money
import com.moneyplanner.core.time.DateUtil
import com.moneyplanner.data.backup.AutoBackupManager
import com.moneyplanner.data.backup.BackupManager
import com.moneyplanner.data.backup.BackupPreview
import com.moneyplanner.data.backup.ExportResult
import com.moneyplanner.data.backup.TransactionExporter
import com.moneyplanner.data.backup.PdfTransactionExporter
import com.moneyplanner.data.backup.CsvExpenseImporter
import com.moneyplanner.data.backup.CsvImportResult
import com.moneyplanner.data.backup.RestoreResult
import com.moneyplanner.data.prefs.AppSettings
import com.moneyplanner.data.prefs.SettingsStore
import com.moneyplanner.data.prefs.ThemeMode
import com.moneyplanner.data.repo.CategoryRemoval
import com.moneyplanner.data.repo.CategoryRepository
import com.moneyplanner.data.repo.HistoryEraser
import com.moneyplanner.data.repo.ProfileRepository
import com.moneyplanner.data.repo.ResetOutcome
import com.moneyplanner.data.repo.ResetRepository
import com.moneyplanner.data.repo.ResetStep
import com.moneyplanner.data.repo.SnapshotRepository
import com.moneyplanner.data.repo.TodayProvider
import com.moneyplanner.domain.calc.BalanceCalculator
import com.moneyplanner.domain.calc.BackupHealth
import com.moneyplanner.domain.calc.BackupHealthCalculator
import com.moneyplanner.domain.calc.HistoryCounts
import com.moneyplanner.domain.calc.HistoryRange
import com.moneyplanner.domain.model.Category
import com.moneyplanner.domain.model.CategoryType
import com.moneyplanner.domain.model.UserProfile
import com.moneyplanner.work.AutoBackupScheduler
import com.moneyplanner.work.ReminderScheduler
import com.moneyplanner.di.DefaultDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import java.time.LocalDate

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsStore: SettingsStore,
    private val profileRepository: ProfileRepository,
    private val backupManager: BackupManager,
    private val transactionExporter: TransactionExporter,
    private val pdfTransactionExporter: PdfTransactionExporter,
    private val csvExpenseImporter: CsvExpenseImporter,
    private val reminderScheduler: ReminderScheduler,
    private val autoBackupManager: AutoBackupManager,
    private val autoBackupScheduler: AutoBackupScheduler,
    private val resetRepository: ResetRepository,
    private val ledgerRepair: com.moneyplanner.data.repo.LedgerRepair,
    private val historyEraser: HistoryEraser,
    private val today: TodayProvider,
    snapshotRepository: SnapshotRepository,
    @DefaultDispatcher private val computation: CoroutineDispatcher
) : ViewModel() {

    val state: StateFlow<SettingsState> = combine(
        settingsStore.settings,
        snapshotRepository.snapshot
    ) { settings, snapshot ->
        SettingsState(
            settings = settings,
            profile = snapshot.profile,
            currentBalance = BalanceCalculator.currentBalance(snapshot),
            backupFolderName = autoBackupManager.folderDisplayName(settings.backupFolderUri),
            backupHealth = BackupHealthCalculator.assess(
                lastBackupEpochDay = settings.lastBackupEpochDay,
                autoBackupConfigured = settings.canAutoBackup,
                // Counted from the records that would actually be lost, so the warning
                // stays quiet on an install with almost nothing in it.
                recordCount = snapshot.expenses.size +
                    snapshot.incomeTransactions.size +
                    snapshot.settlements.size +
                    snapshot.emiPayments.size +
                    snapshot.billPayments.size +
                    snapshot.contributions.size,
                today = snapshot.today,
                // A failure of the weekly copy is reported on its own, so a backup file made
                // by hand since then cannot make the status look healthy while it is not.
                autoBackupFailedEpochDay = settings.autoBackupFailedEpochDay,
                autoBackupFailureReason = settings.autoBackupFailureReason
            ),
            today = snapshot.today,
            isLoading = false
        )
    }
        .flowOn(computation)
        .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsState()
    )

    private val _events = MutableStateFlow<SettingsEvent?>(null)
    val events: StateFlow<SettingsEvent?> = _events.asStateFlow()

    private val _isResetting = MutableStateFlow(false)
    val isResetting: StateFlow<Boolean> = _isResetting.asStateFlow()

    private val _historyPreview = MutableStateFlow<HistoryPreview?>(null)
    /** What deleting the chosen dates would remove, shown before anything is deleted. */
    val historyPreview: StateFlow<HistoryPreview?> = _historyPreview.asStateFlow()

    private val _isErasingHistory = MutableStateFlow(false)
    val isErasingHistory: StateFlow<Boolean> = _isErasingHistory.asStateFlow()

    fun clearEvent() {
        _events.value = null
    }

    fun updateName(name: String) {
        viewModelScope.launch {
            profileRepository.saveProfile(state.value.profile.copy(displayName = name))
        }
    }

    /**
     * Records the balance the user says they actually have.
     *
     * The difference from the computed balance is stored as a visible correction rather
     * than by rewriting history, so the number stays explainable afterwards.
     */
    fun setCurrentBalance(text: String) {
        val stated = Money.parseOrNull(text) ?: return
        viewModelScope.launch {
            profileRepository.reconcileBalance(
                computedBalance = state.value.currentBalance,
                statedBalance = stated
            )
            _events.value = SettingsEvent.Message("Balance updated.")
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsStore.setThemeMode(mode) }
    }

    fun setForecastMonths(months: Int) {
        viewModelScope.launch { settingsStore.setForecastMonths(months) }
    }

    fun setEmergencyMonths(months: Int) {
        viewModelScope.launch {
            profileRepository.saveProfile(state.value.profile.copy(emergencyFundMonths = months))
        }
    }

    // ---- Notifications ----------------------------------------------------------

    /**
     * Turning reminders on replaces whatever check is queued, so the first one arrives at
     * the hour shown on the screen rather than at one chosen before they were turned off.
     *
     * The hour is read back from the store rather than from [state], which only follows the
     * store while the screen is collecting it and can lag behind a write made a moment ago.
     */
    fun setRemindersEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setReminders(enabled = enabled)
            if (enabled) {
                reminderScheduler.scheduleDailyCheck(settingsStore.settings.first().reminderHour)
            } else {
                reminderScheduler.cancel()
            }
        }
    }

    fun setReminderOption(
        daysBefore: Int? = null,
        hour: Int? = null,
        emis: Boolean? = null,
        bills: Boolean? = null,
        cards: Boolean? = null,
        people: Boolean? = null,
        weeklySummary: Boolean? = null
    ) {
        viewModelScope.launch {
            settingsStore.setReminders(
                daysBefore = daysBefore,
                hour = hour,
                emis = emis,
                bills = bills,
                cards = cards,
                people = people,
                weeklySummary = weeklySummary
            )
            // A new hour replaces the check already queued, which was timed for the old one.
            if (hour != null && settingsStore.settings.first().remindersEnabled) {
                reminderScheduler.scheduleDailyCheck(hour)
            }
        }
    }

    // ---- Security ---------------------------------------------------------------

    fun setPin(pin: String) {
        viewModelScope.launch {
            settingsStore.setPin(pin)
            _events.value = SettingsEvent.Message("App lock is on.")
        }
    }

    fun disableAppLock() {
        viewModelScope.launch {
            settingsStore.setAppLockEnabled(false)
            _events.value = SettingsEvent.Message("App lock is off.")
        }
    }

    fun setBiometricEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setBiometricEnabled(enabled) }
    }

    // ---- Backup and export ------------------------------------------------------

    /**
     * Writes a backup file and hands it to the share sheet.
     *
     * The run is recorded, so the status above reflects it. Only this counts as a backup:
     * the CSV and Excel exports are extracts, and neither can restore the app, so treating
     * them as backups would quiet a warning that is still true.
     *
     * Whether the user actually filed the shared copy anywhere is beyond what the app can
     * know, exactly as it is for an automatic copy written to a folder that might later be
     * deleted. What is certain is that a backup was made, and saying so is closer to true
     * than telling somebody who backs up weekly that they never have.
     *
     * It records the run and nothing more. A failed backup to the chosen folder stays on
     * record, because a file shared by hand does nothing to fix the folder, and clearing the
     * failure here would hide that the weekly copy has stopped.
     */
    fun exportBackup() {
        viewModelScope.launch {
            runCatching { backupManager.exportJson(today.today()) }
                .onSuccess { file ->
                    settingsStore.recordBackupRun(today.today().toEpochDay())
                    _events.value = SettingsEvent.ShareFile(file, "application/json")
                }
                .onFailure {
                    _events.value = SettingsEvent.Message("The backup could not be created.")
                }
        }
    }

    fun exportCsv() {
        viewModelScope.launch {
            runCatching { backupManager.exportExpensesCsv(today.today()) }
                .onSuccess { _events.value = SettingsEvent.ShareFile(it, "text/csv") }
                .onFailure {
                    _events.value = SettingsEvent.Message("The export could not be created.")
                }
        }
    }

    /** A printable statement for the current month, created locally. */
    fun exportPdf() {
        viewModelScope.launch {
            val now = today.today()
            _events.value = when (val result = pdfTransactionExporter.export(now.withDayOfMonth(1), now)) {
                is ExportResult.Success -> SettingsEvent.ShareFile(result.file, "application/pdf")
                is ExportResult.Empty -> SettingsEvent.Message("Nothing was recorded this month.")
                is ExportResult.Failure -> SettingsEvent.Message(result.message)
            }
        }
    }

    /**
     * Imports what it can and says how much: rows that cannot be read are skipped and
     * counted rather than abandoning the whole file, so the message is the only place the
     * user learns that some of their rows did not come in.
     */
    fun importCsv(uri: Uri) {
        viewModelScope.launch {
            val result: CsvImportResult = csvExpenseImporter.import(uri)
            _events.value = SettingsEvent.Message(result.message())
        }
    }

    // ---- Excel export ------------------------------------------------------------

    private val _excelRange = MutableStateFlow(ExcelExportRange())
    val excelRange: StateFlow<ExcelExportRange> = _excelRange.asStateFlow()

    /** Opens the range picker on the month so far, which is what people usually want. */
    fun startExcelExport() {
        val now = today.today()
        _excelRange.value = ExcelExportRange(
            isOpen = true,
            from = now.withDayOfMonth(1),
            to = now
        )
    }

    fun dismissExcelExport() {
        _excelRange.value = ExcelExportRange()
    }

    fun updateExcelFrom(value: LocalDate) = _excelRange.update { it.copy(from = value) }

    fun updateExcelTo(value: LocalDate) = _excelRange.update { it.copy(to = value) }

    /** Jumps the range to a whole period, so the common cases take one tap. */
    fun useExcelPreset(preset: ExcelRangePreset) {
        val now = today.today()
        _excelRange.update {
            when (preset) {
                ExcelRangePreset.THIS_MONTH -> it.copy(from = now.withDayOfMonth(1), to = now)
                ExcelRangePreset.LAST_MONTH -> {
                    val previous = now.minusMonths(1)
                    it.copy(
                        from = previous.withDayOfMonth(1),
                        to = previous.withDayOfMonth(previous.lengthOfMonth())
                    )
                }
                ExcelRangePreset.THIS_YEAR -> it.copy(from = now.withDayOfYear(1), to = now)
                ExcelRangePreset.EVERYTHING ->
                    // Wide enough to hold any record the user could have entered, without
                    // needing a query for the earliest date.
                    it.copy(from = LocalDate.of(2000, 1, 1), to = now.plusYears(5))
            }
        }
    }

    fun exportExcel() {
        val range = _excelRange.value
        _excelRange.value = ExcelExportRange()
        viewModelScope.launch {
            _events.value = when (val result = transactionExporter.export(range.from, range.to)) {
                is ExportResult.Success -> SettingsEvent.ShareFile(
                    result.file,
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                )
                is ExportResult.Empty ->
                    SettingsEvent.Message("Nothing was recorded between those dates.")
                is ExportResult.Failure -> SettingsEvent.Message(result.message)
            }
        }
    }

    private val _restorePreview = MutableStateFlow<PendingRestore?>(null)
    val restorePreview: StateFlow<PendingRestore?> = _restorePreview.asStateFlow()

    /**
     * Reads the file first and shows what is in it.
     *
     * Restoring replaces everything and cannot be undone, so the user sees what they are
     * swapping in while their current records are still there to compare against.
     */
    fun previewRestore(uri: Uri) {
        viewModelScope.launch {
            when (val preview = backupManager.previewJson(uri)) {
                is BackupPreview.Readable -> _restorePreview.value = PendingRestore(uri, preview)
                is BackupPreview.Unreadable ->
                    _events.value = SettingsEvent.Message(preview.message)
            }
        }
    }

    fun dismissRestorePreview() {
        _restorePreview.value = null
    }

    fun confirmRestore() {
        val pending = _restorePreview.value ?: return
        _restorePreview.value = null
        viewModelScope.launch {
            _events.value = when (val result = backupManager.importJson(pending.uri)) {
                is RestoreResult.Success -> {
                    // A backup written by an older version can hold payments that never
                    // came off the balance. The same repair that ran on upgrade runs on
                    // what was just restored; it only writes what is missing.
                    runCatching { ledgerRepair.restoreMissingPaymentExpenses() }
                    SettingsEvent.Message("Your backup has been restored.")
                }
                is RestoreResult.Failure -> SettingsEvent.Message(result.message)
            }
        }
    }

    // ---- Automatic backup -------------------------------------------------------

    /**
     * Remembers the folder the user picked and starts the weekly job.
     *
     * Taking the persistable grant is what lets a background job write there days later
     * without the app ever holding a storage permission.
     *
     * A failure recorded against the previous folder is forgotten: it was about a folder
     * that is no longer the one in use, and the new one has not been tried yet.
     */
    fun setBackupFolder(uri: Uri) {
        viewModelScope.launch {
            autoBackupManager.persistFolderAccess(uri)
            settingsStore.setBackupFolder(uri.toString())
            settingsStore.clearAutoBackupFailure()
            settingsStore.setAutoBackupEnabled(true)
            autoBackupScheduler.schedule()
            _events.value = SettingsEvent.Message("Automatic backup is on.")
        }
    }

    fun setAutoBackupEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setAutoBackupEnabled(enabled)
            if (enabled) autoBackupScheduler.schedule() else autoBackupScheduler.cancel()
        }
    }

    /** Runs a backup immediately, so the user can confirm the folder actually works. */
    fun backupNow() {
        viewModelScope.launch {
            val result = autoBackupManager.runBackup(today.today())
            _events.value = SettingsEvent.Message(result.message())
        }
    }

    fun shareableUri(file: File): Uri = backupManager.shareableUri(file)

    // ---- Deleting history ---------------------------------------------------------

    /** Counts what lies in [range], so the user sees what will go before it goes. */
    fun previewHistory(range: HistoryRange) {
        viewModelScope.launch {
            _historyPreview.value = HistoryPreview(range, historyEraser.preview(range))
        }
    }

    fun dismissHistoryPreview() {
        if (!_isErasingHistory.value) _historyPreview.value = null
    }

    /**
     * Deletes the previewed span. Held behind a flag so a second tap cannot start a second
     * pass over records the first is still deleting.
     */
    fun eraseHistory() {
        val preview = _historyPreview.value ?: return
        if (_isErasingHistory.value) return
        _isErasingHistory.value = true
        viewModelScope.launch {
            try {
                val result = runCatching { historyEraser.erase(preview.range) }
                _events.value = SettingsEvent.Message(
                    result.fold(
                        onSuccess = { counts ->
                            if (counts.isEmpty) "Nothing was recorded in those dates."
                            else "Deleted ${counts.total} records from " +
                                "${DateUtil.formatDate(preview.range.from)} to " +
                                "${DateUtil.formatDate(preview.range.to)}."
                        },
                        // One transaction: when it fails, nothing was deleted.
                        onFailure = { "Nothing was deleted. The records could not be removed." }
                    )
                )
            } finally {
                _isErasingHistory.value = false
                _historyPreview.value = null
            }
        }
    }

    // ---- Starting again ---------------------------------------------------------

    /**
     * Wipes the records, and for a complete reset the settings too.
     *
     * The flag is held across the call so the dialog can disable its own buttons: a second
     * tap part-way through would start a second wipe against a database the first is still
     * clearing.
     *
     * The message says what actually happened. Every failure used to be reported as
     * "nothing was deleted", which is only true when the wipe itself fails. The wipe commits
     * as one transaction before anything else runs, so a later step that throws, putting
     * the starting categories back or clearing the settings, comes too late to bring a
     * record back, and telling someone their data is safe when it is gone is the worst
     * thing this screen could say.
     */
    fun performReset(mode: ResetMode) {
        viewModelScope.launch {
            _isResetting.value = true
            try {
                val outcome = if (mode == ResetMode.RECORDS) {
                    resetRepository.resetRecords()
                } else {
                    resetRepository.factoryReset()
                }
                if (mode == ResetMode.EVERYTHING && outcome != ResetOutcome.NothingDeleted) {
                    realignScheduledWork()
                }
                _events.value = SettingsEvent.Message(resetMessage(mode, outcome))
            } finally {
                _isResetting.value = false
            }
        }
    }

    /**
     * Brings the scheduled work into line with the settings a factory reset leaves.
     *
     * App launch and boot keep whatever schedule they find, so nothing else would move the
     * reminders off the hour chosen before the reset, and the weekly backup would go on
     * waking up for a folder the app no longer knows about. The settings are read back
     * rather than assumed to be the defaults, so a reset that could not clear them leaves
     * the schedule matching what is really stored.
     */
    private suspend fun realignScheduledWork() {
        runCatching {
            val settings = settingsStore.settings.first()
            if (settings.remindersEnabled) {
                reminderScheduler.scheduleDailyCheck(settings.reminderHour)
            } else {
                reminderScheduler.cancel()
            }
            if (!settings.canAutoBackup) autoBackupScheduler.cancel()
        }
    }

    private fun resetMessage(mode: ResetMode, outcome: ResetOutcome): String = when (outcome) {
        ResetOutcome.Done ->
            if (mode == ResetMode.RECORDS) "Your records have been cleared." else "The app has been reset."
        ResetOutcome.NothingDeleted -> "Nothing was deleted — the reset failed."
        is ResetOutcome.Unfinished ->
            "Your records were deleted, but " +
                outcome.steps.joinToString(" and ") { step ->
                    when (step) {
                        ResetStep.EXPORT_FILES -> "files left by earlier exports could not be removed"
                        ResetStep.SETTINGS -> "your settings could not be cleared"
                        ResetStep.STARTING_DATA ->
                            "the starting categories and accounts could not be put back"
                    }
                } +
                ". Run the reset again to finish it."
    }
}

data class SettingsState(
    val settings: AppSettings = AppSettings(),
    val profile: UserProfile = UserProfile(),
    val currentBalance: Money = Money.ZERO,
    /** Readable name of the chosen backup folder, or null when none is set. */
    val backupFolderName: String? = null,
    val backupHealth: BackupHealth? = null,
    /** The day the presets for deleting history count back from; null until loaded. */
    val today: LocalDate? = null,
    val isLoading: Boolean = true
)

/** A span chosen for deleting, with what it holds. */
data class HistoryPreview(
    val range: HistoryRange,
    val counts: HistoryCounts
)

/** A backup the user has chosen, read but not yet applied. */
data class PendingRestore(
    val uri: Uri,
    val preview: BackupPreview.Readable
)

sealed interface SettingsEvent {
    data class Message(val text: String) : SettingsEvent
    data class ShareFile(val file: File, val mimeType: String) : SettingsEvent
}

/** Managing the category list. */
@HiltViewModel
class CategoriesViewModel @Inject constructor(
    private val categoryRepository: CategoryRepository
) : ViewModel() {

    val state: StateFlow<CategoriesState> = categoryRepository.everything
        .map { categories ->
            CategoriesState(
                expense = categories.filter { it.type == CategoryType.EXPENSE },
                income = categories.filter { it.type == CategoryType.INCOME },
                isLoading = false
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = CategoriesState()
        )

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun clearMessage() {
        _message.value = null
    }

    fun add(name: String, type: CategoryType, isEssential: Boolean) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = categoryRepository.add(
                name = name,
                type = type,
                colorHex = pickColour(name),
                iconKey = "other",
                isEssential = isEssential
            )
            if (id <= 0L) _message.value = "A category with that name already exists."
        }
    }

    fun toggleEssential(category: Category) {
        viewModelScope.launch {
            categoryRepository.update(category.copy(isEssential = !category.isEssential))
        }
    }

    fun remove(category: Category) {
        viewModelScope.launch {
            when (val result = categoryRepository.removeOrArchive(category)) {
                is CategoryRemoval.Deleted ->
                    _message.value = "${category.name} was removed."
                is CategoryRemoval.Archived ->
                    _message.value = "${category.name} is used by ${result.expenseCount} " +
                        "expenses, so it was hidden instead of deleted."
            }
        }
    }

    fun restore(category: Category) {
        viewModelScope.launch {
            categoryRepository.update(category.copy(isArchived = false))
        }
    }

    /** A stable colour per name, so the same category always looks the same. */
    private fun pickColour(name: String): String {
        val palette = listOf(
            "#FFE8833A", "#FF3F9E5A", "#FF3B7DD8", "#FFD9534F", "#FFB05FD6",
            "#FF2E7D6B", "#FF4C8DAE", "#FF5C6BC0", "#FFE05252", "#FFEC6FA1",
            "#FF8D6E63", "#FF7A5AF8", "#FF1E88A8", "#FF2FA36B", "#FFD1913C"
        )
        val index = (name.lowercase().hashCode().toLong() and 0xFFFFFFFFL) % palette.size
        return palette[index.toInt()]
    }
}

data class CategoriesState(
    val expense: List<Category> = emptyList(),
    val income: List<Category> = emptyList(),
    val isLoading: Boolean = true
)

/** The date range for an Excel export, and whether the picker is showing. */
data class ExcelExportRange(
    val isOpen: Boolean = false,
    val from: LocalDate = LocalDate.now(),
    val to: LocalDate = LocalDate.now()
) {
    val isValid: Boolean get() = !to.isBefore(from)
}

enum class ExcelRangePreset(val label: String) {
    THIS_MONTH("This month"),
    LAST_MONTH("Last month"),
    THIS_YEAR("This year"),
    EVERYTHING("Everything")
}
