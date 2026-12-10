package com.ivy.transaction

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.ivy.base.Toaster
import com.ivy.base.legacy.SharedPrefs
import com.ivy.base.legacy.Transaction
import com.ivy.base.legacy.refreshWidget
import com.ivy.base.model.TransactionType
import com.ivy.base.time.TimeConverter
import com.ivy.base.time.TimeProvider
import com.ivy.data.attachment.AttachmentStorage
import com.ivy.data.attachment.AttachmentType
import com.ivy.data.db.dao.read.LoanDao
import com.ivy.data.db.dao.read.SettingsDao
import com.ivy.data.model.Category
import com.ivy.data.model.CategoryId
import com.ivy.data.model.Tag
import com.ivy.data.model.TagId
import com.ivy.data.model.TransactionId
import com.ivy.data.model.primitive.AssociationId
import com.ivy.data.model.primitive.NotBlankTrimmedString
import com.ivy.data.repository.CategoryRepository
import com.ivy.data.repository.TagRepository
import com.ivy.data.repository.TransactionRepository
import com.ivy.data.repository.mapper.TagMapper
import com.ivy.data.repository.mapper.TransactionMapper
import com.ivy.domain.features.Features
import com.ivy.legacy.data.EditTransactionDisplayLoan
import com.ivy.legacy.data.model.TimePeriod
import com.ivy.legacy.data.model.toUTCCloseTimeRange
import com.ivy.legacy.datamodel.Account
import com.ivy.legacy.datamodel.temp.toDomain
import com.ivy.legacy.datamodel.temp.toLegacyDomain
import com.ivy.legacy.domain.deprecated.logic.AccountCreator
import com.ivy.legacy.sms.ParsedSmsTransaction
import com.ivy.legacy.sms.SmsReviewQueue
import com.ivy.legacy.utils.computationThread
import com.ivy.legacy.utils.ioThread
import com.ivy.legacy.utils.ivyMinTime
import com.ivy.legacy.utils.toLowerCaseLocal
import com.ivy.legacy.utils.uiThread
import com.ivy.navigation.EditTransactionScreen
import com.ivy.navigation.MainScreen
import com.ivy.navigation.Navigation
import com.ivy.ui.ComposeViewModel
import com.ivy.ui.R
import com.ivy.ui.time.impl.DateTimePicker
import com.ivy.wallet.domain.action.account.AccountByIdAct
import com.ivy.wallet.domain.action.account.AccountsAct
import com.ivy.wallet.domain.action.global.StartDayOfMonthAct
import com.ivy.wallet.domain.action.transaction.TrnByIdAct
import com.ivy.wallet.domain.data.CustomExchangeRateState
import com.ivy.wallet.domain.deprecated.logic.CategoryCreator
import com.ivy.wallet.domain.deprecated.logic.PlannedPaymentsLogic
import com.ivy.wallet.domain.deprecated.logic.SmartTitleSuggestionsLogic
import com.ivy.wallet.domain.deprecated.logic.currency.ExchangeRatesLogic
import com.ivy.wallet.domain.deprecated.logic.loantrasactions.LoanTransactionsLogic
import com.ivy.wallet.domain.deprecated.logic.model.CreateAccountData
import com.ivy.wallet.domain.deprecated.logic.model.CreateCategoryData
import com.ivy.widget.balance.WalletBalanceWidgetReceiver
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.ivy.data.model.Location

@Suppress("LargeClass")
@Stable
@SuppressLint("StaticFieldLeak")
@HiltViewModel
class EditTransactionViewModel @Inject constructor(
    @ApplicationContext
    private val context: Context,
    private val toaster: Toaster,
    private val loanDao: LoanDao,
    private val settingsDao: SettingsDao,
    private val nav: Navigation,
    private val sharedPrefs: SharedPrefs,
    private val exchangeRatesLogic: ExchangeRatesLogic,
    private val categoryCreator: CategoryCreator,
    private val accountCreator: AccountCreator,
    private val plannedPaymentsLogic: PlannedPaymentsLogic,
    private val smartTitleSuggestionsLogic: SmartTitleSuggestionsLogic,
    private val loanTransactionsLogic: LoanTransactionsLogic,
    private val accountsAct: AccountsAct,
    private val categoryRepository: CategoryRepository,
    private val trnByIdAct: TrnByIdAct,
    private val accountByIdAct: AccountByIdAct,
    private val transactionRepo: TransactionRepository,
    private val transactionMapper: TransactionMapper,
    private val tagRepository: TagRepository,
    private val tagMapper: TagMapper,
    private val features: Features,
    private val timeConverter: TimeConverter,
    private val timeProvider: TimeProvider,
    private val dateTimePicker: DateTimePicker,
    private val smsReviewQueue: SmsReviewQueue,
    private val startDayOfMonthAct: StartDayOfMonthAct,
) : ComposeViewModel<EditTransactionViewState, EditTransactionViewEvent>() {

    private var transactionType by mutableStateOf(TransactionType.EXPENSE)
    private var initialTitle by mutableStateOf<String?>(null)
    private var titleSuggestions by mutableStateOf(persistentSetOf<String>())
    private var currency by mutableStateOf("")
    private var description by mutableStateOf<String?>(null)
    private var dateTime by mutableStateOf<Instant?>(null)
    private var dueDate by mutableStateOf<Instant?>(null)
    private var accounts by mutableStateOf<ImmutableList<Account>>(persistentListOf())
    private var categories by mutableStateOf<ImmutableList<Category>>(persistentListOf())
    private var tags by mutableStateOf<ImmutableList<Tag>>(persistentListOf())
    private var transactionAssociatedTags by mutableStateOf<ImmutableList<TagId>>(persistentListOf())
    private var account by mutableStateOf<Account?>(null)
    private var toAccount by mutableStateOf<Account?>(null)
    private var category by mutableStateOf<Category?>(null)
    private var amount by mutableDoubleStateOf(0.0)
    private var hasChanges by mutableStateOf(false)
    private var displayLoanHelper by mutableStateOf(EditTransactionDisplayLoan())

    private var paidHistory: Instant? = null

    // This is used to when the transaction is associated with a loan/loan record,
    // used to indicate the background updating of loan/loanRecord data
    private var backgroundProcessingStarted by mutableStateOf(false)

    private var customExchangeRateState by mutableStateOf(CustomExchangeRateState())
    private var attachmentUrl by mutableStateOf<String?>(null)
    private var location by mutableStateOf<Location?>(null)

    // Set when an income becomes a transfer: what its account received. The destination keeps
    // receiving it whichever accounts or exchange rate are picked, until an amount is entered
    // for the source.
    private var receivedAmount: Double? = null

    // Merging a pending planned payment into this transaction, so it isn't recorded twice.
    // Picking one fills in the merged fields; it's merged and stops being pending only when
    // Save (or Add) is tapped. Until then, edit mode doesn't auto-save and tags stay in memory.
    private var plannedMergeAvailable by mutableStateOf(false)
    private var pendingPlannedPayments by mutableStateOf<ImmutableList<PendingPlannedPayment>>(
        persistentListOf()
    )
    private var pendingPlannedTransactions: Map<UUID, Transaction> = emptyMap()
    private var plannedMerge by mutableStateOf<PlannedMerge?>(null)

    // The camera always writes to the same temp file, so its URI is fixed. Keeping it out of
    // state means it's ready on the first "Take photo" tap and after process death.
    // It lives in filesDir, not cacheDir: when storage is low, Android purges app caches every
    // minute, which can delete the folder while the camera is open and make its write fail.
    private val cameraTempFile: File
        get() = File(context.filesDir, "camera_temp/temp_image.jpg")
    val cameraTempUri: Uri by lazy {
        androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            cameraTempFile
        )
    }

    private var loadedTransaction: Transaction? = null
    private var editMode = false

    // Used for optimising in updating all loan/loanRecords
    private var accountsChanged = false

    private var title: String? = null

    // What the SMS last loaded into this new transaction filled in
    private var smsTitle: String? = null
    private var smsDescription: String? = null
    private lateinit var baseUserCurrency: String
    private var tagSearchJob: Job? = null
    private val tagSearchDebounceTimeInMills: Long = 500

    fun start(screen: EditTransactionScreen) {
        viewModelScope.launch {
            editMode = screen.initialTransactionId != null

            baseUserCurrency = baseCurrency()

            val tagList = async { getAllTags() }

            val getAccounts = accountsAct(Unit)
            if (getAccounts.isEmpty()) {
                closeScreen()
                return@launch
            }
            accounts = getAccounts

            categories = sortCategories()

            reset()

            loadedTransaction = screen.initialTransactionId?.let {
                trnByIdAct(it)
            } ?: Transaction(
                accountId = screen.accountId ?: defaultAccountId(
                    screen = screen,
                    accounts = getAccounts
                ),
                categoryId = screen.categoryId,
                type = screen.type,
                amount = screen.amount?.toBigDecimal() ?: BigDecimal.ZERO,
                toAmount = BigDecimal.ZERO,
                title = screen.title,
                description = screen.description,
                dateTime = screen.dateTime?.let { Instant.ofEpochMilli(it) } ?: timeProvider.utcNow()
            )

            tags = tagList.await()
            transactionAssociatedTags = if (editMode) {
                tagRepository.findByAssociatedId(AssociationId(loadedTransaction().id)).map(Tag::id)
                    .toImmutableList()
            } else {
                screen.tagIds.map { TagId(it) }.toImmutableList()
            }
            display(loadedTransaction!!)

            loadPendingPlannedPayments(loadedTransaction!!)
        }
    }

    @SuppressLint("MissingPermission")
    fun captureLocation() {
        val hasCoarse = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        val hasFine = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        if (!hasCoarse && !hasFine) {
            return
        }

        val fusedLocationClient = LocationServices.getFusedLocationProviderClient(context)
        fusedLocationClient.getCurrentLocation(
            Priority.PRIORITY_HIGH_ACCURACY,
            CancellationTokenSource().token
        ).addOnSuccessListener { loc ->
            if (loc != null) {
                location = Location(lat = loc.latitude, lng = loc.longitude)
                saveIfEditMode()
            } else {
                viewModelScope.launch {
                    toaster.show(R.string.msg_turn_on_location)
                }
            }
        }.addOnFailureListener { e ->
            e.printStackTrace()
            viewModelScope.launch {
                toaster.show(R.string.msg_turn_on_location)
            }
        }
    }

    @Composable
    override fun uiState(): EditTransactionViewState {
        return EditTransactionViewState(
            transactionType = getTransactionType(),
            initialTitle = getInitialTitle(),
            titleSuggestions = getTitleSuggestions(),
            currency = getCurrency(),
            description = getDescription(),
            dateTime = getDateTime(),
            dueDate = getDueDate(),
            accounts = getAccounts(),
            categories = getCategories(),
            account = getAccount(),
            toAccount = getToAccount(),
            category = getCategory(),
            amount = getAmount(),
            hasChanges = getHasChanges(),
            displayLoanHelper = getDisplayLoanHelper(),
            backgroundProcessingStarted = getBackgroundProcessingStarted(),
            customExchangeRateState = getCustomExchangeRateState(),
            tags = getTags(),
            transactionAssociatedTags = getTransactionAssociatedTags(),
            attachmentUrl = attachmentUrl,
            location = location,
            // Planned payments are incomes or expenses, so a transfer can't take one
            showPlannedPaymentMerge = plannedMergeAvailable &&
                    transactionType != TransactionType.TRANSFER,
            pendingPlannedPayments = getPendingPlannedPayments(),
            selectedPlannedPaymentId = plannedMerge?.planned?.id?.let(::TransactionId),
        )
    }

    @Composable
    private fun getPendingPlannedPayments(): ImmutableList<PendingPlannedPayment> {
        return pendingPlannedPayments.filter { it.type == transactionType }.toImmutableList()
    }

    @Composable
    private fun getTransactionType(): TransactionType {
        return transactionType
    }

    @Composable
    private fun getInitialTitle(): String? {
        return initialTitle
    }

    @Composable
    private fun getTitleSuggestions(): ImmutableSet<String> {
        return if (features.showTitleSuggestions.asEnabledState()) {
            titleSuggestions
        } else {
            persistentSetOf()
        }
    }

    @Composable
    private fun getCurrency(): String {
        return currency
    }

    @Composable
    private fun getDescription(): String? {
        return description
    }

    @Composable
    private fun getDateTime(): Instant? {
        return dateTime
    }

    @Composable
    private fun getDueDate(): Instant? {
        return dueDate
    }

    @Composable
    private fun getAccounts(): ImmutableList<Account> {
        return accounts
    }

    @Composable
    private fun getCategories(): ImmutableList<Category> {
        return categories
    }

    @Composable
    private fun getAccount(): Account? {
        return account
    }

    @Composable
    private fun getToAccount(): Account? {
        return toAccount
    }

    @Composable
    private fun getCategory(): Category? {
        return category
    }

    @Composable
    private fun getAmount(): Double {
        return amount
    }

    @Composable
    private fun getHasChanges(): Boolean {
        return hasChanges
    }

    @Composable
    private fun getDisplayLoanHelper(): EditTransactionDisplayLoan {
        return displayLoanHelper
    }

    @Composable
    private fun getBackgroundProcessingStarted(): Boolean {
        return backgroundProcessingStarted
    }

    @Composable
    private fun getCustomExchangeRateState(): CustomExchangeRateState {
        return customExchangeRateState
    }

    @Composable
    private fun getTags(): ImmutableList<Tag> {
        return tags
    }

    @Composable
    private fun getTransactionAssociatedTags(): ImmutableList<TagId> {
        return transactionAssociatedTags
    }

    @Suppress("CyclomaticComplexMethod")
    override fun onEvent(event: EditTransactionViewEvent) {
        when (event) {
            is EditTransactionViewEvent.CreateAccount -> createAccount(event.data)
            is EditTransactionViewEvent.CreateCategory -> createCategory(event.data)
            EditTransactionViewEvent.Delete -> delete()
            EditTransactionViewEvent.Duplicate -> duplicate()
            is EditTransactionViewEvent.EditCategory -> editCategory(event.updatedCategory)
            is EditTransactionViewEvent.OnAccountChanged -> onAccountChanged(event.newAccount)
            is EditTransactionViewEvent.OnAmountChanged -> onAmountChanged(event.newAmount)
            is EditTransactionViewEvent.OnCategoryChanged -> onCategoryChanged(event.newCategory)
            is EditTransactionViewEvent.OnDescriptionChanged ->
                onDescriptionChanged(event.newDescription)

            is EditTransactionViewEvent.OnDueDateChanged -> onDueDateChanged(event.newDueDate)
            EditTransactionViewEvent.OnPayPlannedPayment -> onPayPlannedPayment()
            is EditTransactionViewEvent.OnChangeDate -> handleChangeDate()
            is EditTransactionViewEvent.OnChangeTime -> handleChangeTime()
            is EditTransactionViewEvent.OnSetTransactionType ->
                onSetTransactionType(event.newTransactionType)

            is EditTransactionViewEvent.OnTitleChanged -> onTitleChanged(event.newTitle)
            is EditTransactionViewEvent.OnToAccountChanged -> onToAccountChanged(event.newAccount)
            // Only the Save button reviews an SMS transaction and merges a planned payment,
            // not edit mode's auto-saves
            is EditTransactionViewEvent.Save -> save(event.closeScreen, manualSave = true)
            is EditTransactionViewEvent.SetHasChanges -> setHasChanges(event.hasChangesValue)
            is EditTransactionViewEvent.UpdateExchangeRate -> updateExchangeRate(event.exRate)
            is EditTransactionViewEvent.TagEvent -> handleTagEvent(event)
            is EditTransactionViewEvent.OnAttachImage -> onAttachImage(event.uri)
            is EditTransactionViewEvent.OnAttachAudio -> onAttachAudio(event.uri)
            EditTransactionViewEvent.OnRecorderUnavailable -> onRecorderUnavailable()
            EditTransactionViewEvent.OnRequestCaptureImage -> onRequestCaptureImage()
            is EditTransactionViewEvent.OnImageCaptured -> onImageCaptured(event.success)
            EditTransactionViewEvent.OnCameraUnavailable -> onCameraUnavailable()
            EditTransactionViewEvent.OnViewAttachment -> onViewAttachment()
            EditTransactionViewEvent.OnRemoveAttachment -> onRemoveAttachment()
            EditTransactionViewEvent.OnRemoveLocation -> onRemoveLocation()
            EditTransactionViewEvent.OnCaptureLocation -> captureLocation()
            is EditTransactionViewEvent.OnViewLocation -> onViewLocation(event.location)
            is EditTransactionViewEvent.OnPlannedPaymentSelected ->
                onPlannedPaymentSelected(event.plannedTransactionId)
            is EditTransactionViewEvent.OnLoadFromSms -> onLoadFromSms(event.account, event.transaction)
        }
    }

    /**
     * Fills the new transaction with what an account's SMS settings read from an SMS, as the SMS
     * receiver would save it. The category, attachment and location stay, and so does a title
     * the user typed: the SMS only gives a generated one.
     */
    private fun onLoadFromSms(smsAccount: Account, sms: ParsedSmsTransaction) {
        if (editMode) return
        viewModelScope.launch {
            // Fill in the SMS as if no planned payment was picked, then merge it again, so the
            // planned payment's title, category and tags still win over the SMS.
            val pickedPlanned = plannedMerge?.planned
            selectPlannedPayment(null)

            // What an SMS loaded before filled in isn't the user's to keep.
            val newTitle = title?.takeIf { it.isNotBlank() && it != smsTitle } ?: sms.title
            val newDescription = sms.description ?: description?.takeIf { it != smsDescription }
            smsTitle = sms.title
            smsDescription = sms.description
            val newDateTime = Instant.ofEpochMilli(sms.dateTimeMillis)
            loadedTransaction = loadedTransaction().copy(
                type = sms.type,
                accountId = smsAccount.id,
                toAccountId = null,
                amount = sms.amount.toBigDecimal(),
                title = newTitle,
                description = newDescription,
                dateTime = newDateTime,
            )
            transactionType = sms.type
            account = smsAccount
            toAccount = null
            receivedAmount = null
            amount = sms.amount
            customExchangeRateState = CustomExchangeRateState()
            title = newTitle
            initialTitle = newTitle
            description = newDescription
            dateTime = newDateTime
            updateCurrency(account = smsAccount)

            // Same tag the SMS receiver gives the transactions it saves
            smsAccount.autoTagId?.let(::TagId)?.takeIf { it !in transactionAssociatedTags }?.let {
                transactionAssociatedTags = (transactionAssociatedTags + it).toImmutableList()
            }

            updateTitleSuggestions(newTitle)

            sms.fee?.let { fee ->
                val feeText = fee.toBigDecimal().toPlainString()
                toaster.show("The SMS also has a fee of $feeText. Add it as its own expense.")
            }

            // Only planned payments of the transaction's type are listed
            pickedPlanned?.takeIf { it.type == sms.type }?.let {
                selectPlannedPayment(TransactionId(it.id))
            }
        }
    }

    private fun onViewLocation(location: Location) {
        val gmmIntentUri = Uri.parse("geo:0,0?q=${location.lat},${location.lng}(${location.name ?: ""})")
        val mapIntent = Intent(Intent.ACTION_VIEW, gmmIntentUri)
        mapIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(mapIntent)
        } catch (e: Exception) {
            viewModelScope.launch {
                toaster.show(R.string.error)
            }
        }
    }

    private fun onRemoveLocation() {
        location = null
        saveIfEditMode()
    }

    private fun handleTagEvent(event: EditTransactionViewEvent.TagEvent) {
        when (event) {
            is EditTransactionViewEvent.TagEvent.SaveTag -> onTagSaved(event.name)
            is EditTransactionViewEvent.TagEvent.OnTagSelect -> associateTagToTransaction(event.selectedTag)
            is EditTransactionViewEvent.TagEvent.OnTagDeSelect -> removeTagAssociation(event.selectedTag)
            is EditTransactionViewEvent.TagEvent.OnTagSearch -> searchTag(event.query)
            is EditTransactionViewEvent.TagEvent.OnTagDelete -> deleteTag(event.selectedTag)
            is EditTransactionViewEvent.TagEvent.OnTagEdit -> updateTagInformation(event.newTag)
        }
    }

    private suspend fun defaultAccountId(
        screen: EditTransactionScreen,
        accounts: List<Account>,
    ): UUID {
        if (screen.accountId != null) {
            return screen.accountId!!
        }

        val lastSelectedId = sharedPrefs.getString(
            SharedPrefs.LAST_SELECTED_ACCOUNT_ID,
            null
        )?.let { UUID.fromString(it) }
        if (lastSelectedId != null && ioThread {
                accounts.find {
                    it.id == lastSelectedId
                }
            } != null
        ) {
            // use last selected account
            return lastSelectedId
        }

        return accounts.first().id
    }

    private suspend fun display(transaction: Transaction) {
        this.title = transaction.title

        transactionType = transaction.type
        initialTitle = transaction.title
        dateTime = transaction.dateTime
        description = transaction.description
        dueDate = transaction.dueDate
        paidHistory = transaction.paidFor
        val selectedAccount = accountByIdAct(transaction.accountId)!!
        account = selectedAccount
        toAccount = transaction.toAccountId?.let {
            accountByIdAct(it)
        }
        attachmentUrl = transaction.attachmentUrl
        location = if (transaction.locationLat != null && transaction.locationLng != null) {
            Location(
                lat = transaction.locationLat!!,
                lng = transaction.locationLng!!,
                name = transaction.locationName
            )
        } else {
            null
        }
        category = transaction.categoryId?.let {
            categoryRepository.findById(CategoryId(it))
        }
        amount = transaction.amount.toDouble()

        updateCurrency(account = selectedAccount)

        customExchangeRateState = if (transaction.toAccountId == null) {
            CustomExchangeRateState()
        } else {
            val exchangeRate = transaction.toAmount / transaction.amount
            val toAccountCurrency =
                accounts.find { acc -> acc.id == transaction.toAccountId }?.currency
            CustomExchangeRateState(
                showCard = toAccountCurrency != account?.currency,
                exchangeRate = exchangeRate.toDouble(),
                convertedAmount = transaction.toAmount.toDouble(),
                toCurrencyCode = toAccountCurrency,
                fromCurrencyCode = currency
            )
        }

        displayLoanHelper = getDisplayLoanHelper(trans = transaction)
    }

    private suspend fun getDisplayLoanHelper(trans: Transaction): EditTransactionDisplayLoan {
        if (trans.loanId == null) {
            return EditTransactionDisplayLoan()
        }

        val loan =
            ioThread { loanDao.findById(trans.loanId!!) } ?: return EditTransactionDisplayLoan()
        val isLoanRecord = trans.loanRecordId != null

        val loanWarningDescription = if (isLoanRecord) {
            context.getString(
                R.string.note_transaction_associated_with_loan_record_of_loan,
                loan.name
            )
        } else {
            context.getString(
                R.string.note_you_are_trying_to_change_the_account_associated_with_the_loan,
                loan.name
            )
        }

        val loanCaption =
            if (isLoanRecord) {
                context.getString(
                    R.string.this_transaction_is_associated_with_loan_record,
                    loan.name
                )
            } else {
                context.getString(
                    R.string.this_transaction_is_associated_with_loan,
                    loan.name
                )
            }

        return EditTransactionDisplayLoan(
            isLoan = true,
            isLoanRecord = isLoanRecord,
            loanCaption = loanCaption,
            loanWarningDescription = loanWarningDescription
        )
    }

    private fun onAmountChanged(newAmount: Double) {
        viewModelScope.launch {
            // Before a source is picked, the amount shown is the one received
            receivedAmount = newAmount.takeIf { receivedAmount != null && account == null }
            loadedTransaction = loadedTransaction().copy(
                amount = newAmount.toBigDecimal()
            )
            amount = newAmount
            updateCustomExchangeRateState(amt = newAmount)

            saveIfEditMode()
        }
    }

    private fun onTitleChanged(newTitle: String?) {
        loadedTransaction = loadedTransaction().copy(
            title = newTitle
        )
        this.title = newTitle

        saveIfEditMode()

        updateTitleSuggestions(newTitle)
    }

    private fun onDescriptionChanged(newDescription: String?) {
        loadedTransaction = loadedTransaction().copy(
            description = newDescription
        )
        description = newDescription

        saveIfEditMode()
    }

    private fun onAccountChanged(newAccount: Account) {
        viewModelScope.launch {
            loadedTransaction = loadedTransaction().copy(
                accountId = newAccount.id
            )
            account = newAccount

            val received = receivedAmount
            if (received != null) {
                keepReceivedAmount(received)
            } else {
                updateCustomExchangeRateState(fromAccount = newAccount)
            }

            viewModelScope.launch {
                updateCurrency(account = newAccount)
            }

            accountsChanged = true

            // update last selected account
            sharedPrefs.putString(SharedPrefs.LAST_SELECTED_ACCOUNT_ID, newAccount.id.toString())

            saveIfEditMode()

            updateTitleSuggestions()
        }
    }

    private suspend fun updateCurrency(account: Account) {
        currency = account.currency ?: baseCurrency()
    }

    private fun onToAccountChanged(newAccount: Account) {
        viewModelScope.launch {
            loadedTransaction = loadedTransaction().copy(
                toAccountId = newAccount.id
            )
            toAccount = newAccount
            // Until a source is picked, the amount is in the destination's currency
            if (account == null) updateCurrency(account = newAccount)
            val received = receivedAmount
            if (received != null) {
                keepReceivedAmount(received)
            } else {
                updateCustomExchangeRateState(toAccountValue = newAccount)
            }

            saveIfEditMode()
        }
    }

    private fun onDueDateChanged(newDueDate: LocalDateTime?) {
        val newDueDateUtc = with(timeConverter) { newDueDate?.toUTC() }
        loadedTransaction = loadedTransaction().copy(
            dueDate = newDueDateUtc
        )
        dueDate = newDueDateUtc

        saveIfEditMode()
    }

    private fun handleChangeDate() {
        dateTimePicker.pickDate(
            initialDate = loadedTransaction?.dateTime,
        ) { localDate ->
            val localTime = loadedTransaction().dateTime?.let {
                with(timeConverter) { it.toLocalTime() }
            } ?: timeProvider.localTimeNow()
            loadedTransaction = loadedTransaction().copy(
                date = localDate,
            )
            updateDateTime(localDate.atTime(localTime))
        }
    }

    private fun handleChangeTime() {
        dateTimePicker.pickTime(
            initialTime = loadedTransaction?.dateTime?.let {
                with(timeConverter) {
                    it.toLocalDateTime()
                }
            }?.toLocalTime()
        ) { localTime ->
            val localDate = loadedTransaction().dateTime?.let {
                with(timeConverter) { it.toLocalDate() }
            } ?: timeProvider.localDateNow()
            loadedTransaction = loadedTransaction().copy(
                time = localTime,
            )
            updateDateTime(localDate.atTime(localTime))
        }
    }

    private fun updateDateTime(newDateTime: LocalDateTime) {
        val newDateTimeUtc = with(timeConverter) { newDateTime.toUTC() }
        loadedTransaction = loadedTransaction().copy(
            dateTime = newDateTimeUtc,
        )
        dateTime = newDateTimeUtc

        saveIfEditMode()
    }

    private fun onSetTransactionType(newTransactionType: TransactionType) {
        if (newTransactionType == transactionType) return

        viewModelScope.launch {
            // The picked planned payment isn't listed for the new type anymore
            if (plannedMerge?.planned?.type != newTransactionType) {
                selectPlannedPayment(null)
            }

            val converted = convertTransactionType(
                from = transactionType,
                to = newTransactionType,
                account = account,
                toAccount = toAccount,
                amount = amount,
                // What the destination received, as saveInternal() stores it
                toAmount = customExchangeRateState.convertedAmount ?: amount,
            )
            loadedTransaction = loadedTransaction().copy(
                type = newTransactionType,
                accountId = converted.account?.id ?: loadedTransaction().accountId,
                toAccountId = converted.toAccount?.id,
                amount = converted.amount.toBigDecimal()
            )
            receivedAmount = converted.amount.takeIf {
                transactionType == TransactionType.INCOME &&
                        newTransactionType == TransactionType.TRANSFER
            }
            transactionType = newTransactionType
            account = converted.account
            toAccount = converted.toAccount
            amount = converted.amount
            // After a type change there's at most one account, so no exchange rate applies
            customExchangeRateState = CustomExchangeRateState()
            // Without a source, the amount stays in the currency of the account that received it
            (converted.account ?: converted.toAccount)?.let { updateCurrency(account = it) }

            saveIfEditMode()
            updateTitleSuggestions()
        }
    }

    private fun onPayPlannedPayment() {
        viewModelScope.launch {
            plannedPaymentsLogic.payOrGetLegacy(
                transaction = loadedTransaction(),
                syncTransaction = false
            ) { paidTransaction ->
                loadedTransaction = paidTransaction
                paidHistory = paidTransaction.paidFor
                dueDate = paidTransaction.dueDate
                dateTime = paidTransaction.dateTime

                saveIfEditMode(
                    closeScreen = true
                )
            }
        }
    }

    /**
     * Lists what's pending for the current month, as the home screen shows it: everything
     * overdue, and what's upcoming until the month ends.
     */
    private suspend fun loadPendingPlannedPayments(transaction: Transaction) {
        // A planned payment, a paid one or a loan's transaction can't take a planned payment
        plannedMergeAvailable = transaction.dueDate == null &&
                transaction.recurringRuleId == null &&
                transaction.loanId == null
        if (!plannedMergeAvailable) return

        val planned = ioThread {
            val startDayOfMonth = startDayOfMonthAct(Unit)
            val monthEnd = TimePeriod.currentMonth(startDayOfMonth)
                .toRange(startDayOfMonth, timeConverter, timeProvider)
                .toUTCCloseTimeRange()
                .to
            transactionRepo.findAllDueToBetween(startDate = ivyMinTime(), endDate = monthEnd)
                .filter { !it.settled && it.id.value != transaction.id }
                .map { with(transactionMapper) { it.toEntity().toLegacyDomain() } }
                .sortedBy { it.dueDate }
        }
        val today = timeProvider.localDateNow()

        pendingPlannedTransactions = planned.associateBy { it.id }
        pendingPlannedPayments = planned.map { trn ->
            val dueDate = trn.dueDate!!
            PendingPlannedPayment(
                id = TransactionId(trn.id),
                type = trn.type,
                title = trn.title?.takeIf { it.isNotBlank() }
                    ?: categories.find { it.id.value == trn.categoryId }?.name?.value,
                amount = trn.amount.toDouble(),
                currency = accounts.find { it.id == trn.accountId }?.currency ?: baseUserCurrency,
                dueDate = dueDate,
                overdue = with(timeConverter) { dueDate.toLocalDate() }.isBefore(today),
            )
        }.toImmutableList()
    }

    private suspend fun isStillPending(plannedTransactionId: UUID): Boolean =
        trnByIdAct(plannedTransactionId)?.let { it.dueDate != null && it.dateTime == null } == true

    private fun onPlannedPaymentSelected(plannedTransactionId: TransactionId?) {
        viewModelScope.launch {
            selectPlannedPayment(plannedTransactionId)
        }
    }

    /**
     * Fills in the transaction merged with the planned payment, after undoing the merge of the
     * one picked before. Picking none undoes it, and edit mode then saves what's on screen.
     */
    private suspend fun selectPlannedPayment(plannedTransactionId: TransactionId?) {
        val previous = plannedMerge
        if (previous?.planned?.id == plannedTransactionId?.value) return

        if (previous != null) {
            applyMergeableFields(
                PlannedPaymentMerge.revert(
                    current = mergeableFields(),
                    before = previous.before,
                    merged = previous.merged
                )
            )
            plannedMerge = null
        }

        val planned = plannedTransactionId?.let { pendingPlannedTransactions[it.value] }
        if (planned == null) {
            if (previous != null && editMode) {
                // Back to auto-saving, starting with what changed while the merge was picked
                ioThread { saveTagsOnScreen(AssociationId(loadedTransaction().id)) }
                saveIfEditMode()
            }
            return
        }

        val plannedTags = ioThread {
            tagRepository.findByAssociatedId(AssociationId(planned.id)).map(Tag::id)
        }
        val before = mergeableFields()
        val merged = PlannedPaymentMerge.merge(
            incoming = before,
            planned = MergeableFields(
                title = planned.title,
                description = planned.description,
                categoryId = planned.categoryId?.let(::CategoryId),
                tagIds = plannedTags,
                attachmentUrl = planned.attachmentUrl,
                location = planned.location(),
            )
        )
        plannedMerge = PlannedMerge(planned = planned, before = before, merged = merged)
        applyMergeableFields(merged)
    }

    private fun mergeableFields(): MergeableFields = MergeableFields(
        title = title,
        description = description,
        categoryId = category?.id,
        tagIds = transactionAssociatedTags,
        attachmentUrl = attachmentUrl,
        location = location,
    )

    private suspend fun applyMergeableFields(fields: MergeableFields) {
        val newCategory = fields.categoryId?.let { id ->
            categories.find { it.id == id } ?: categoryRepository.findById(id)
        }
        loadedTransaction = loadedTransaction().copy(
            title = fields.title,
            description = fields.description,
            categoryId = newCategory?.id?.value,
        )
        title = fields.title
        initialTitle = fields.title
        description = fields.description
        category = newCategory
        transactionAssociatedTags = fields.tagIds.toImmutableList()
        attachmentUrl = fields.attachmentUrl
        location = fields.location
        updateTitleSuggestions(fields.title)
    }

    /** Makes the transaction's saved tags match the ones on screen */
    private suspend fun saveTagsOnScreen(associatedId: AssociationId) {
        val saved = tagRepository.findByAssociatedId(associatedId).map(Tag::id).toSet()
        val onScreen = transactionAssociatedTags.toSet()
        (saved - onScreen).forEach { tagRepository.removeTagAssociation(associatedId, it) }
        (onScreen - saved).forEach { tagRepository.associateTagToEntity(associatedId, it) }
    }

    private fun Transaction.location(): Location? {
        val lat = locationLat
        val lng = locationLng
        return if (lat != null && lng != null) Location(lat, lng, locationName) else null
    }

    private fun delete() {
        viewModelScope.launch {
            ioThread {
                loadedTransaction?.let {
                    transactionRepo.deleteById(TransactionId(it.id))
                    smsReviewQueue.markReviewed(it.id)
                }
                closeScreen()
            }
        }
    }

    private fun duplicate() {
        viewModelScope.launch {
            ioThread {
                val id = UUID.randomUUID()
                 loadedTransaction()
                    .copy(
                        id = id,
                        dateTime = timeProvider.utcNow(),
                    )
                    .toDomain(transactionMapper)
                    ?.let {
                        transactionRepo.save(it)
                    }

                tagRepository.findByIds(transactionAssociatedTags).forEach {
                    associateTagToTransaction(it, id)
                }

                refreshWidget(WalletBalanceWidgetReceiver::class.java)
            }

            closeScreen()
        }
    }

    private fun createCategory(data: CreateCategoryData) {
        viewModelScope.launch {
            categoryCreator.createCategory(data) {
                categories = sortCategories()

                // Select the newly created category
                onCategoryChanged(it)
            }
        }
    }

    private fun onCategoryChanged(newCategory: Category?) {
        loadedTransaction = loadedTransaction().copy(
            categoryId = newCategory?.id?.value
        )
        category = newCategory

        saveIfEditMode()

        updateTitleSuggestions()
    }

    private fun updateTitleSuggestions(title: String? = loadedTransaction().title) {
        viewModelScope.launch {
            titleSuggestions = ioThread {
                smartTitleSuggestionsLogic.suggest(
                    title = title,
                    categoryId = category?.id?.value,
                    accountId = account?.id
                )
            }.toPersistentSet()
        }
    }

    private fun editCategory(updatedCategory: Category) {
        viewModelScope.launch {
            categoryCreator.editCategory(updatedCategory) {
                categories = sortCategories()
            }
        }
    }

    private fun createAccount(data: CreateAccountData) {
        viewModelScope.launch {
            accountCreator.createAccount(data) {
                accounts = accountsAct(Unit)
            }
        }
    }

    private fun save(closeScreen: Boolean = true, manualSave: Boolean = false) {
        if (!validTransaction()) {
            return
        }

        viewModelScope.launch {
            saveInternal(closeScreen = closeScreen, manualSave = manualSave)
        }
    }

    private suspend fun saveInternal(closeScreen: Boolean, manualSave: Boolean) {
        try {
            ioThread {
                val amount = amount.toBigDecimal()
                // Only Save merges the picked planned payment. If it was paid or deleted
                // meanwhile, the merged fields are still saved, but it isn't recorded as paid.
                val merge = plannedMerge?.takeIf { manualSave }
                val mergedPlanned = merge?.planned?.takeIf { isStillPending(it.id) }

                loadedTransaction = loadedTransaction().copy(
                    accountId = account?.id ?: error("no accountId"),
                    toAccountId = toAccount?.id,
                    toAmount = customExchangeRateState.convertedAmount?.toBigDecimal()
                        ?: amount,
                    title = title?.trim(),
                    description = description?.trim(),
                    amount = amount,
                    type = transactionType,
                    dueDate = dueDate,
                    // The merged planned payment's history moves to this transaction, so its
                    // rule counts it as paid and doesn't plan it again
                    paidFor = mergedPlanned?.dueDate ?: paidHistory,
                    recurringRuleId = mergedPlanned?.recurringRuleId
                        ?: loadedTransaction().recurringRuleId,
                    dateTime = when {
                        loadedTransaction().dateTime == null &&
                                dueDate == null -> {
                            timeProvider.utcNow()
                        }

                        else -> loadedTransaction().dateTime
                    },
                    categoryId = category?.id?.value,
                    attachmentUrl = attachmentUrl,
                    locationLat = location?.lat,
                    locationLng = location?.lng,
                    locationName = location?.name,
                    isSynced = false
                )

                if (loadedTransaction?.loanId != null) {
                    loanTransactionsLogic.updateAssociatedLoanData(
                        loadedTransaction!!.copy(),
                        onBackgroundProcessingStart = {
                            backgroundProcessingStarted = true
                        },
                        onBackgroundProcessingEnd = {
                            backgroundProcessingStarted = false
                        },
                        accountsChanged = accountsChanged
                    )

                    // Reset Counter
                    accountsChanged = false
                }

                loadedTransaction().toDomain(transactionMapper)?.let { transaction ->
                    transactionRepo.save(transaction)
                    if (manualSave) {
                        smsReviewQueue.markReviewed(transaction.id.value)
                    }

                    if (!editMode || merge != null) {
                        saveTagsOnScreen(AssociationId(transaction.id.value))
                    }

                    if (mergedPlanned != null) {
                        // Only now does it leave Upcoming or Overdue
                        plannedPaymentsLogic.removeMergedPlannedPayment(mergedPlanned.id)
                    }
                    if (merge != null) {
                        plannedMerge = null
                    }
                }

                refreshWidget(WalletBalanceWidgetReceiver::class.java)
            }

            if (closeScreen) {
                closeScreen()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @JvmName("setHasChangesMethod")
    private fun setHasChanges(hasChangesValue: Boolean) {
        hasChanges = hasChangesValue
    }

    private suspend fun transferToAmount(
        amount: Double
    ): Double? {
        if (transactionType != TransactionType.TRANSFER) return null
        val toCurrency = toAccount?.currency ?: baseCurrency()
        val fromCurrency = account?.currency ?: baseCurrency()

        return exchangeRatesLogic.convertAmount(
            baseCurrency = baseCurrency(),
            amount = amount,
            fromCurrency = fromCurrency,
            toCurrency = toCurrency
        )
    }

    private suspend fun baseCurrency(): String = ioThread { settingsDao.findFirst().currency }

    private fun closeScreen() {
        if (nav.backStackEmpty()) {
            nav.resetBackStack()
            nav.navigateTo(MainScreen)
        } else {
            nav.back()
        }
    }

    // Comment for push
    @Suppress("ReturnCount")
    private fun validTransaction(): Boolean {
        if (hasChosenSameSourceAndDestinationAccountToTransfer()) {
            viewModelScope.launch {
                toaster.show(R.string.msg_source_account_destination_account_same_for_transfer)
            }
            return false
        }
        if (hasNotChosenAccountToTransfer()) {
            viewModelScope.launch {
                toaster.show(R.string.msg_select_account_to_transfer)
            }
            return false
        }
        if (hasNotChosenAccountToTransferFrom()) {
            viewModelScope.launch {
                toaster.show(R.string.msg_select_source_account_for_transfer)
            }
            return false
        }

        if (amount == 0.0) {
            return false
        }

        return true
    }

    private fun hasNotChosenAccountToTransfer(): Boolean {
        return transactionType == TransactionType.TRANSFER && toAccount == null
    }

    private fun hasNotChosenAccountToTransferFrom(): Boolean {
        return transactionType == TransactionType.TRANSFER && account == null
    }

    private fun hasChosenSameSourceAndDestinationAccountToTransfer(): Boolean {
        return transactionType == TransactionType.TRANSFER && toAccount == account
    }

    private fun reset() {
        loadedTransaction = null

        initialTitle = null
        description = null
        dueDate = null
        category = null
        hasChanges = false
        receivedAmount = null
        plannedMergeAvailable = false
        pendingPlannedPayments = persistentListOf()
        pendingPlannedTransactions = emptyMap()
        plannedMerge = null
        smsTitle = null
        smsDescription = null
    }

    private fun loadedTransaction() = loadedTransaction ?: error("Loaded transaction is null")

    private fun updateExchangeRate(exRate: Double?) {
        viewModelScope.launch {
            val received = receivedAmount
            if (received != null) {
                keepReceivedAmount(received, exchangeRate = exRate)
                saveIfEditMode()
            } else {
                updateCustomExchangeRateState(exchangeRate = exRate, resetRate = exRate == null)
            }
        }
    }

    private suspend fun updateCustomExchangeRateState(
        toAccountValue: Account? = null,
        fromAccount: Account? = null,
        amt: Double? = null,
        exchangeRate: Double? = null,
        resetRate: Boolean = false
    ) {
        computationThread {
            val toAcc = toAccountValue ?: toAccount
            val fromAcc = fromAccount ?: account

            val toAccCurrencyCode = toAcc?.currency ?: baseUserCurrency
            val fromAccCurrencyCode = fromAcc?.currency ?: baseUserCurrency

            if (toAcc == null || fromAcc == null || (toAccCurrencyCode == fromAccCurrencyCode)) {
                customExchangeRateState = CustomExchangeRateState()
                return@computationThread
            }

            val exRate = exchangeRate
                ?: if (isCustomExchangeRateCurrencyCodeMatchingWithSourceAndDestinationAccountCurrencyCode(
                        toAccCurrencyCode = toAccCurrencyCode,
                        fromAccCurrencyCode = fromAccCurrencyCode
                    ) && !resetRate
                ) {
                    customExchangeRateState.exchangeRate
                } else {
                    exchangeRatesLogic.convertAmount(
                        baseCurrency = baseUserCurrency,
                        amount = 1.0,
                        fromCurrency = fromAccCurrencyCode,
                        toCurrency = toAccCurrencyCode
                    )
                }

            val amount = amt ?: amount

            val customTransferExchangeRateState = CustomExchangeRateState(
                showCard = true,
                toCurrencyCode = toAccCurrencyCode,
                fromCurrencyCode = fromAccCurrencyCode,
                exchangeRate = exRate,
                convertedAmount = exRate * amount
            )

            customExchangeRateState = customTransferExchangeRateState
            uiThread {
                saveIfEditMode()
            }
        }
    }

    /**
     * Sets a transfer's amount in its source's currency, so that the destination still
     * receives [receivedAmount] in its own. Uses [exchangeRate] if given, else the current one.
     */
    private suspend fun keepReceivedAmount(receivedAmount: Double, exchangeRate: Double? = null) {
        val fromCurrency = account?.currency ?: baseUserCurrency
        val toCurrency = toAccount?.currency ?: baseUserCurrency
        val rate = if (account == null || toAccount == null || fromCurrency == toCurrency) {
            null
        } else {
            exchangeRate?.takeIf { it > 0 } ?: exchangeRatesLogic.convertAmount(
                baseCurrency = baseUserCurrency,
                amount = 1.0,
                fromCurrency = fromCurrency,
                toCurrency = toCurrency
            )
        }

        amount = if (rate == null) receivedAmount else receivedAmount / rate
        loadedTransaction = loadedTransaction().copy(
            amount = amount.toBigDecimal()
        )
        customExchangeRateState = if (rate == null) {
            CustomExchangeRateState()
        } else {
            CustomExchangeRateState(
                showCard = true,
                toCurrencyCode = toCurrency,
                fromCurrencyCode = fromCurrency,
                exchangeRate = rate,
                convertedAmount = receivedAmount
            )
        }
    }

    private fun isCustomExchangeRateCurrencyCodeMatchingWithSourceAndDestinationAccountCurrencyCode(
        toAccCurrencyCode: String,
        fromAccCurrencyCode: String
    ): Boolean {
        return customExchangeRateState.showCard &&
                toAccCurrencyCode == customExchangeRateState.toCurrencyCode &&
                fromAccCurrencyCode == customExchangeRateState.fromCurrencyCode
    }

    private fun saveIfEditMode(closeScreen: Boolean = false) {
        if (editMode) {
            hasChanges = true

            // While a planned payment is picked, nothing is saved until Save is tapped
            if (plannedMerge == null) {
                save(closeScreen)
            }
        }
    }

    // A new transaction isn't in the database yet, and a picked planned payment's tags
    // replace the transaction's only when Save is tapped
    private fun tagsKeptInMemory(): Boolean = !editMode || plannedMerge != null

    private suspend fun getAllTags(): ImmutableList<Tag> =
        tagRepository.findAll().toImmutableList()

    private fun onTagSaved(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            NotBlankTrimmedString.from(name.toLowerCaseLocal())
                .onRight {
                    val tag = with(tagMapper) { createNewTag(name = it) }
                    tagRepository.save(tag)
                    this@EditTransactionViewModel.tags = getAllTags()
                }

            saveIfEditMode()
        }
    }

    private fun associateTagToTransaction(selectedTag: Tag) {
        if (tagsKeptInMemory()) {
            // Keep the selection in memory and write it in saveInternal(). Reloading the tags
            // from the database here would drop the ones passed in through the screen, like
            // an account's auto tag.
            if (selectedTag.id !in transactionAssociatedTags) {
                transactionAssociatedTags =
                    (transactionAssociatedTags + selectedTag.id).toImmutableList()
            }
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val associatedId = AssociationId(loadedTransaction().id)
            tagRepository.associateTagToEntity(associatedId, selectedTag.id)
            transactionAssociatedTags =
                tagRepository.findByAssociatedId(associatedId).map(Tag::id).toImmutableList()
        }
    }

    private fun associateTagToTransaction(selectedTag: Tag, id: UUID) {
        viewModelScope.launch(Dispatchers.IO) {
            val associatedId = AssociationId(id)
            tagRepository.associateTagToEntity(associatedId, selectedTag.id)
            transactionAssociatedTags =
                tagRepository.findByAssociatedId(associatedId).map(Tag::id).toImmutableList()
        }
    }

    private fun removeTagAssociation(selectedTag: Tag) {
        if (tagsKeptInMemory()) {
            transactionAssociatedTags = (transactionAssociatedTags - selectedTag.id).toImmutableList()
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val associatedId = AssociationId(loadedTransaction().id)
            tagRepository.removeTagAssociation(associatedId, selectedTag.id)
            transactionAssociatedTags =
                tagRepository.findByAssociatedId(associatedId).map(Tag::id).toImmutableList()
        }
    }

    private fun searchTag(query: String) {
        viewModelScope.launch(Dispatchers.IO) {
            tagSearchJob?.cancelAndJoin()
            delay(tagSearchDebounceTimeInMills) // Debounce effect
            tagSearchJob = launch(Dispatchers.IO) {
                NotBlankTrimmedString.from(query.toLowerCaseLocal())
                    .onRight {
                        tags =
                            tagRepository.findByText(text = it.value).toImmutableList()
                    }
                    .onLeft {
                        tags = tagRepository.findAll().toImmutableList()
                    }
            }
        }
    }

    private fun deleteTag(selectedTag: Tag) {
        viewModelScope.launch(Dispatchers.IO) {
            tagRepository.deleteById(selectedTag.id)
            transactionAssociatedTags = (transactionAssociatedTags - selectedTag.id).toImmutableList()
            tags = tagRepository.findAll().toImmutableList()
        }
    }

    private fun updateTagInformation(newTag: Tag) {
        viewModelScope.launch(Dispatchers.IO) {
            tagRepository.save(newTag)
            tags = tagRepository.findAll().toImmutableList()
        }
    }

    private suspend fun sortCategories(): ImmutableList<Category> {
        val categories = categoryRepository.findAll()
        return if (shouldSortCategoriesAscending()) {
            categories.sortedBy { it.name.value }.toImmutableList()
        } else {
            categories.toImmutableList()
        }
    }

    private suspend fun shouldSortCategoriesAscending(): Boolean {
        return features.sortCategoriesAscending.isEnabled(context)
    }

    private fun onAttachImage(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            saveAttachment(uri, "jpg")
        }
    }

    private fun onAttachAudio(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            saveAttachment(uri, "m4a")
        }
    }

    private fun onRequestCaptureImage() {
        // The camera app can't create the directory, and deleting the previous photo stops it
        // from being attached again if the camera reports success without writing anything.
        cameraTempFile.parentFile?.mkdirs()
        cameraTempFile.delete()
    }

    private fun onImageCaptured(success: Boolean) {
        // filesDir is never purged, so clean up cancelled or failed captures here
        if (!success || cameraTempFile.length() == 0L) {
            cameraTempFile.delete()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            saveAttachment(cameraTempUri, "jpg")
            cameraTempFile.delete()
        }
    }

    private fun onCameraUnavailable() {
        viewModelScope.launch {
            toaster.show(R.string.msg_no_camera_app)
        }
    }

    private fun onRecorderUnavailable() {
        viewModelScope.launch {
            toaster.show(R.string.msg_no_recorder_app)
        }
    }

    private fun onViewAttachment() {
        val url = attachmentUrl ?: return
        val file = File(url)
        if (!file.exists()) {
            viewModelScope.launch {
                toaster.show(R.string.msg_file_not_found)
            }
            return
        }

        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )

        val mimeType = when (AttachmentType.of(url)) {
            AttachmentType.Audio -> "audio/*"
            AttachmentType.Image -> "image/*"
        }

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun onRemoveAttachment() {
        attachmentUrl?.let(::deleteAttachmentFile)
        attachmentUrl = null
        saveIfEditMode()
    }

    private fun deleteAttachmentFile(url: String) {
        // Until Save is tapped, a picked planned payment's attachment is still its own
        if (url == plannedMerge?.planned?.attachmentUrl) return

        val file = File(url)
        if (file.exists()) {
            file.delete()
        }
    }

    private suspend fun saveAttachment(uri: Uri, extension: String) {
        try {
            val inputStream = context.contentResolver.openInputStream(uri) ?: return
            val attachmentsDir = AttachmentStorage.attachmentsDir(context)
            if (!attachmentsDir.exists()) {
                attachmentsDir.mkdirs()
            }

            // Remove previous attachment file if exists
            attachmentUrl?.let(::deleteAttachmentFile)

            val fileName = "attach_${UUID.randomUUID()}.$extension"
            val file = File(attachmentsDir, fileName)

            FileOutputStream(file).use { outputStream ->
                inputStream.copyTo(outputStream)
            }
            inputStream.close()

            attachmentUrl = file.absolutePath
            withContext(Dispatchers.Main) {
                saveIfEditMode()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}

/** A pending planned payment picked to merge, and the fields before and after merging it */
private data class PlannedMerge(
    val planned: Transaction,
    val before: MergeableFields,
    val merged: MergeableFields,
)
