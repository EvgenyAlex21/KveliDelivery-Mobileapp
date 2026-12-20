package com.kvelidelivery.app.ui

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kvelidelivery.app.data.Driver
import com.kvelidelivery.app.data.DeliveryStatsStore
import com.kvelidelivery.app.data.EmployeeStore
import com.kvelidelivery.app.data.ListProcessor
import com.kvelidelivery.app.data.Person
import com.kvelidelivery.app.data.SessionStore
import com.kvelidelivery.app.data.SlotMode
import com.kvelidelivery.app.data.TimeSlotGroup
import com.kvelidelivery.app.data.UpdateChecker
import com.kvelidelivery.app.cloud.BusinessDayClock
import com.kvelidelivery.app.cloud.CloudApi
import com.kvelidelivery.app.cloud.DeviceIdentityStore
import com.kvelidelivery.app.cloud.LocationSharingEvents
import com.kvelidelivery.app.cloud.LocationSharingService
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream

data class CurrentLocationPoint(val latitude: Double, val longitude: Double, val updatedAt: Long)

sealed class Screen {
    data object Help : Screen()
    data object DriverSelect : Screen()
    data object InputList : Screen()
    data object Processing : Screen()
    data object Result : Screen()
    data object Finished : Screen()
    data object Statistics : Screen()

    fun name(): String = when (this) {
        Help -> "Help"
        DriverSelect -> "DriverSelect"
        InputList -> "InputList"
        Processing -> "Processing"
        Result -> "Result"
        Finished -> "Finished"
        Statistics -> "Statistics"
    }

    companion object {
        fun fromName(name: String?): Screen = when (name) {
            "DriverSelect" -> DriverSelect
            "InputList" -> InputList
            "Result" -> Result
            "Processing" -> Result
            "Finished" -> Help
            "Statistics" -> DriverSelect
            else -> Help
        }
    }
}

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val store = SessionStore(application)
    private val legacyEmployeeStore = EmployeeStore(application)
    private val localEmployeeStore = EmployeeStore(application, "kveli_employee_base_local")
    private val sharedEmployeeStore = EmployeeStore(application, "kveli_employee_base_shared")
    private val employeeStore: EmployeeStore
        get() = if (sharedBoardEnabled) sharedEmployeeStore else localEmployeeStore
    private val updateChecker = UpdateChecker(application)
    private val deliveryStatsStore = DeliveryStatsStore(application)
    private val deviceIdentity = DeviceIdentityStore(application)
    private val cloudApi = CloudApi(deviceIdentity)
    private var cloudLifecycleStarted = false
    private var cloudLifecycleJob: kotlinx.coroutines.Job? = null
    private var deviceAccessWatcherJob: kotlinx.coroutines.Job? = null
    var deviceAccessDisabled by mutableStateOf(false)
        private set
    var deviceAccessNoticeDismissed by mutableStateOf(false)
        private set

    fun dismissDeviceAccessNotice() { deviceAccessNoticeDismissed = true }
    private var cloudRevisionByDocument = mutableMapOf<String, Long>()
    private var cloudBoardDirty = false
    private var cloudBoardMutationCounter = 0L
    private var lastCloudBoardPeopleSnapshot: List<Person> = emptyList()
    private var lastCloudBoardSlotModeSnapshot: SlotMode = SlotMode.AUTO
    private var lastSyncedBoardPayload: JSONObject? = null
    private var cloudSyncJob: kotlinx.coroutines.Job? = null
    private var cloudSharedSyncJob: kotlinx.coroutines.Job? = null
    private val boardSyncMutex = Mutex()
    private val sharedSyncMutex = Mutex()
    private val locationControlMutex = Mutex()
    private var activeBusinessDay: LocalDate = BusinessDayClock.current()
    private var lastBoardSyncAt: Long = 0L
    private var lastLocationPullAt: Long = 0L
    var developerInvisibleEnabled by mutableStateOf(false)
        private set
    var developerImpersonationActive by mutableStateOf(false)
        private set
    var isCorrectingSharedList by mutableStateOf(false)
        private set
    private var correctionPreviousInput: String? = null
    private var sharedModeEpoch: Long = 0L
    private var tripFinishInProgress: Boolean = false

    val deviceDisplayName: String get() = deviceIdentity.displayName
    val currentDeviceId: String get() = deviceIdentity.deviceId
    val hasActiveAccess: Boolean
        get() = !cloudApi.isConfigured || (
            selectedDriver != null &&
                deviceIdentity.leaseDriver == selectedDriver?.number &&
                !deviceIdentity.leaseToken.isNullOrBlank()
            )

    var showEnrollmentDialog by mutableStateOf(false)
        private set
    var enrollmentLoading by mutableStateOf(false)
        private set
    var enrollmentError by mutableStateOf<String?>(null)
        private set
    var driverDisplayNameDialogVisible by mutableStateOf(false)
        private set
    var driverDisplayNameLoading by mutableStateOf(false)
        private set
    var driverDisplayNameError by mutableStateOf<String?>(null)
        private set
    private var pendingDriverSelectionForDisplayName: Driver? = null
    var slotStatuses by mutableStateOf<List<CloudApi.DriverSlot>>(emptyList())
        private set
    var driverSelectionError by mutableStateOf<String?>(null)
        private set
    var driverSelectionLoading by mutableStateOf(false)
        private set
    var driverSelectionLoadingNumber by mutableStateOf<Int?>(null)
        private set
    var cloudStatus by mutableStateOf<String?>(null)
        private set
    var developerLoginVisible by mutableStateOf(false)
        private set
    var developerPanelVisible by mutableStateOf(false)
        private set
    var developerLoading by mutableStateOf(false)
        private set
    var developerError by mutableStateOf<String?>(null)
        private set
    var developerMessage by mutableStateOf<String?>(null)
        private set
    var developerInviteCode by mutableStateOf<String?>(null)
        private set
    var sharedBoardEnabled by mutableStateOf(store.isSharedBoardEnabled())
        private set
    var developerOverview by mutableStateOf<CloudApi.AdminOverview?>(null)
        private set
    var liveLocations by mutableStateOf<List<CloudApi.DriverLocation>>(emptyList())
        private set
    var liveLocationsRefreshing by mutableStateOf(false)
        private set
    var myCurrentLocation by mutableStateOf<CurrentLocationPoint?>(null)
        private set
    var liveMapVisible by mutableStateOf(false)
        private set
    var locationSharingStatus by mutableStateOf("Местоположение не включено")
        private set

    var currentScreen by mutableStateOf<Screen>(Screen.Help)
        private set

    private var statisticsReturnScreen: Screen = Screen.DriverSelect

    var employeeBaseCount by mutableStateOf(0)
        private set

    var statisticsRevision by mutableStateOf(0L)
        private set
    val statisticsModeLabel: String
        get() = if (sharedBoardEnabled) {
            "Совместная статистика · все водители"
        } else {
            "Локальная статистика · это устройство"
        }
    private var statisticsRefreshJob: kotlinx.coroutines.Job? = null

    var lastBaseMessage by mutableStateOf<String?>(null)
        private set

    var selectedDriver by mutableStateOf<Driver?>(null)
        private set

    var inputText by mutableStateOf("")
        private set

    var people by mutableStateOf<List<Person>>(emptyList())
        private set

    var structured by mutableStateOf<List<TimeSlotGroup>>(emptyList())
        private set

    var undefinedPeople by mutableStateOf<List<Person>>(emptyList())
        private set

    var errorMessage by mutableStateOf<String?>(null)
        private set

    var slotMode by mutableStateOf(SlotMode.AUTO)
        private set

    var updateAvailable by mutableStateOf<UpdateChecker.UpdateInfo?>(null)
        private set
    var updateDialogVisible by mutableStateOf(false)
        private set
    var updateDownloading by mutableStateOf(false)
        private set
    var updateProgress by mutableStateOf(0)
        private set
    var updateError by mutableStateOf<String?>(null)
        private set
    var updateSkippedThisSession by mutableStateOf(false)
        private set

    val todayDate: String
        get() {
            val now = java.time.ZonedDateTime.now(java.time.ZoneId.of("Europe/Moscow"))
            val businessDay = BusinessDayClock.current()
            val days = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
            val day = days[businessDay.dayOfWeek.value - 1]
            return "${day.uppercase(java.util.Locale("ru"))} · ${businessDay.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy", java.util.Locale("ru")))} · ${now.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))}"
        }

    val timeSlots: List<String>
        get() = ListProcessor.getEffectiveTimeSlots(
            slotMode,
            people.map { it.timeGroup }
        )

    val appVersionLabel: String
        get() = "v${updateChecker.currentVersionName()} (${updateChecker.currentVersionCode()})"

    init {
        viewModelScope.launch {
            LocationSharingEvents.state.collect { snapshot ->
                locationSharingStatus = snapshot.status
                myCurrentLocation = if (snapshot.latitude != null && snapshot.longitude != null) {
                    CurrentLocationPoint(
                        snapshot.latitude,
                        snapshot.longitude,
                        snapshot.updatedAt ?: System.currentTimeMillis()
                    )
                } else {
                    null
                }
            }
        }
        migrateLegacyEmployeeBase()
        refreshEmployeeStoreForMode()
        restoreSession()
        isCorrectingSharedList = store.isCorrectionMode()
        correctionPreviousInput = store.correctionPreviousSource()
        if (!isCorrectingSharedList) correctionPreviousInput = null
        store.setActiveSessionMode(shared = sharedBoardEnabled)
        lastCloudBoardPeopleSnapshot = people.toList()
        lastCloudBoardSlotModeSnapshot = slotMode
        checkForUpdates()
        startBusinessDayWatcher()
        if (!cloudApi.isConfigured) cloudStatus = "Локальный режим · синхронизация не настроена"
        if (cloudApi.isConfigured && sharedBoardEnabled) {
            if (deviceIdentity.isEnrolled) {
                cloudStatus = "Подключение к общей базе…"
                startCloudLifecycle()
                refreshSharedEmployeeBaseFromServer()
            } else {
                showEnrollmentDialog = true
                cloudStatus = "Требуется подключение устройства"
            }
        } else if (cloudApi.isConfigured) {
            cloudStatus = "локальный список · серверные рабочие места не используются"
        }
    }

    private fun migrateLegacyEmployeeBase() {
        val migrationPrefs = getApplication<Application>().getSharedPreferences(
            "kveli_employee_base_split",
            Context.MODE_PRIVATE
        )
        if (migrationPrefs.getBoolean("completed", false)) return
        localEmployeeStore.mergeRecords(legacyEmployeeStore.loadAll())
        migrationPrefs.edit().putBoolean("completed", true).apply()
    }

    private fun refreshEmployeeStoreForMode() {
        ListProcessor.employeeStore = employeeStore
        employeeBaseCount = employeeStore.count()
    }

    private fun refreshSharedEmployeeBaseFromServer() {
        if (!sharedBoardEnabled || !cloudApi.isConfigured || !deviceIdentity.isEnrolled) return
        val modeEpoch = sharedModeEpoch
        viewModelScope.launch {
            runCatching { cloudApi.pullSharedEmployees() }
                .onSuccess { payload ->
                    sharedEmployeeStore.mergeSyncJson(payload)
                    if (sharedBoardEnabled && modeEpoch == sharedModeEpoch) {
                        employeeBaseCount = sharedEmployeeStore.count()
                    }
                }
        }
    }

    override fun onCleared() {
        statisticsRefreshJob?.cancel()
        super.onCleared()
    }

    private fun startBusinessDayWatcher() {
        viewModelScope.launch {
            while (true) {
                delay(30_000)
                val currentDay = BusinessDayClock.current()
                if (currentDay != activeBusinessDay) {
                    closeShiftAtBoundary()
                    activeBusinessDay = currentDay
                }
            }
        }
    }

    private fun restoreSession() {
        activeBusinessDay = BusinessDayClock.current()

        var session = store.load()
        if (!sharedBoardEnabled) {
            slotMode = store.personalPlanningSlotMode(slotMode)
        }
        if (!sharedBoardEnabled && store.activeSessionMode() != "personal") {
            val restoredPersonal = store.restoreLocalBoard()
            session = if (restoredPersonal) store.load() else null
            if (!restoredPersonal) {
                store.clear()
                store.save(
                    screen = Screen.DriverSelect.name(),
                    driverNumber = null,
                    inputText = "",
                    people = emptyList(),
                    slotMode = session?.slotMode ?: SlotMode.AUTO,
                    trackDeletions = false
                )
                store.setActiveSessionMode(shared = false)
                session = store.load()
            }
        }

        session ?: return
        selectedDriver = Driver.entries.find { it.number == session.driverNumber }
        inputText = session.inputText
        people = session.people
        slotMode = if (sharedBoardEnabled) session.slotMode
            else store.personalPlanningSlotMode(session.slotMode)
        if (people.isNotEmpty()) rebuildStructured()

        val restored = Screen.fromName(session.screen)
        currentScreen = when {
            restored == Screen.DriverSelect -> Screen.DriverSelect
            restored == Screen.Help -> Screen.Help
            restored == Screen.InputList -> Screen.InputList
            restored == Screen.Processing -> Screen.InputList
            people.isNotEmpty() && selectedDriver != null -> Screen.Result
            selectedDriver != null -> Screen.InputList
            else -> Screen.Help
        }
    }

    private fun persist() {
        val sharedBoardChanged = people != lastCloudBoardPeopleSnapshot || slotMode != lastCloudBoardSlotModeSnapshot
        store.save(
            screen = currentScreen.name(),
            driverNumber = selectedDriver?.number,
            inputText = inputText,
            people = people,
            slotMode = slotMode
        )
        lastCloudBoardPeopleSnapshot = people.toList()
        lastCloudBoardSlotModeSnapshot = slotMode
        store.setActiveSessionMode(shared = sharedBoardEnabled)
        if (!sharedBoardEnabled) store.setPersonalPlanningSlotMode(slotMode)
        if (!sharedBoardEnabled && selectedDriver != null) {
            store.backupLocalBoard(force = true)
        }
        if (sharedBoardEnabled && sharedBoardChanged && cloudApi.isConfigured && selectedDriver != null &&
            (developerImpersonationActive || (deviceIdentity.leaseDriver == selectedDriver?.number && !deviceIdentity.leaseToken.isNullOrBlank()))) {
            cloudBoardDirty = true
            cloudBoardMutationCounter++
            scheduleCloudBoardPush()
        }
    }

    private fun recordDeliveryStatsSafely(
        sourceText: String,
        parsedPeople: List<Person>,
        statsStructure: List<TimeSlotGroup> = structured
    ) {
        runCatching {
            deliveryStatsStore.recordProcessedList(
                sourceText,
                parsedPeople,
                statsStructure,
                sharedBoard = sharedBoardEnabled
            )
            statisticsRevision++
        }
    }

    fun skipHelp() {
        currentScreen = Screen.DriverSelect
        persist()
    }

    fun selectDriver(driver: Driver) {
        driverSelectionError = null
        tripFinishInProgress = false

        if (deviceIdentity.displayName.equals("x_evgenyalex_x", ignoreCase = true)) {
            pendingDriverSelectionForDisplayName = driver
            driverDisplayNameError = null
            driverDisplayNameDialogVisible = true
            return
        }

        if (!sharedBoardEnabled) {
            val requestedMode = store.personalPlanningSlotMode(slotMode)
            val local = store.load()?.takeIf {
                store.isActivePersonalSession() && it.driverNumber == driver.number
            }
            stopLocationSharing(clearRemoteLocation = false)
            selectedDriver = driver
            if (local != null) {
                inputText = local.inputText
                people = local.people
            } else {
                inputText = ""
                people = emptyList()
            }
            slotMode = requestedMode
            if (people.isNotEmpty()) rebuildStructured() else {
                structured = emptyList()
                undefinedPeople = emptyList()
            }
            currentScreen = if (people.isNotEmpty()) Screen.Result else Screen.InputList
            slotStatuses = emptyList()
            liveLocations = emptyList()
            cloudStatus = "локальный список"
            persist()
            return
        }

        if (developerInvisibleEnabled) {
            selectDriverInDeveloperInvisibleMode(driver)
            return
        }

        if (!cloudApi.isConfigured) {
            selectedDriver = driver
            currentScreen = Screen.InputList
            persist()
            return
        }
        if (!deviceIdentity.isEnrolled) {
            showEnrollmentDialog = true
            return
        }
        if (driverSelectionLoading) return

        val selectionEpoch = sharedModeEpoch
        driverSelectionLoading = true
        driverSelectionLoadingNumber = driver.number
        cloudStatus = "Подключаемся к общему списку…"
        viewModelScope.launch {
            try {
                val alreadyOwnsSelectedLease = deviceIdentity.leaseDriver == driver.number &&
                    !deviceIdentity.leaseToken.isNullOrBlank()
                if (alreadyOwnsSelectedLease) {
                    if (!cloudApi.heartbeat(driver.number)) {
                        deviceIdentity.leaseToken = null
                        deviceIdentity.leaseDriver = null
                    }
                } else if (deviceIdentity.leaseDriver != null && !deviceIdentity.leaseToken.isNullOrBlank()) {
                    runCatching { cloudApi.releaseDriver(deviceIdentity.leaseDriver!!) }
                }

                if (deviceIdentity.leaseToken.isNullOrBlank() || deviceIdentity.leaseDriver != driver.number) {
                    val claim = cloudApi.claimDriver(driver.number)
                    deviceIdentity.leaseToken = claim.leaseToken
                    deviceIdentity.leaseDriver = driver.number
                }

                if (!sharedBoardEnabled || selectionEpoch != sharedModeEpoch) {
                    if (deviceIdentity.leaseDriver == driver.number && !deviceIdentity.leaseToken.isNullOrBlank()) {
                        runCatching { cloudApi.releaseDriver(driver.number) }
                    }
                    return@launch
                }

                selectedDriver = driver
                syncDeliveryBoard(
                    allowLegacyMigration = true,
                    preferServerBoard = true,
                    navigateAfterSync = false
                )

                if (!sharedBoardEnabled || selectionEpoch != sharedModeEpoch) {
                    if (deviceIdentity.leaseDriver == driver.number && !deviceIdentity.leaseToken.isNullOrBlank()) {
                        runCatching { cloudApi.releaseDriver(driver.number) }
                    }
                    return@launch
                }

                lastBoardSyncAt = System.currentTimeMillis()
                currentScreen = if (people.isNotEmpty()) Screen.Result else Screen.InputList
                if (currentScreen == Screen.Result && people.isNotEmpty()) {
                    startLocationSharing()
                } else {
                    stopLocationSharing(clearRemoteLocation = true)
                }

                runCatching { updateDriverSlots() }
                if (!sharedBoardEnabled || selectionEpoch != sharedModeEpoch) return@launch

                runCatching { syncSharedData() }
                    .onFailure {
                        cloudStatus = "Общий список работает · список синхронизируется при восстановлении связи"
                    }

                if (sharedBoardEnabled && selectionEpoch == sharedModeEpoch &&
                    cloudStatus?.startsWith("Общий список работает") != true) {
                    cloudStatus = "Подключено · общий список синхронизирован"
                }
            } catch (e: Exception) {
                if (handleDeviceAuthorizationRevoked(e)) return@launch
                if (!sharedBoardEnabled || selectionEpoch != sharedModeEpoch) {
                    if (deviceIdentity.leaseDriver == driver.number && !deviceIdentity.leaseToken.isNullOrBlank()) {
                        runCatching { cloudApi.releaseDriver(driver.number) }
                    }
                    return@launch
                }

                val stillOwnsLocalLease = deviceIdentity.leaseDriver == driver.number &&
                    !deviceIdentity.leaseToken.isNullOrBlank()
                if (!stillOwnsLocalLease) {
                    runCatching { cloudApi.releaseDriver(driver.number) }
                    if (selectedDriver?.number == driver.number) {
                        selectedDriver = null
                        structured = emptyList()
                        undefinedPeople = emptyList()
                        currentScreen = Screen.DriverSelect
                    }
                    driverSelectionError = e.message ?: "Не удалось занять рабочее место"
                } else {
                    cloudStatus = "Рабочее место занято · синхронизация общего списка повторяется"
                    driverSelectionError = "Связь с общим списком потеряна. Рабочее место сохранено. Нажми на карточку еще раз, чтобы повторить загрузку списка."
                }
                if (sharedBoardEnabled && selectionEpoch == sharedModeEpoch) {
                    runCatching { updateDriverSlots() }
                }
            } finally {
                driverSelectionLoading = false
                driverSelectionLoadingNumber = null
                if (sharedBoardEnabled && selectionEpoch == sharedModeEpoch && (
                        cloudStatus == "Подключаемся к общему списку…"
                    )
                ) {
                    cloudStatus = "подключено к базе"
                }
            }
        }
    }

    private fun selectDriverInDeveloperInvisibleMode(driver: Driver) {
        if (!sharedBoardEnabled || deviceIdentity.adminToken.isNullOrBlank()) {
            developerInvisibleEnabled = false
            driverSelectionError = "Инвиз доступен только разработчику при включенном общем списке."
            return
        }

        if (driverSelectionLoading) return

        val selectionEpoch = sharedModeEpoch
        driverSelectionLoading = true
        driverSelectionLoadingNumber = driver.number
        cloudStatus = "Открываем общий список в режиме разработчика…"
        viewModelScope.launch {
            try {

                val ownLeaseDriver = deviceIdentity.leaseDriver
                if (ownLeaseDriver != null && !deviceIdentity.leaseToken.isNullOrBlank()) {
                    stopLocationSharing(clearRemoteLocation = true)
                    cloudApi.releaseDriver(ownLeaseDriver)
                }
                deviceIdentity.leaseToken = null
                deviceIdentity.leaseDriver = null

                val document = cloudApi.developerPullDeliveryBoard()
                if (!sharedBoardEnabled || selectionEpoch != sharedModeEpoch || !developerInvisibleEnabled) return@launch
                val payload = document.payload as? JSONObject
                    ?: throw CloudApi.CloudApiException("Сервер вернул некорректный общий список")
                if (payload.optString("businessDay") != BusinessDayClock.current().toString()) {
                    throw CloudApi.CloudApiException("Общий список еще не создан для текущего рабочего дня")
                }
                lastSyncedBoardPayload = JSONObject(payload.toString())
                val boardPeople = payload.optJSONArray("people")
                if (boardPeople == null || boardPeople.length() == 0) {
                    throw CloudApi.CloudApiException("Общий список пока пуст. Сначала загрузите исходный список с устройства.")
                }

                selectedDriver = driver
                store.setActiveSessionMode(shared = true)
                if (!store.importBoardJson(payload, driver.number)) {
                    selectedDriver = null
                    throw CloudApi.CloudApiException("Не удалось открыть текущий общий список")
                }
                developerImpersonationActive = true
                cloudRevisionByDocument["delivery_board"] = document.revision
                cloudBoardDirty = false
                lastBoardSyncAt = System.currentTimeMillis()
                applyImportedBoard(navigate = false, expectedModeEpoch = selectionEpoch)
                if (!sharedBoardEnabled || selectionEpoch != sharedModeEpoch) return@launch
                currentScreen = Screen.Result
                stopLocationSharing(clearRemoteLocation = false)
                cloudStatus = "Инвиз разработчика · водитель №${driver.number}"
                persist()
                runCatching { syncSharedData() }
            } catch (e: Exception) {
                if (sharedBoardEnabled && selectionEpoch == sharedModeEpoch) {
                    developerImpersonationActive = false
                    selectedDriver = null
                    people = emptyList()
                    structured = emptyList()
                    undefinedPeople = emptyList()
                    inputText = ""
                    store.clear()
                    currentScreen = Screen.DriverSelect
                    driverSelectionError = e.message ?: "Не удалось открыть список в режиме разработчика"
                    cloudStatus = "подключено к базе"
                }
            } finally {
                driverSelectionLoading = false
                driverSelectionLoadingNumber = null
            }
        }
    }

    fun updateDeveloperInvisibleMode(enabled: Boolean) {
        if (enabled) {
            val overviewAllows = developerOverview?.sharedBoardEnabled == true
            if (!sharedBoardEnabled || !overviewAllows || deviceIdentity.adminToken.isNullOrBlank()) {
                developerInvisibleEnabled = false
                developerError = "Инвиз доступен только при общем списке и действующей сессии разработчика."
                return
            }
            developerInvisibleEnabled = true
            developerMessage = null
        } else {
            developerInvisibleEnabled = false
            if (developerImpersonationActive) exitDeveloperImpersonation()
            developerMessage = null
        }
    }

    fun exitDeveloperImpersonation() {
        if (!developerImpersonationActive && selectedDriver == null) return
        developerImpersonationActive = false
        stopLocationSharing(clearRemoteLocation = false)
        selectedDriver = null
        people = emptyList()
        structured = emptyList()
        undefinedPeople = emptyList()
        inputText = ""
        errorMessage = null
        isCorrectingSharedList = false
        correctionPreviousInput = null
        store.setCorrectionState(false)
        store.clear()
        store.setActiveSessionMode(shared = sharedBoardEnabled)
        cloudBoardDirty = false
        cloudRevisionByDocument.remove("delivery_board")
        lastSyncedBoardPayload = null
        lastCloudBoardPeopleSnapshot = emptyList()
        lastCloudBoardSlotModeSnapshot = SlotMode.AUTO
        currentScreen = Screen.DriverSelect
        cloudStatus = if (sharedBoardEnabled) "Инвиз закрыт · выберите рабочее место" else "локальный список"
        if (sharedBoardEnabled && cloudApi.isConfigured) viewModelScope.launch { runCatching { updateDriverSlots() } }
    }

    fun startCorrectingSharedList() {
        val developerMode = developerImpersonationActive
        if (!sharedBoardEnabled || selectedDriver == null ||
            (!developerMode && (deviceIdentity.leaseToken.isNullOrBlank() ||
                deviceIdentity.leaseDriver != selectedDriver?.number))) return
        val source = inputText.trim()
        if (source.isNotBlank()) {
            openSharedSourceCorrection(source)
            return
        }
        if (driverSelectionLoading) return
        driverSelectionLoading = true
        viewModelScope.launch {
            try {
                val recovered = if (developerMode) {
                    (cloudApi.developerPullDeliveryBoard().payload as? JSONObject)?.optString("sourceText")
                } else {
                    cloudApi.pullListSubmissions()
                        .firstOrNull { it.status == "accepted" && !it.sourceText.isNullOrBlank() }
                        ?.sourceText
                }
                if (recovered.isNullOrBlank()) {
                    errorMessage = "Исходный текст этого развоза не найден. Текущий список не изменен."
                } else {
                    openSharedSourceCorrection(recovered)
                }
            } catch (e: Exception) {
                errorMessage = e.message ?: "Не удалось получить исходный текст с сервера"
            } finally {
                driverSelectionLoading = false
            }
        }
    }

    private fun openSharedSourceCorrection(source: String) {
        correctionPreviousInput = source
        store.setCorrectionState(active = true, previousSource = source)
        isCorrectingSharedList = true
        inputText = source
        errorMessage = null
        currentScreen = Screen.InputList
        persist()
    }

    fun cancelCorrectingSharedList() {
        if (!isCorrectingSharedList) {
            resetToDriverSelect()
            return
        }
        inputText = correctionPreviousInput.orEmpty()
        correctionPreviousInput = null
        isCorrectingSharedList = false
        store.setCorrectionState(false)
        errorMessage = null
        currentScreen = Screen.Result
        persist()
    }

    private fun processCorrectedSharedList(sourceText: String) {
        val driverNumber = selectedDriver?.number
        if (!sharedBoardEnabled || driverNumber == null ||
            (!developerImpersonationActive &&
                (deviceIdentity.leaseDriver != driverNumber || deviceIdentity.leaseToken.isNullOrBlank()))) {
            errorMessage = "Исправить общий список может только водитель с действующим рабочим местом или разработчик в режиме инвиза."
            currentScreen = Screen.InputList
            return
        }
        val previousSource = correctionPreviousInput.orEmpty()
        currentScreen = Screen.Processing
        errorMessage = null
        val correctionEpoch = sharedModeEpoch
        viewModelScope.launch {
            try {
                delay(700)
                val parsed = ListProcessor.parseInput(sourceText, slotMode)
                if (parsed.isEmpty()) throw IllegalArgumentException("Не удалось распознать ни одного человека.")
                var correctedMode = slotMode
                val correctedPeople = ListProcessor.initializeOrderIndices(parsed)
                val hasNight = correctedPeople.any { it.timeGroup == "00:00" || it.timeGroup == "01:00" }
                if (hasNight) correctedMode = SlotMode.UNTIL_01
                val normalizedSource = sourceText.replace("\r\n", "\n").trim()
                    .lines().joinToString("\n") { it.trim() }
                val hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(normalizedSource.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
                val normalizedPreviousSource = previousSource.replace("\r\n", "\n").trim()
                    .lines().joinToString("\n") { it.trim() }
                val expectedPreviousHash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(normalizedPreviousSource.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
                val sourcePayload = JSONObject()
                    .put("businessDay", BusinessDayClock.current().toString())
                    .put("sourceText", sourceText)
                    .put("peopleCount", correctedPeople.size)
                val boardPayload = store.exportBoardJson(correctedPeople, sourceText, correctedMode)
                val response = if (developerImpersonationActive) {
                    cloudApi.developerReplaceOriginalList(
                        driverNumber, sourcePayload, hash, expectedPreviousHash, boardPayload
                    )
                } else {
                    cloudApi.replaceOriginalList(
                        driverNumber, sourcePayload, hash, expectedPreviousHash, boardPayload
                    )
                }
                if (!sharedBoardEnabled || correctionEpoch != sharedModeEpoch) return@launch
                val status = response.optString("status")
                if (status == "conflict") {
                    val latestBoard = response.optJSONObject("board_payload")
                        ?: if (developerImpersonationActive) {
                            cloudApi.developerPullDeliveryBoard().payload as? JSONObject
                        } else {
                            cloudApi.pullDeliveryBoardDocuments()["delivery_board"]?.payload as? JSONObject
                        }
                    if (latestBoard == null || !store.importBoardJson(latestBoard, driverNumber)) {
                        throw IllegalStateException("Общий список уже изменился на другом устройстве. Не удалось загрузить актуальную версию.")
                    }
                    val draft = sourceText
                    val latestSource = latestBoard.optString("sourceText")
                    people = store.load()?.people.orEmpty()
                    slotMode = store.load()?.slotMode ?: slotMode
                    inputText = draft
                    correctionPreviousInput = latestSource
                    store.setCorrectionState(active = true, previousSource = latestSource)
                    cloudRevisionByDocument["delivery_board"] = response.optLong("board_revision", response.optLong("revision"))
                    cloudBoardDirty = false
                    lastCloudBoardPeopleSnapshot = people.toList()
                    lastCloudBoardSlotModeSnapshot = slotMode
                    rebuildStructured()
                    errorMessage = "Другой водитель уже исправил исходный список. Актуальная версия загружена; ваш черновик сохранен. Проверьте его и отправьте повторно."
                    currentScreen = Screen.InputList
                    persist()
                    return@launch
                }
                if (status !in setOf("accepted", "duplicate")) {
                    throw IllegalStateException(response.optString("error", "Сервер не подтвердил замену исходного списка"))
                }
                var authoritative = response.optJSONObject("board_payload")
                if (authoritative == null) {
                    authoritative = if (developerImpersonationActive) {
                        cloudApi.developerPullDeliveryBoard().payload as? JSONObject
                    } else {
                        cloudApi.pullDeliveryBoardDocuments()["delivery_board"]?.payload as? JSONObject
                    }
                }
                val acceptedBoard = authoritative ?: boardPayload
                if (!store.importBoardJson(acceptedBoard, driverNumber)) {
                    throw IllegalStateException("Сервер принял список, но не удалось обновить локальное состояние")
                }
                if (!sharedBoardEnabled || correctionEpoch != sharedModeEpoch) return@launch
                inputText = acceptedBoard.optString("sourceText", sourceText)
                people = store.load()?.people ?: correctedPeople
                slotMode = store.load()?.slotMode ?: correctedMode
                rebuildStructured()
                employeeStore.recordPeople(people)
                employeeBaseCount = employeeStore.count()
                if (previousSource.isNotBlank() && previousSource.trim() != sourceText.trim()) {
                    deliveryStatsStore.supersedeProcessedList(previousSource)
                }
                val acceptedStructure = ListProcessor.buildStructuredOutput(
                    people, selectedDriver ?: Driver.ONE, slotMode
                )
                recordDeliveryStatsSafely(sourceText, people, acceptedStructure)
                correctionPreviousInput = null
                isCorrectingSharedList = false
                store.setCorrectionState(false)
                cloudRevisionByDocument["delivery_board"] = response.optLong("board_revision", response.optLong("revision"))
                lastSyncedBoardPayload = JSONObject(acceptedBoard.toString())
                cloudBoardDirty = false
                lastCloudBoardPeopleSnapshot = people.toList()
                lastCloudBoardSlotModeSnapshot = slotMode
                currentScreen = Screen.Result
                errorMessage = null
                persist()
                if (developerImpersonationActive) {
                    stopLocationSharing(clearRemoteLocation = false)
                    runCatching { syncSharedData() }
                } else {
                    startLocationSharing()
                    scheduleCloudSharedSync()
                }
                cloudStatus = if (developerImpersonationActive) {
                    "Инвиз разработчика · общий список исправлен и опубликован для всех водителей"
                } else {
                    "Общий исходный список исправлен и опубликован для всех водителей"
                }
            } catch (e: Exception) {
                if (sharedBoardEnabled && correctionEpoch == sharedModeEpoch) {
                    errorMessage = e.message ?: "Не удалось исправить общий исходный список"
                    currentScreen = Screen.InputList
                    persist()
                }
            }
        }
    }

    private fun applyStoredSession() {
        val session = store.load() ?: return
        selectedDriver = Driver.entries.find { it.number == session.driverNumber }
        inputText = session.inputText
        people = session.people
        slotMode = session.slotMode
        if (people.isNotEmpty()) rebuildStructured()
        currentScreen = when {
            people.isNotEmpty() -> Screen.Result
            else -> Screen.InputList
        }
    }

    fun enrollDevice(displayName: String, pairingCode: String) {
        if (enrollmentLoading) return
        enrollmentLoading = true
        enrollmentError = null
        viewModelScope.launch {
            try {
                if (displayName.trim().equals("x_evgenyalex_x", ignoreCase = true)) {
                    cloudApi.developerLogin(displayName.trim(), pairingCode)
                    cloudApi.enrollAsDeveloper(displayName.trim())
                } else {
                    cloudApi.enroll(displayName, pairingCode)
                }
                showEnrollmentDialog = false
                cloudStatus = "Устройство подключено · синхронизация…"
                startCloudLifecycle()
                refreshSharedEmployeeBaseFromServer()
            } catch (e: Exception) {
                enrollmentError = e.message ?: "Не удалось подключить устройство"
            } finally {
                enrollmentLoading = false
            }
        }
    }

    fun dismissDriverDisplayNameError() {
        driverDisplayNameError = null
    }

    fun updateDriverDisplayName(value: String) {
        if (driverDisplayNameLoading) return
        val cleanName = value.trim()
        if (cleanName.length !in 2..20 || cleanName.equals("x_evgenyalex_x", ignoreCase = true)) {
            driverDisplayNameError = "Укажите имя с длиной 2-20 символов"
            return
        }
        driverDisplayNameLoading = true
        driverDisplayNameError = null
        viewModelScope.launch {
            try {
                if (cloudApi.isConfigured && deviceIdentity.isEnrolled) {
                    cloudApi.renameCurrentDevice(cleanName)
                } else {
                    deviceIdentity.displayName = cleanName
                }
                driverDisplayNameDialogVisible = false
                val pendingDriver = pendingDriverSelectionForDisplayName
                pendingDriverSelectionForDisplayName = null
                if (pendingDriver != null) selectDriver(pendingDriver)
            } catch (e: Exception) {
                driverDisplayNameError = e.message ?: "Не удалось изменить имя устройства"
            } finally {
                driverDisplayNameLoading = false
            }
        }
    }

    fun openLiveMap() {
        if (!sharedBoardEnabled) {
            liveMapVisible = false
            liveLocations = emptyList()
            return
        }
        liveMapVisible = true
        refreshLiveLocations()
    }

    fun closeLiveMap() { liveMapVisible = false }

    private fun shouldShareLiveLocation(driverNumber: Int? = selectedDriver?.number): Boolean =
        sharedBoardEnabled &&
            currentScreen == Screen.Result &&
            people.isNotEmpty() &&
            driverNumber != null &&
            selectedDriver?.number == driverNumber &&
            deviceIdentity.leaseDriver == driverNumber &&
            !deviceIdentity.leaseToken.isNullOrBlank() &&
            cloudApi.isConfigured

    private fun stopLocationSharing(clearRemoteLocation: Boolean = true) {
        LocationSharingService.stop(getApplication())
        myCurrentLocation = null
        liveLocations = liveLocations.filterNot { it.deviceId == deviceIdentity.deviceId }
        locationSharingStatus = "Передача местоположения остановлена"

        if (clearRemoteLocation && sharedBoardEnabled && cloudApi.isConfigured && deviceIdentity.isEnrolled) {
            viewModelScope.launch {
                runCatching {
                    locationControlMutex.withLock { cloudApi.clearOwnDriverLocation() }
                }
            }
        }
    }

    fun startLocationSharing() {
        val driverNumber = selectedDriver?.number
        if (driverNumber == null || !shouldShareLiveLocation(driverNumber)) {
            stopLocationSharing(clearRemoteLocation = sharedBoardEnabled)
            return
        }

        val context = getApplication<Application>()
        val fine = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            stopLocationSharing()
            locationSharingStatus = "Разрешите местоположение"
            return
        }

        try {
            LocationSharingService.start(context, driverNumber)
            locationSharingStatus = "Запускаем фоновую передачу местоположения…"
        } catch (error: Exception) {
            LocationSharingService.stop(context)
            locationSharingStatus = "Не удалось запустить фоновое местоположение: ${error.message ?: "ошибка"}"
        }
    }

    fun onLocationPermissionDenied() {
        stopLocationSharing()
        locationSharingStatus = "Местоположение не передается · разрешите доступ"
    }

    fun refreshLiveLocations(showIndicator: Boolean = false) {
        if (showIndicator) liveLocationsRefreshing = true
        if (!sharedBoardEnabled) {
            liveLocationsRefreshing = false
            liveLocations = emptyList()
            locationSharingStatus = "Карта водителей доступна в режиме общего списка"
            return
        }
        if (!cloudApi.isConfigured || !deviceIdentity.isEnrolled) {
            liveLocationsRefreshing = false
            locationSharingStatus = "Для просмотра карты подключите это устройство к группе"
            return
        }

        val requestEpoch = sharedModeEpoch
        viewModelScope.launch {
            try {
                val rows = cloudApi.pullDriverLocations()
                if (!sharedBoardEnabled || requestEpoch != sharedModeEpoch) return@launch
                liveLocations = rows
                lastLocationPullAt = System.currentTimeMillis()
                locationSharingStatus = if (rows.isEmpty()) {
                    "Ожидаем местоположение водителей. Разрешите доступ к местоположению на каждом устройстве."
                } else {
                    "На карте ${rows.size} активных водителей"
                }
            } catch (e: Exception) {
                if (handleDeviceAuthorizationRevoked(e)) return@launch
                if (sharedBoardEnabled && requestEpoch == sharedModeEpoch) {
                    lastLocationPullAt = System.currentTimeMillis()
                    locationSharingStatus = "Не удалось обновить координаты: ${e.message ?: "нет связи"}"
                }
            } finally {
                liveLocationsRefreshing = false
            }
        }
    }

    private fun hasDeviceAccessDisabled(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.filterIsInstance<CloudApi.CloudApiException>().any { it.deviceAccessDisabled }

    private fun handleDeviceAccessDisabled(error: Throwable): Boolean {
        if (!hasDeviceAccessDisabled(error)) return false
        if (deviceAccessDisabled) return true
        deviceAccessDisabled = true
        deviceAccessNoticeDismissed = false
        cloudLifecycleStarted = false
        cloudLifecycleJob?.cancel()
        cloudLifecycleJob = null
        cloudSyncJob?.cancel()
        cloudSharedSyncJob?.cancel()
        stopLocationSharing(clearRemoteLocation = false)
        selectedDriver = null
        structured = emptyList()
        undefinedPeople = emptyList()
        slotStatuses = emptyList()
        liveLocations = emptyList()
        liveMapVisible = false
        currentScreen = Screen.DriverSelect
        showEnrollmentDialog = false
        cloudStatus = "Доступ к команде временно отключен"
        deviceAccessWatcherJob?.cancel()
        deviceAccessWatcherJob = viewModelScope.launch {
            while (deviceAccessDisabled && deviceIdentity.isEnrolled) {
                delay(5_000L)
                runCatching { cloudApi.isSharedBoardEnabled() }.onSuccess {
                    deviceAccessDisabled = false
                    deviceAccessNoticeDismissed = false
                    cloudStatus = "Доступ восстановлен · подключение…"
                    startCloudLifecycle()
                }.onFailure { failure ->
                    if (hasDeviceAuthorizationRevoked(failure)) {
                        deviceAccessDisabled = false
                        handleDeviceAuthorizationRevoked(failure)
                    }
                }
            }
        }
        persist()
        return true
    }

    private fun hasDeviceAuthorizationRevoked(error: Throwable): Boolean =
        generateSequence(error) { it.cause }
            .filterIsInstance<CloudApi.CloudApiException>()
            .any { it.deviceAuthorizationRevoked }

    private fun handleDeviceAuthorizationRevoked(error: Throwable): Boolean {
        if (handleDeviceAccessDisabled(error)) return true
        if (!hasDeviceAuthorizationRevoked(error)) return false

        cloudLifecycleStarted = false
        cloudLifecycleJob?.cancel()
        cloudLifecycleJob = null
        cloudSyncJob?.cancel()
        cloudSharedSyncJob?.cancel()
        stopLocationSharing(clearRemoteLocation = false)
        deviceIdentity.clearEnrollment()
        selectedDriver = null
        structured = emptyList()
        undefinedPeople = emptyList()
        slotStatuses = emptyList()
        liveLocations = emptyList()
        liveMapVisible = false
        locationSharingStatus = "Передача местоположения остановлена"
        driverSelectionError = null
        driverSelectionLoading = false
        driverSelectionLoadingNumber = null
        developerInvisibleEnabled = false
        developerImpersonationActive = false
        developerPanelVisible = false
        developerLoginVisible = false
        cloudBoardDirty = false
        cloudRevisionByDocument.clear()
        lastSyncedBoardPayload = null
        lastBoardSyncAt = 0L
        currentScreen = Screen.DriverSelect
        enrollmentError = "Это устройство больше не подключено к команде. Введите имя и новый код приглашения."
        showEnrollmentDialog = true
        cloudStatus = "Требуется повторное подключение к команде"
        persist()
        return true
    }

    private fun startCloudLifecycle() {
        if (!cloudApi.isConfigured || !deviceIdentity.isEnrolled || cloudLifecycleStarted) return
        cloudLifecycleStarted = true
        cloudLifecycleJob = viewModelScope.launch {
            var lastHeartbeatAt = 0L
            var lastSharedSyncAt = 0L
            var lastGroupSettingsAt = 0L
            var lastSlotsRefreshAt = 0L
            var lastAdminSessionCheckAt = 0L

            if (sharedBoardEnabled) {
                try {
                    val serverSharedMode = cloudApi.isSharedBoardEnabled()
                    if (!serverSharedMode && sharedBoardEnabled) {
                        applySharedBoardMode(false, fromServer = true)
                    }
                    lastGroupSettingsAt = System.currentTimeMillis()
                    val restoredDriver = selectedDriver
                    if (restoredDriver != null) {
                        resumeExistingDriver(restoredDriver)
                        if (!deviceIdentity.isEnrolled) return@launch
                        if (selectedDriver != null && sharedBoardEnabled && currentScreen == Screen.Result) {
                            runCatching { syncSharedData() }
                            lastSharedSyncAt = System.currentTimeMillis()
                        }
                    }
                    updateDriverSlots()
                    lastSlotsRefreshAt = System.currentTimeMillis()
                    cloudStatus = if (hasActiveAccess) "Подключено · синхронизация активна" else "Подключено · выберите рабочее место"
                } catch (e: Exception) {
                    if (handleDeviceAuthorizationRevoked(e)) return@launch
                    cloudStatus = "Нет соединения с общей базой · ${e.message ?: "повторим подключение"}"
                }
            } else {
                slotStatuses = emptyList()
                liveLocations = emptyList()
                cloudStatus = "Подключено · локальный список"
            }

            lastBoardSyncAt = if (hasActiveAccess && sharedBoardEnabled) System.currentTimeMillis() else 0L
            var reconnectDelayMs = 3_000L
            while (true) {
                delay(reconnectDelayMs)
                if (!deviceIdentity.isEnrolled) {
                    cloudLifecycleStarted = false
                    return@launch
                }
                val now = System.currentTimeMillis()

                if (!deviceIdentity.adminToken.isNullOrBlank() && now - lastAdminSessionCheckAt >= 15_000L) {
                    lastAdminSessionCheckAt = now
                    runCatching { cloudApi.developerAction("session_ping") }
                }
                if (deviceIdentity.adminToken.isNullOrBlank() &&
                    (developerInvisibleEnabled || developerImpersonationActive || developerPanelVisible)) {
                    handleDeveloperSessionRevoked()
                    continue
                }

                if (!sharedBoardEnabled) {
                    if (LocationSharingService.isActive(getApplication())) stopLocationSharing(clearRemoteLocation = false)
                    slotStatuses = emptyList()
                    liveLocations = emptyList()
                    cloudStatus = "Подключено · локальный список"
                    reconnectDelayMs = 3_000L
                    continue
                }

                var hadFailure = false
                var failureMessage: String? = null
                var auxiliarySyncPending = false
                var authorizationError: Throwable? = null

                if (now - lastGroupSettingsAt >= 30_000L) {
                    val settingsResult = runCatching { cloudApi.isSharedBoardEnabled() }
                    settingsResult.onSuccess { serverSharedMode ->
                        if (!serverSharedMode && sharedBoardEnabled) {
                            applySharedBoardMode(false, fromServer = true)
                        }
                        lastGroupSettingsAt = now
                    }.onFailure {
                        if (hasDeviceAuthorizationRevoked(it)) authorizationError = it
                        hadFailure = true
                        failureMessage = it.message
                    }
                }

                val driverNumber = selectedDriver?.number
                val ownsLease = driverNumber != null &&
                    deviceIdentity.leaseDriver == driverNumber &&
                    !deviceIdentity.leaseToken.isNullOrBlank()

                if (ownsLease && driverNumber != null) {
                    if (now - lastHeartbeatAt >= 10_000L) {
                        val heartbeatEpoch = sharedModeEpoch
                        val heartbeatResult = runCatching { cloudApi.heartbeat(driverNumber) }
                        heartbeatResult.onSuccess { alive ->
                            if (!sharedBoardEnabled || heartbeatEpoch != sharedModeEpoch || tripFinishInProgress) {
                                return@onSuccess
                            }
                            lastHeartbeatAt = now
                            if (!alive) {
                                stopLocationSharing(clearRemoteLocation = false)
                                deviceIdentity.leaseToken = null
                                deviceIdentity.leaseDriver = null
                                selectedDriver = null
                                structured = emptyList()
                                undefinedPeople = emptyList()
                                currentScreen = Screen.DriverSelect
                                driverSelectionError = "Сервер завершил аренду рабочего места. Выберите водителя заново."
                                cloudStatus = "Рабочее место освобождено сервером"
                            }
                        }.onFailure {
                            if (hasDeviceAuthorizationRevoked(it)) authorizationError = it
                            hadFailure = true
                            failureMessage = it.message
                        }
                    }

                    if (selectedDriver != null && deviceIdentity.leaseDriver != null) {
                        if (currentScreen == Screen.Result && now - lastBoardSyncAt >= 8_000L) {
                            runCatching { syncDeliveryBoard(navigateAfterSync = false) }
                                .onSuccess { lastBoardSyncAt = now }
                                .onFailure {
                                    if (hasDeviceAuthorizationRevoked(it)) authorizationError = it
                                    hadFailure = true
                                    failureMessage = it.message
                                }
                        }
                        if (now - lastSharedSyncAt >= 120_000L) {
                            runCatching { syncSharedData() }
                                .onSuccess { lastSharedSyncAt = now }
                                .onFailure {
                                    if (hasDeviceAuthorizationRevoked(it)) authorizationError = it
                                    lastSharedSyncAt = now
                                    auxiliarySyncPending = true
                                }
                        }
                        if (now - lastSlotsRefreshAt >= 15_000L) {
                            runCatching { updateDriverSlots() }
                                .onSuccess { lastSlotsRefreshAt = now }
                                .onFailure {
                                    if (hasDeviceAuthorizationRevoked(it)) authorizationError = it
                                    lastSlotsRefreshAt = now
                                    auxiliarySyncPending = true
                                }
                        }
                    }
                } else if (developerImpersonationActive && currentScreen == Screen.Result) {
                    if (now - lastBoardSyncAt >= 8_000L) {
                        runCatching { syncDeliveryBoard(navigateAfterSync = false) }
                            .onSuccess { lastBoardSyncAt = now }
                            .onFailure {
                                if (hasDeviceAuthorizationRevoked(it)) authorizationError = it
                                hadFailure = true
                                failureMessage = it.message
                            }
                    }
                    if (now - lastSharedSyncAt >= 120_000L) {
                        runCatching { syncSharedData() }
                            .onSuccess { lastSharedSyncAt = now }
                            .onFailure {
                                hadFailure = true
                                failureMessage = it.message
                            }
                    }
                } else if (now - lastSlotsRefreshAt >= 15_000L) {
                    runCatching { updateDriverSlots() }
                        .onSuccess { lastSlotsRefreshAt = now }
                        .onFailure {
                            if (hasDeviceAuthorizationRevoked(it)) authorizationError = it
                            lastSlotsRefreshAt = now
                            auxiliarySyncPending = true
                        }
                }

                if (sharedBoardEnabled && liveMapVisible && deviceIdentity.isEnrolled && now - lastLocationPullAt >= 12_000L) {
                    runCatching { cloudApi.pullDriverLocations() }
                        .onSuccess { rows ->
                            liveLocations = rows
                            lastLocationPullAt = now
                            if (rows.isNotEmpty()) locationSharingStatus = "На карте ${rows.size} активных водителей"
                        }
                        .onFailure { error ->
                            if (hasDeviceAuthorizationRevoked(error)) authorizationError = error
                            lastLocationPullAt = now
                            locationSharingStatus = "Координаты временно недоступны · ${error.message ?: "повторим запрос"}"
                        }
                }

                authorizationError?.let {
                    if (handleDeviceAuthorizationRevoked(it)) return@launch
                }

                if (hadFailure) {
                    cloudStatus = "Нет связи с сервером · повторяем подключение${failureMessage?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}"
                    reconnectDelayMs = (reconnectDelayMs + 2_000L).coerceAtMost(15_000L)
                } else {
                    cloudStatus = when {
                        auxiliarySyncPending -> "Общий список подключен · часть данных обновится позже"
                        !cloudApi.isConfigured -> cloudStatus
                        developerImpersonationActive -> "Инвиз разработчика · общий список синхронизирован"
                        ownsLease -> "Подключено · общий список синхронизирован"
                        else -> "Подключено · выберите рабочее место"
                    }
                    reconnectDelayMs = 3_000L
                }
            }
        }
    }

    private suspend fun resumeExistingDriver(driver: Driver) {
        val resumeEpoch = sharedModeEpoch
        try {
            val hasPreviousLease = deviceIdentity.leaseDriver == driver.number &&
                !deviceIdentity.leaseToken.isNullOrBlank()
            if (hasPreviousLease) {
                val leaseStillValid = cloudApi.heartbeat(driver.number)
                if (!sharedBoardEnabled || resumeEpoch != sharedModeEpoch || tripFinishInProgress) return
                if (!leaseStillValid) {
                    stopLocationSharing(clearRemoteLocation = true)
                    deviceIdentity.leaseToken = null
                    deviceIdentity.leaseDriver = null
                    selectedDriver = null
                    structured = emptyList()
                    undefinedPeople = emptyList()
                    currentScreen = Screen.DriverSelect
                    driverSelectionError = "Предыдущая сессия завершена или срок рабочего места истек. Выберите водителя заново."
                    return
                }
            } else {
                selectedDriver = null
                structured = emptyList()
                undefinedPeople = emptyList()
                currentScreen = Screen.DriverSelect
                return
            }
            if (sharedBoardEnabled && currentScreen == Screen.Result && people.isNotEmpty()) {
                syncDeliveryBoard(allowLegacyMigration = true, navigateAfterSync = false)
                startLocationSharing()
            } else {
                stopLocationSharing(clearRemoteLocation = false)
            }
        } catch (e: Exception) {
            if (handleDeviceAuthorizationRevoked(e)) return
            val stillOwnsLocalLease = deviceIdentity.leaseDriver == driver.number &&
                !deviceIdentity.leaseToken.isNullOrBlank()
            val accessRevoked = e.message.orEmpty().contains("не авторизовано", ignoreCase = true) ||
                e.message.orEmpty().contains("отключено", ignoreCase = true)
            if (stillOwnsLocalLease && !accessRevoked) {
                cloudStatus = "Нет связи · список ожидает проверки"
                driverSelectionError = e.message ?: "Не удалось проверить водительскую сессию"
            } else {
                selectedDriver = null
                structured = emptyList()
                undefinedPeople = emptyList()
                currentScreen = Screen.DriverSelect
                driverSelectionError = e.message ?: "Не удалось восстановить водительскую сессию"
                deviceIdentity.leaseToken = null
                deviceIdentity.leaseDriver = null
            }
        }
    }

    private suspend fun syncDeliveryBoard(
        allowLegacyMigration: Boolean = false,
        preferServerBoard: Boolean = false,
        navigateAfterSync: Boolean = true
    ) = boardSyncMutex.withLock {
        if (!sharedBoardEnabled || tripFinishInProgress) return@withLock
        val modeEpoch = sharedModeEpoch
        val driverNumber = selectedDriver?.number ?: return@withLock
        if (developerImpersonationActive) {
            val document = cloudApi.developerPullDeliveryBoard()
            if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch || !developerImpersonationActive) return@withLock
            val payload = document.payload as? JSONObject ?: return@withLock
            if (payload.optString("businessDay") != BusinessDayClock.current().toString()) return@withLock

            val knownRevision = cloudRevisionByDocument["delivery_board"]
            val localUpdatedAt = store.lastUpdatedAt()
            val remoteUpdatedAt = payload.optLong("updatedAt", 0L)
            val isFirstSync = knownRevision == null
            val preferRemote = preferServerBoard || store.preferServerBoardOnNextSync()

            if (!preferRemote && (cloudBoardDirty ||
                    (isFirstSync && store.load() != null && localUpdatedAt > remoteUpdatedAt + 500L))) {
                cloudBoardDirty = true
                pushDeliveryBoardLocked(navigateAfterApply = navigateAfterSync)
            } else if (preferRemote || isFirstSync || document.revision > (knownRevision ?: 0L)) {
                if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch || !developerImpersonationActive) return@withLock
                val imported = store.importBoardJson(payload, driverNumber)
                if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch || !developerImpersonationActive) return@withLock
                if (imported) {
                    lastSyncedBoardPayload = JSONObject(payload.toString())
                    cloudRevisionByDocument["delivery_board"] = document.revision
                    cloudBoardDirty = false
                    store.setPreferServerBoardOnNextSync(false)
                    applyImportedBoard(navigate = navigateAfterSync, expectedModeEpoch = modeEpoch)
                    if (navigateAfterSync) currentScreen = Screen.Result
                    stopLocationSharing(clearRemoteLocation = false)
                }
            }
            return@withLock
        }
        if (deviceIdentity.leaseDriver != driverNumber || deviceIdentity.leaseToken.isNullOrBlank()) return@withLock

        val documents = cloudApi.pullDeliveryBoardDocuments()
        if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return@withLock
        val remoteBoard = documents["delivery_board"]
        val remotePayload = remoteBoard?.payload as? JSONObject

        if (remoteBoard == null || remotePayload == null) {
            if (allowLegacyMigration) {
                val legacyPayloads = documents.entries
                    .filter { it.key in listOf("trip:1", "trip:2", "trip:3") }
                    .mapNotNull { it.value.payload as? JSONObject }
                if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return@withLock
                store.importLegacyBoardJson(legacyPayloads, driverNumber)
                if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return@withLock
                applyImportedBoard(navigate = navigateAfterSync, expectedModeEpoch = modeEpoch)
            }
            cloudBoardDirty = true
            pushDeliveryBoardLocked(navigateAfterApply = navigateAfterSync)
            return@withLock
        }

        val remoteDay = remotePayload.optString("businessDay")
        val currentDay = BusinessDayClock.current().toString()
        if (remoteDay != currentDay) {
            cloudBoardDirty = true
            pushDeliveryBoardLocked(navigateAfterApply = navigateAfterSync)
            return@withLock
        }
        lastSyncedBoardPayload = JSONObject(remotePayload.toString())

        val knownRevision = cloudRevisionByDocument["delivery_board"]
        val localUpdatedAt = store.lastUpdatedAt()
        val remoteUpdatedAt = remotePayload.optLong("updatedAt", 0L)
        val isFirstSync = knownRevision == null
        val preferRemote = preferServerBoard || store.preferServerBoardOnNextSync()

        if (!preferRemote && (cloudBoardDirty || (isFirstSync && store.load() != null && localUpdatedAt > remoteUpdatedAt + 500L))) {
            cloudBoardDirty = true
            pushDeliveryBoardLocked(navigateAfterApply = navigateAfterSync)
        } else if (preferRemote || isFirstSync || remoteBoard.revision > (knownRevision ?: 0L)) {
            if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return@withLock
            val imported = store.importBoardJson(remotePayload, driverNumber)
            if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return@withLock
            if (imported) {
                cloudRevisionByDocument["delivery_board"] = remoteBoard.revision
                store.setPreferServerBoardOnNextSync(false)
                applyImportedBoard(navigate = navigateAfterSync, expectedModeEpoch = modeEpoch)
            }
        }
    }

    private suspend fun pushDeliveryBoard(navigateAfterApply: Boolean = true) = boardSyncMutex.withLock {
        pushDeliveryBoardLocked(navigateAfterApply = navigateAfterApply)
    }

    private suspend fun pushDeliveryBoardLocked(navigateAfterApply: Boolean = true) {
        if (!sharedBoardEnabled) return
        val modeEpoch = sharedModeEpoch
        val driverNumber = selectedDriver?.number ?: return
        if (!developerImpersonationActive &&
            (deviceIdentity.leaseDriver != driverNumber || deviceIdentity.leaseToken.isNullOrBlank())) return

        val mutationAtStart = cloudBoardMutationCounter
        val peopleAtStart = people.map { it.copy() }
        val slotModeAtStart = slotMode
        val hadUnsyncedLocalChangesAtPushStart = cloudBoardDirty
        val serverBaselineAtPushStart = lastSyncedBoardPayload?.let { JSONObject(it.toString()) }
        val payload = withContext(Dispatchers.Default) { store.exportBoardJson() }
        if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return
        val result = if (developerImpersonationActive) cloudApi.developerPushDeliveryBoard(payload)
            else cloudApi.pushDeliveryBoard(payload)
        if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return

        if (result.conflict) {
            val authoritative = result.payload ?: run {
                if (developerImpersonationActive) cloudApi.developerPullDeliveryBoard().payload as? JSONObject
                else cloudApi.pullDeliveryBoardDocuments()["delivery_board"]?.payload as? JSONObject
            } ?: throw IllegalStateException("Сервер отклонил устаревшую версию общего списка, но актуальную версию получить не удалось")

            val currentPeople = people.map { it.copy() }
            val currentSlotMode = slotMode
            val hasLocalChangesDuringRequest = currentPeople != peopleAtStart || currentSlotMode != slotModeAtStart
            var skippedRebasedChanges = 0

            if (result.staleSource && serverBaselineAtPushStart != null) {
                val rebased = rebaseConcurrentBoardEdits(
                    baseline = serverBaselineAtPushStart,
                    authoritative = authoritative,
                    peopleNow = currentPeople,
                    slotModeNow = currentSlotMode
                )
                skippedRebasedChanges = rebased.skippedChanges
                if (rebased.appliedChanges > 0) {
                    if (!store.importBoardJson(rebased.payload, driverNumber)) {
                        throw IllegalStateException("Не удалось применить актуальную версию общего списка после конфликта")
                    }
                    if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return
                    applyImportedBoard(navigate = navigateAfterApply, expectedModeEpoch = modeEpoch)

                    val retryMutationAtStart = cloudBoardMutationCounter
                    val retry = if (developerImpersonationActive) cloudApi.developerPushDeliveryBoard(rebased.payload)
                        else cloudApi.pushDeliveryBoard(rebased.payload)
                    if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return
                    if (retry.conflict) {
                        val latest = retry.payload ?: run {
                            if (developerImpersonationActive) cloudApi.developerPullDeliveryBoard().payload as? JSONObject
                            else cloudApi.pullDeliveryBoardDocuments()["delivery_board"]?.payload as? JSONObject
                        } ?: throw IllegalStateException("Общий список повторно изменился во время объединения. Повторите синхронизацию.")
                        if (retryMutationAtStart == cloudBoardMutationCounter && store.importBoardJson(latest, driverNumber)) {
                            lastSyncedBoardPayload = JSONObject(latest.toString())
                            applyImportedBoard(navigate = navigateAfterApply, expectedModeEpoch = modeEpoch)
                            cloudBoardDirty = false
                        } else {
                            cloudBoardDirty = true
                        }
                        cloudRevisionByDocument["delivery_board"] = retry.revision
                        cloudStatus = "Общий список снова изменился на другом устройстве. Загружена последняя версия; проверьте результат синхронизации."
                        errorMessage = "Во время объединения список повторно изменился. Проверьте актуальный список и повторите изменения."
                        store.setPreferServerBoardOnNextSync(false)
                        return
                    }

                    cloudRevisionByDocument["delivery_board"] = retry.revision
                    store.setPreferServerBoardOnNextSync(false)
                    if (retry.payload != null) {
                        lastSyncedBoardPayload = JSONObject(retry.payload.toString())
                        if (retryMutationAtStart == cloudBoardMutationCounter && store.importBoardJson(retry.payload, driverNumber)) {
                            applyImportedBoard(navigate = navigateAfterApply, expectedModeEpoch = modeEpoch)
                        }
                    } else {
                        lastSyncedBoardPayload = JSONObject(rebased.payload.toString())
                    }
                    cloudBoardDirty = retryMutationAtStart != cloudBoardMutationCounter
                    cloudStatus = "Общий список обновлен. Изменения, сделанные во время конфликта, перенесены в актуальную версию."
                } else {
                    if (!store.importBoardJson(authoritative, driverNumber)) {
                        throw IllegalStateException("Не удалось загрузить актуальный общий список после конфликта")
                    }
                    lastSyncedBoardPayload = JSONObject(authoritative.toString())
                    applyImportedBoard(navigate = navigateAfterApply, expectedModeEpoch = modeEpoch)
                    cloudRevisionByDocument["delivery_board"] = result.revision
                    cloudBoardDirty = false
                    store.setPreferServerBoardOnNextSync(false)
                    cloudStatus = "Другой водитель обновил исходный список. Загружена актуальная версия общего списка."
                }
            } else {
                if (!store.importBoardJson(authoritative, driverNumber)) {
                    throw IllegalStateException("Не удалось загрузить актуальный общий список после конфликта")
                }
                if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return
                lastSyncedBoardPayload = JSONObject(authoritative.toString())
                applyImportedBoard(navigate = navigateAfterApply, expectedModeEpoch = modeEpoch)
                cloudRevisionByDocument["delivery_board"] = result.revision
                cloudBoardDirty = false
                store.setPreferServerBoardOnNextSync(false)
                cloudStatus = if (result.reset) {
                    "Разработчик сбросил общий список. Загружено актуальное состояние."
                } else {
                    "Общий список изменился на другом устройстве. Загружена актуальная версия."
                }
            }

            errorMessage = when {
                result.reset && (hadUnsyncedLocalChangesAtPushStart || hasLocalChangesDuringRequest) ->
                    "Общий список был сброшен разработчиком во время синхронизации. Старые изменения не отправлены. Проверьте актуальный список."
                result.staleSource && serverBaselineAtPushStart == null ->
                    "Исходный список на сервере изменился. Не удалось объединить локальные изменения без предыдущей версии; загружена актуальная серверный список. Проверьте его перед продолжением."
                skippedRebasedChanges > 0 ->
                    "Общий исходный список изменился. Часть локальных изменений относилась к удаленным из нового списка записям и не переносилась. Проверьте актуальный список."
                else -> null
            }
            return
        }

        cloudRevisionByDocument["delivery_board"] = result.revision
        store.setPreferServerBoardOnNextSync(false)
        val serverPayload = result.payload
        if (serverPayload != null && mutationAtStart == cloudBoardMutationCounter) {
            lastSyncedBoardPayload = JSONObject(serverPayload.toString())
            val imported = store.importBoardJson(serverPayload, driverNumber)
            if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return
            if (imported) applyImportedBoard(navigate = navigateAfterApply, expectedModeEpoch = modeEpoch)
            cloudBoardDirty = false
        } else {
            cloudBoardDirty = true
        }
    }

    private data class BoardRebaseResult(
        val payload: JSONObject,
        val appliedChanges: Int,
        val skippedChanges: Int
    )

    private fun rebaseConcurrentBoardEdits(
        baseline: JSONObject,
        authoritative: JSONObject,
        peopleNow: List<Person>,
        slotModeNow: SlotMode
    ): BoardRebaseResult {
        val next = JSONObject(authoritative.toString())
        val remoteArray = next.optJSONArray("people") ?: JSONArray()
        val remotePeople = linkedMapOf<String, JSONObject>()
        for (index in 0 until remoteArray.length()) {
            val item = remoteArray.optJSONObject(index) ?: continue
            val id = item.optString("id")
            if (id.isNotBlank()) remotePeople[id] = JSONObject(item.toString())
        }

        val startPeopleArray = baseline.optJSONArray("people") ?: JSONArray()
        val baselinePeople = mutableListOf<Person>()
        for (index in 0 until startPeopleArray.length()) {
            val item = startPeopleArray.optJSONObject(index) ?: continue
            val id = item.optString("id")
            if (id.isBlank()) continue
            baselinePeople += Person(
                id = id,
                name = if (item.isNull("name")) null else item.optString("name"),
                address = item.optString("address"),
                district = if (item.isNull("district")) null else item.optString("district"),
                role = if (item.isNull("role")) null else item.optString("role"),
                timeGroup = item.optString("timeGroup", "23:00"),
                raw = item.optString("raw"),
                isDelivered = item.optBoolean("isDelivered"),
                assignedDriver = if (item.isNull("assignedDriver")) null else item.optInt("assignedDriver"),
                orderIndex = item.optInt("orderIndex"),
                syncUpdatedAt = item.optLong("syncUpdatedAt", baseline.optLong("updatedAt", 0L))
            )
        }
        val startById = baselinePeople.associateBy { it.id }
        val nowById = peopleNow.associateBy { it.id }
        val nowStamp = maxOf(
            System.currentTimeMillis(),
            next.optLong("updatedAt", 0L) + 1L,
            remotePeople.values.maxOfOrNull { it.optLong("syncUpdatedAt", 0L) + 1L } ?: 0L
        )
        var applied = 0
        var skipped = 0

        for (person in peopleNow) {
            val baselinePerson = startById[person.id]
            val remotePerson = remotePeople[person.id]
            if (baselinePerson == null) {
                if (remotePerson == null) {
                    remotePeople[person.id] = person.toBoardJson(nowStamp + applied)
                    applied++
                }
                continue
            }
            if (person == baselinePerson) continue
            if (remotePerson == null) {
                skipped++
                continue
            }

            var rowChanged = false
            if (person.name != baselinePerson.name) { remotePerson.put("name", person.name); rowChanged = true }
            if (person.address != baselinePerson.address) { remotePerson.put("address", person.address); rowChanged = true }
            if (person.district != baselinePerson.district) { remotePerson.put("district", person.district); rowChanged = true }
            if (person.role != baselinePerson.role) { remotePerson.put("role", person.role); rowChanged = true }
            if (person.timeGroup != baselinePerson.timeGroup) { remotePerson.put("timeGroup", person.timeGroup); rowChanged = true }
            if (person.raw != baselinePerson.raw) { remotePerson.put("raw", person.raw); rowChanged = true }
            if (person.isDelivered != baselinePerson.isDelivered) { remotePerson.put("isDelivered", person.isDelivered); rowChanged = true }
            if (person.assignedDriver != baselinePerson.assignedDriver) { remotePerson.put("assignedDriver", person.assignedDriver); rowChanged = true }
            if (person.orderIndex != baselinePerson.orderIndex) { remotePerson.put("orderIndex", person.orderIndex); rowChanged = true }
            if (rowChanged) {
                val previousStamp = remotePerson.optLong("syncUpdatedAt", 0L)
                remotePerson.put("syncUpdatedAt", maxOf(nowStamp + applied, previousStamp + 1L))
                applied++
            }
        }

        val deletedIds = startById.keys - nowById.keys
        val tombstones = linkedMapOf<String, Long>()
        val remoteTombstones = next.optJSONArray("tombstones") ?: JSONArray()
        for (index in 0 until remoteTombstones.length()) {
            val item = remoteTombstones.optJSONObject(index) ?: continue
            val id = item.optString("id")
            if (id.isNotBlank()) tombstones[id] = maxOf(tombstones[id] ?: 0L, item.optLong("deletedAt", 0L))
        }
        for (id in deletedIds) {
            if (remotePeople.remove(id) != null) {
                tombstones[id] = maxOf(nowStamp + applied, (tombstones[id] ?: 0L) + 1L)
                applied++
            }
        }

        val mergedPeople = JSONArray()
        remotePeople.values.forEach { mergedPeople.put(it) }
        val mergedTombstones = JSONArray()
        tombstones.forEach { (id, deletedAt) ->
            mergedTombstones.put(JSONObject().put("id", id).put("deletedAt", deletedAt))
        }
        next.put("people", mergedPeople)
            .put("tombstones", mergedTombstones)
            .put("updatedAt", nowStamp + applied)

        val baselineSlotMode = runCatching {
            SlotMode.valueOf(baseline.optString("slotMode", SlotMode.AUTO.name))
        }.getOrDefault(SlotMode.AUTO)
        if (slotModeNow != baselineSlotMode) {
            next.put("slotMode", slotModeNow.name)
                .put("slotModeUpdatedAt", maxOf(nowStamp + applied + 1L, next.optLong("slotModeUpdatedAt", 0L) + 1L))
            applied++
        }
        return BoardRebaseResult(next, applied, skipped)
    }

    private fun Person.toBoardJson(updatedAt: Long): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("address", address)
        put("district", district)
        put("role", role)
        put("timeGroup", timeGroup)
        put("raw", raw)
        put("isDelivered", isDelivered)
        put("assignedDriver", assignedDriver)
        put("orderIndex", orderIndex)
        put("syncUpdatedAt", updatedAt)
    }

    private suspend fun applyImportedBoard(
        navigate: Boolean = true,
        expectedModeEpoch: Long? = null
    ) {
        if (!sharedBoardEnabled || (expectedModeEpoch != null && expectedModeEpoch != sharedModeEpoch)) return
        val session = store.load() ?: run {
            people = emptyList()
            structured = emptyList()
            undefinedPeople = emptyList()
            lastCloudBoardPeopleSnapshot = emptyList()
            lastCloudBoardSlotModeSnapshot = slotMode
            if (navigate && selectedDriver != null) currentScreen = Screen.InputList
            if (navigate) stopLocationSharing(clearRemoteLocation = sharedBoardEnabled)
            return
        }
        if (!sharedBoardEnabled || (expectedModeEpoch != null && expectedModeEpoch != sharedModeEpoch)) return
        inputText = session.inputText
        people = session.people
        slotMode = session.slotMode
        lastCloudBoardPeopleSnapshot = people.toList()
        lastCloudBoardSlotModeSnapshot = slotMode
        employeeBaseCount = withContext(Dispatchers.Default) { employeeStore.count() }
        if (people.isNotEmpty()) {
            val applyEpoch = expectedModeEpoch ?: sharedModeEpoch
            val rebuilt = withContext(Dispatchers.Default) {
                ListProcessor.buildStructuredOutput(people, selectedDriver ?: Driver.ONE, slotMode) to
                    ListProcessor.getUndefined(people)
            }
            if (!sharedBoardEnabled || applyEpoch != sharedModeEpoch) return
            structured = rebuilt.first
            undefinedPeople = rebuilt.second
            if (navigate) {
                currentScreen = Screen.Result
                if (developerImpersonationActive) stopLocationSharing(clearRemoteLocation = false)
                else startLocationSharing()
            }
        } else if (selectedDriver != null) {
            structured = emptyList()
            undefinedPeople = emptyList()
            if (navigate) {
                currentScreen = Screen.InputList
                stopLocationSharing(clearRemoteLocation = sharedBoardEnabled)
            }
        }
    }
    private suspend fun syncSharedData() = sharedSyncMutex.withLock {
        if (!sharedBoardEnabled || (tripFinishInProgress && !developerImpersonationActive)) return@withLock
        val modeEpoch = sharedModeEpoch
        if (developerImpersonationActive) {
            val remote = cloudApi.developerPullSharedDocuments()
            if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch || !developerImpersonationActive) return@withLock
            remote["employees"]?.payload?.let { (it as? JSONArray)?.let(employeeStore::mergeSyncJson) }
            remote["stats"]?.payload?.let { (it as? JSONArray)?.let {
                deliveryStatsStore.mergeSyncJson(it)
                statisticsRevision++
            } }
            if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch || !developerImpersonationActive) return@withLock
            cloudApi.developerPushSharedDocuments(
                employeeStore.exportSyncJson(),
                deliveryStatsStore.exportSyncJson()
            )
            employeeBaseCount = employeeStore.count()
            return@withLock
        }
        val driverNumber = selectedDriver?.number ?: return@withLock
        if (deviceIdentity.leaseDriver != driverNumber || deviceIdentity.leaseToken.isNullOrBlank()) return@withLock
        val remote = cloudApi.pullDocuments()
        if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return@withLock

        remote["employees"]?.payload?.let { payload ->
            (payload as? JSONArray)?.let { employeeStore.mergeSyncJson(it) }
        }
        remote["stats"]?.payload?.let { payload ->
            (payload as? JSONArray)?.let {
                deliveryStatsStore.mergeSyncJson(it)
                statisticsRevision++
            }
        }
        if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return@withLock
        val employeePayload = employeeStore.exportSyncJson()
        val statsPayload = deliveryStatsStore.exportSyncJson()
        employeeBaseCount = employeeStore.count()
        cloudApi.pushDocument("employees", employeePayload)
        if (!sharedBoardEnabled || modeEpoch != sharedModeEpoch) return@withLock
        cloudApi.pushDocument("stats", statsPayload)
    }


    private suspend fun updateDriverSlots() {
        if (!sharedBoardEnabled) {
            slotStatuses = emptyList()
            return
        }
        val requestEpoch = sharedModeEpoch
        val statuses = cloudApi.getSlots()
        if (!sharedBoardEnabled || requestEpoch != sharedModeEpoch) {
            slotStatuses = emptyList()
            return
        }
        slotStatuses = statuses
    }

    private fun closeShiftAtBoundary() {
        stopLocationSharing(clearRemoteLocation = sharedBoardEnabled)
        val driver = selectedDriver?.number
        if (sharedBoardEnabled && driver != null && cloudApi.isConfigured) {
            viewModelScope.launch {
                runCatching { cloudApi.releaseDriver(driver) }
                deviceIdentity.leaseToken = null
                deviceIdentity.leaseDriver = null
            }
        } else {
            deviceIdentity.leaseToken = null
            deviceIdentity.leaseDriver = null
        }
        selectedDriver = null
        people = emptyList()
        structured = emptyList()
        undefinedPeople = emptyList()
        inputText = ""
        errorMessage = null
        slotMode = SlotMode.AUTO
        store.clear()
        store.setActiveSessionMode(shared = sharedBoardEnabled)
        if (!sharedBoardEnabled) store.setPersonalPlanningSlotMode(SlotMode.AUTO)
        currentScreen = Screen.DriverSelect
        driverSelectionError = "Предыдущая смена автоматически закрыта в 07:00. Можно начинать новый развоз."
        if (sharedBoardEnabled) viewModelScope.launch { runCatching { updateDriverSlots() } }
    }

    private fun scheduleCloudSharedSync() {
        if (!sharedBoardEnabled || !cloudApi.isConfigured) return
        val driverNumber = selectedDriver?.number ?: return
        if (!developerImpersonationActive &&
            (deviceIdentity.leaseDriver != driverNumber || deviceIdentity.leaseToken.isNullOrBlank())) return
        cloudSharedSyncJob?.cancel()
        cloudSharedSyncJob = viewModelScope.launch {
            delay(1_200)
            runCatching { syncSharedData() }
                .onFailure {
                    if (!handleDeviceAuthorizationRevoked(it)) {
                        cloudStatus = "Общий список подключен · список будет синхронизирован позже"
                    }
                }
        }
    }

    private fun scheduleCloudBoardPush() {
        if (!sharedBoardEnabled || !cloudApi.isConfigured || selectedDriver == null ||
            (!developerImpersonationActive && deviceIdentity.leaseToken.isNullOrBlank())) return
        cloudSyncJob?.cancel()
        cloudSyncJob = viewModelScope.launch {
            delay(450)
            runCatching { pushDeliveryBoard() }
                .onFailure {
                    if (!handleDeviceAuthorizationRevoked(it)) {
                        cloudStatus = "Нет связи · изменения сохранены на устройстве и отправятся позже"
                    }
                }
        }
    }

    fun openDeveloperMode() {
        developerError = null
        developerMessage = null
        developerInviteCode = null
        val savedToken = deviceIdentity.adminToken
        if (savedToken.isNullOrBlank()) {
            developerLoginVisible = true
            return
        }
        if (developerLoading) return
        developerLoading = true
        viewModelScope.launch {
            try {
                developerOverview = cloudApi.getAdminOverview()
                developerPanelVisible = true
                developerLoginVisible = false
            } catch (e: Exception) {
                if (deviceIdentity.adminToken.isNullOrBlank()) {
                    handleDeveloperSessionRevoked()
                    developerLoginVisible = true
                } else {
                    developerPanelVisible = true
                    developerError = "Не удалось проверить сервер: ${e.message ?: "нет соединения"}"
                }
            } finally {
                developerLoading = false
            }
        }
    }

    fun closeDeveloperPanel() {
        developerPanelVisible = false
        developerError = null
        developerMessage = null
    }

    fun developerLogin(login: String, password: String) {
        if (developerLoading) return
        developerLoading = true
        developerError = null
        viewModelScope.launch {
            try {
                cloudApi.developerLogin(login, password)
                developerLoginVisible = false
                developerPanelVisible = true
                developerOverview = cloudApi.getAdminOverview()
            } catch (e: Exception) {
                developerError = e.message ?: "Не удалось войти"
            } finally {
                developerLoading = false
            }
        }
    }

    private fun handleDeveloperSessionRevoked() {
        if (!deviceIdentity.adminToken.isNullOrBlank()) return
        developerInvisibleEnabled = false
        if (developerImpersonationActive) exitDeveloperImpersonation()
        developerPanelVisible = false
        developerLoginVisible = false
        developerOverview = null
        developerInviteCode = null
        developerError = null
        developerMessage = null
        cloudStatus = "Режим разработчика перенесён на другое устройство. Это устройство продолжает работать в обычном режиме."
    }

    fun refreshDeveloperOverview(silent: Boolean = false) {
        if (developerLoading) return
        if (!silent) developerLoading = true
        viewModelScope.launch {
            try {
                developerOverview = cloudApi.getAdminOverview()
                if (!silent) developerError = null
            } catch (e: Exception) {
                if (deviceIdentity.adminToken.isNullOrBlank()) {
                    handleDeveloperSessionRevoked()
                } else if (!silent) {
                    developerError = e.message ?: "Не удалось загрузить состояние сервера"
                }
            } finally {
                if (!silent) developerLoading = false
            }
        }
    }

    fun runDeveloperAction(action: String, parameters: JSONObject = JSONObject()) {
        if (developerLoading) return
        developerLoading = true
        developerError = null
        viewModelScope.launch {
            try {
                val result = cloudApi.developerAction(action, parameters)
                developerMessage = when (action) {
                    "create_invite" -> "Одноразовый код создан · действует 24 часа"
                    "set_shared_board_enabled" -> result.optString("message").takeIf { it.isNotBlank() } ?: "Режим общего списка изменен"
                    else -> result.optString("message").takeIf { it.isNotBlank() } ?: "Операция выполнена"
                }
                if (action == "create_invite") developerInviteCode = result.optString("invite_code").takeIf { it.isNotBlank() }
                if (action == "set_shared_board_enabled") {
                    applySharedBoardMode(result.optBoolean("shared_board_enabled", parameters.optBoolean("enabled", true)), fromServer = false)
                }
                if (action == "clear_employee_database") {
                    sharedEmployeeStore.applyRemoteResetMarker(result.optLong("reset_at"))
                    employeeBaseCount = employeeStore.count()
                }
                if (action == "clear_shared_statistics") {
                    deliveryStatsStore.applySharedResetMarker(result.optLong("reset_at"))
                    statisticsRevision++
                }
                if (action == "clear_delivery_board") {
                    cloudSyncJob?.cancel()
                    cloudSharedSyncJob?.cancel()
                    cloudBoardMutationCounter++
                    cloudBoardDirty = false
                    people = emptyList()
                    structured = emptyList()
                    undefinedPeople = emptyList()
                    inputText = ""
                    errorMessage = null
                    slotMode = SlotMode.AUTO
                    lastCloudBoardPeopleSnapshot = emptyList()
                    lastCloudBoardSlotModeSnapshot = SlotMode.AUTO
                    cloudRevisionByDocument.remove("delivery_board")
                    lastSyncedBoardPayload = null
                    if (selectedDriver != null && deviceIdentity.leaseDriver == selectedDriver?.number && !deviceIdentity.leaseToken.isNullOrBlank()) {
                        stopLocationSharing(clearRemoteLocation = true)
                        store.clear()
                        currentScreen = Screen.InputList
                        runCatching { syncDeliveryBoard() }
                            .onFailure { cloudStatus = "Список очищен · ожидаем синхронизацию: ${it.message ?: "нет связи"}" }
                    } else {
                        stopLocationSharing(clearRemoteLocation = true)
                        store.clear()
                        currentScreen = Screen.DriverSelect
                    }
                }
                if (action == "force_release") {
                    val number = parameters.optInt("driver_number")
                    if (developerImpersonationActive && selectedDriver?.number == number) exitDeveloperImpersonation()
                    if (selectedDriver?.number == number) {
                        stopLocationSharing(clearRemoteLocation = false)
                        selectedDriver = null
                        people = emptyList()
                        structured = emptyList()
                        undefinedPeople = emptyList()
                        inputText = ""
                        isCorrectingSharedList = false
                        correctionPreviousInput = null
                        store.setCorrectionState(false)
                        store.clear()
                        deviceIdentity.leaseToken = null
                        deviceIdentity.leaseDriver = null
                        currentScreen = Screen.DriverSelect
                    }
                }
                if (action == "reset_all_sessions" && developerImpersonationActive) exitDeveloperImpersonation()
                if (action == "reset_all_sessions" ||
                    (action == "disable_device" && parameters.optString("device_id") == deviceIdentity.deviceId)) {
                    stopLocationSharing(clearRemoteLocation = false)
                    selectedDriver = null
                    people = emptyList()
                    structured = emptyList()
                    undefinedPeople = emptyList()
                    inputText = ""
                    store.clear()
                    deviceIdentity.leaseToken = null
                    deviceIdentity.leaseDriver = null
                    currentScreen = Screen.DriverSelect
                    if (action == "disable_device") {
                        driverSelectionError = "Это устройство отключено от группы разработчиком."
                    }
                }
                developerOverview = cloudApi.getAdminOverview()
                updateDriverSlots()
            } catch (e: Exception) {
                if (deviceIdentity.adminToken.isNullOrBlank()) {
                    handleDeveloperSessionRevoked()
                } else {
                    developerError = e.message ?: "Операция не выполнена"
                }
            } finally {
                developerLoading = false
            }
        }
    }

    fun setPersonalSharedBoardEnabled(enabled: Boolean) {
        if (sharedBoardEnabled == enabled) return
        val previousLeaseDriver = deviceIdentity.leaseDriver
        if (!enabled) {
            stopLocationSharing(clearRemoteLocation = true)
        }
        applySharedBoardMode(enabled, fromServer = false)

        if (!enabled) {
            slotStatuses = emptyList()
            liveLocations = emptyList()
            if (previousLeaseDriver != null && cloudApi.isConfigured && deviceIdentity.isEnrolled) {
                viewModelScope.launch {
                    runCatching { cloudApi.releaseDriver(previousLeaseDriver) }
                        .onFailure {
                            cloudStatus = "Локальный режим включен · освобождение прежнего места повторится после восстановления связи"
                        }
                }
            }
            cloudStatus = "Подключено · локальный список"
        } else {
            cloudStatus = "Общий список включен · выберите свободное рабочее место"
            if (cloudApi.isConfigured && deviceIdentity.isEnrolled) startCloudLifecycle()
            else if (cloudApi.isConfigured) showEnrollmentDialog = true
            viewModelScope.launch { runCatching { updateDriverSlots() } }
        }
    }

    private fun applySharedBoardMode(enabled: Boolean, fromServer: Boolean) {
        if (!enabled) {
            developerInvisibleEnabled = false
            if (developerImpersonationActive) exitDeveloperImpersonation()
            if (isCorrectingSharedList) {
                isCorrectingSharedList = false
                correctionPreviousInput = null
                store.setCorrectionState(false)
            }
            liveMapVisible = false
        }
        if (sharedBoardEnabled == enabled) {
            store.setSharedBoardEnabled(enabled)
            refreshEmployeeStoreForMode()
            if (enabled) refreshSharedEmployeeBaseFromServer()
            return
        }

        sharedModeEpoch++
        val selectedModeBeforeSwitch = slotMode
        cloudSyncJob?.cancel()
        cloudSharedSyncJob?.cancel()
        cloudBoardDirty = false
        cloudRevisionByDocument.remove("delivery_board")
        lastSyncedBoardPayload = null

        if (enabled) {
            store.backupLocalBoard(force = true)
            sharedBoardEnabled = true
            store.setSharedBoardEnabled(true)
            store.setPreferServerBoardOnNextSync(true)
            store.setSharedTripFinishedSinceLastModeSwitch(false)

            selectedDriver = null
            inputText = ""
            people = emptyList()
            structured = emptyList()
            undefinedPeople = emptyList()
            errorMessage = null
            slotMode = selectedModeBeforeSwitch

            store.clear()
            store.save(
                screen = Screen.DriverSelect.name(),
                driverNumber = null,
                inputText = "",
                people = emptyList(),
                slotMode = slotMode,
                trackDeletions = false
            )
            store.setActiveSessionMode(shared = true)
            currentScreen = Screen.DriverSelect
            lastCloudBoardPeopleSnapshot = emptyList()
            lastCloudBoardSlotModeSnapshot = slotMode
            slotStatuses = emptyList()
            liveLocations = emptyList()
            cloudStatus = "Общий список включен · синхронизация после выбора водителя"
        } else {
            if (fromServer) stopLocationSharing(clearRemoteLocation = true)
            val wasPlanning = currentScreen == Screen.DriverSelect || currentScreen == Screen.Help
            val activeSessionWasShared = store.activeSessionMode() == "shared"
            val sharedTripFinished = store.sharedTripFinishedSinceLastModeSwitch()

            val restoredPersonal = if (wasPlanning && activeSessionWasShared && sharedTripFinished) {
                store.clearLocalBoardBackup()
                false
            } else {
                store.restoreLocalBoard()
            }
            val localSession = if (restoredPersonal) store.load() else null

            sharedBoardEnabled = false
            store.setSharedBoardEnabled(false)
            store.setPreferServerBoardOnNextSync(false)

            selectedDriver = null
            errorMessage = null
            inputText = localSession?.inputText.orEmpty()
            people = localSession?.people.orEmpty()
            structured = emptyList()
            undefinedPeople = emptyList()
            slotMode = selectedModeBeforeSwitch

            store.clear()
            store.save(
                screen = Screen.DriverSelect.name(),
                driverNumber = localSession?.driverNumber,
                inputText = inputText,
                people = people,
                slotMode = slotMode,
                trackDeletions = false
            )
            store.setActiveSessionMode(shared = false)
            store.setPersonalPlanningSlotMode(slotMode)
            store.setSharedTripFinishedSinceLastModeSwitch(false)

            if (people.isNotEmpty()) rebuildStructured()
            currentScreen = if (wasPlanning) Screen.DriverSelect
                else if (people.isNotEmpty()) Screen.Result
                else Screen.DriverSelect

            slotStatuses = emptyList()
            liveLocations = emptyList()
            lastCloudBoardPeopleSnapshot = emptyList()
            lastCloudBoardSlotModeSnapshot = slotMode
            cloudStatus = "Локальный список · общий список выключен"
        }

        refreshEmployeeStoreForMode()
        if (enabled) refreshSharedEmployeeBaseFromServer()
        if (!fromServer) {
            developerMessage = if (enabled) "Общий список включен на этом устройстве"
            else "Локальный список включен"
        }
    }

    fun logoutDeveloper() {
        developerInvisibleEnabled = false
        if (developerImpersonationActive) exitDeveloperImpersonation()
        developerPanelVisible = false
        developerOverview = null
        developerMessage = null
        developerInviteCode = null
        developerError = null
        viewModelScope.launch { cloudApi.logoutDeveloper() }
    }

    fun dismissDeveloperLogin() {
        developerLoginVisible = false
        developerError = null
    }

    fun dismissDeveloperError() {
        developerError = null
    }

    fun dismissDeveloperMessage() {
        developerError = null
        developerMessage = null
    }

    fun clearEnrollmentError() {
        enrollmentError = null
    }

    fun clearDriverSelectionError() {
        driverSelectionError = null
    }

    fun clearErrorMessage() {
        errorMessage = null
    }

    fun updateSlotMode(mode: SlotMode) {
        if (slotMode == mode) return
        slotMode = mode
        if (!sharedBoardEnabled) store.setPersonalPlanningSlotMode(mode)
        if (people.isNotEmpty()) {
            rebuildStructured()
        }
        persist()
    }

    fun updateSlotUntil23(enabled: Boolean) {
        updateSlotMode(if (enabled) SlotMode.UNTIL_23 else SlotMode.AUTO)
    }

    fun updateSlotUntil01(enabled: Boolean) {
        updateSlotMode(if (enabled) SlotMode.UNTIL_01 else SlotMode.AUTO)
    }

    fun updateInput(text: String) {
        inputText = text
        persist()
    }

    fun processList() {
        if (inputText.trim().length < 20) {
            errorMessage = "Слишком короткий текст. Пришли полный список."
            return
        }
        errorMessage = null
        if (isCorrectingSharedList) {
            processCorrectedSharedList(inputText)
            return
        }
        currentScreen = Screen.Processing
        viewModelScope.launch {
            delay(1200)
            try {
                val sourceText = inputText
                val parsed = ListProcessor.parseInput(sourceText, slotMode)
                if (parsed.isEmpty()) {
                    errorMessage = "Не удалось распознать ни одного человека. Проверьте формат списка."
                    currentScreen = Screen.InputList
                    persist()
                    return@launch
                }

                val currentDriverNumber = selectedDriver?.number
                var sourceAcceptedForStats = false
                val importedForBoard = ListProcessor.initializeOrderIndices(parsed)
                val hasNight = importedForBoard.any { it.timeGroup in listOf("00:00", "01:00") }
                val proposedSlotMode = if (hasNight) SlotMode.UNTIL_01 else slotMode

                if (sharedBoardEnabled) {
                    if (!cloudApi.isConfigured || currentDriverNumber == null ||
                        deviceIdentity.leaseDriver != currentDriverNumber || deviceIdentity.leaseToken.isNullOrBlank()) {
                        errorMessage = "Для создания общего списка требуется активное подключение. Проверьте рабочее место или выключите режим локального списка."
                        currentScreen = Screen.InputList
                        persist()
                        return@launch
                    }

                    val normalizedSource = sourceText.replace("\r\n", "\n").trim()
                        .lines().joinToString("\n") { it.trim() }
                    val hash = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(normalizedSource.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
                    val sourcePayload = JSONObject().put("businessDay", BusinessDayClock.current().toString())
                        .put("sourceText", sourceText).put("peopleCount", importedForBoard.size)
                    val boardPayload = store.exportBoardJson(importedForBoard, sourceText, proposedSlotMode)

                    val submission = try {
                        cloudApi.submitOriginalList(currentDriverNumber, sourcePayload, hash, boardPayload)
                    } catch (uploadError: Exception) {
                        errorMessage = "Не удалось подтвердить исходный список на сервере: ${uploadError.message ?: "нет связи"}. Черновик сохранен — повторите обработку после восстановления соединения."
                        currentScreen = Screen.InputList
                        persist()
                        return@launch
                    }

                    val status = submission.optString("status")
                    val authoritative = submission.optJSONObject("board_payload")
                        ?: runCatching { cloudApi.pullDeliveryBoardDocuments()["delivery_board"]?.payload as? JSONObject }.getOrNull()

                    if (status == "conflict") {
                        if (authoritative != null && store.importBoardJson(authoritative, currentDriverNumber)) {
                            lastSyncedBoardPayload = JSONObject(authoritative.toString())
                            cloudRevisionByDocument["delivery_board"] = submission.optLong("board_revision", submission.optLong("revision"))
                            cloudBoardDirty = false
                            applyImportedBoard()
                            currentScreen = Screen.Result
                            cloudStatus = "За сегодня уже создан общий список. Загружена актуальная версия."
                            persist()
                        } else {
                            errorMessage = submission.optString("error", "За сегодня уже принят другой исходный список. Общий список не изменен.")
                            currentScreen = Screen.InputList
                            persist()
                        }
                        return@launch
                    }

                    if (status !in setOf("accepted", "duplicate")) {
                        throw IllegalStateException(submission.optString("error", "Сервер не подтвердил создание общего списка"))
                    }
                    if (authoritative == null || !store.importBoardJson(authoritative, currentDriverNumber)) {
                        throw IllegalStateException("Сервер принял запрос, но не вернул актуальный общий список. Повторите обработку.")
                    }

                    sourceAcceptedForStats = true
                    cloudRevisionByDocument["delivery_board"] = submission.optLong("board_revision", submission.optLong("revision"))
                    lastSyncedBoardPayload = JSONObject(authoritative.toString())
                    cloudBoardDirty = false
                    people = store.load()?.people ?: importedForBoard
                    slotMode = store.load()?.slotMode ?: proposedSlotMode
                    lastCloudBoardPeopleSnapshot = people.toList()
                    lastCloudBoardSlotModeSnapshot = slotMode
                } else {
                    people = importedForBoard
                    slotMode = proposedSlotMode
                }

                employeeStore.recordPeople(people)
                employeeBaseCount = employeeStore.count()
                rebuildStructured()
                val driverStatsStructure = ListProcessor.buildStructuredOutput(
                    people,
                    selectedDriver ?: Driver.ONE,
                    slotMode
                )

                if (!sharedBoardEnabled || sourceAcceptedForStats) {
                    recordDeliveryStatsSafely(sourceText, people, driverStatsStructure)
                }
                currentScreen = Screen.Result
                persist()
                if (sharedBoardEnabled) startLocationSharing()
                scheduleCloudSharedSync()
            } catch (e: Exception) {
                errorMessage = "Не удалось сформировать развоз: ${e.message ?: e.javaClass.simpleName}"
                currentScreen = Screen.InputList
                persist()
            }
        }
    }

    private fun rebuildStructured() {
        val drv = selectedDriver ?: Driver.ONE
        structured = ListProcessor.buildStructuredOutput(people, drv, slotMode)
        undefinedPeople = ListProcessor.getUndefined(people)
    }

    fun toggleDelivered(personId: String) {
        people = people.map {
            if (it.id == personId) it.copy(isDelivered = !it.isDelivered, syncUpdatedAt = System.currentTimeMillis()) else it
        }
        rebuildStructured()
        persist()
    }

    fun movePersonToDriver(personId: String, targetDriver: Driver) {
        people = people.map {
            if (it.id == personId) {
                it.copy(assignedDriver = targetDriver.number, syncUpdatedAt = System.currentTimeMillis())
            } else it
        }
        rebuildStructured()
        persist()
    }

    fun movePersonToDistrict(personId: String, district: String) {
        people = people.map {
            if (it.id == personId) it.copy(district = district, syncUpdatedAt = System.currentTimeMillis()) else it
        }
        rebuildStructured()
        persist()
    }

    fun movePersonToTimeSlot(personId: String, timeSlot: String) {
        people = people.map {
            if (it.id == personId) it.copy(timeGroup = timeSlot, syncUpdatedAt = System.currentTimeMillis()) else it
        }
        rebuildStructured()
        persist()
    }

    fun updatePerson(
        personId: String,
        name: String?,
        address: String,
        district: String?,
        role: String?,
        timeGroup: String
    ) {
        val clampedTime = ListProcessor.clampSlotToAllowed(
            timeGroup,
            slotMode,
            people.map { it.timeGroup }
        )
        val resolvedDistrict = district?.takeIf { it.isNotBlank() }
            ?: ListProcessor.findDistrict(address)
        people = people.map {
            if (it.id == personId) {
                it.copy(
                    name = name?.takeIf { n -> n.isNotBlank() }?.replaceFirstChar { it.titlecase(java.util.Locale("ru")) },
                    address = address.trim().replaceFirstChar { it.titlecase(java.util.Locale("ru")) },
                    district = resolvedDistrict,
                    role = role?.takeIf { r -> r.isNotBlank() },
                    timeGroup = clampedTime,
                    syncUpdatedAt = System.currentTimeMillis()
                )
            } else it
        }
        people.find { it.id == personId }?.let { employeeStore.recordPeople(listOf(it)) }
        employeeBaseCount = employeeStore.count()
        rebuildStructured()
        persist()
        scheduleCloudSharedSync()
    }

    fun addPerson(
        name: String?,
        address: String,
        district: String?,
        role: String?,
        timeGroup: String
    ) {
        val addr = address.trim()
        if (addr.isBlank()) return
        val clampedTime = ListProcessor.clampSlotToAllowed(
            timeGroup,
            slotMode,
            people.map { it.timeGroup }
        )
        val resolvedDistrict = district?.takeIf { it.isNotBlank() }
            ?: ListProcessor.findDistrict(addr)
        val person = Person(
            id = java.util.UUID.randomUUID().toString(),
            name = name?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.titlecase(java.util.Locale("ru")) },
            address = addr.replaceFirstChar { it.titlecase(java.util.Locale("ru")) },
            district = resolvedDistrict,
            role = role?.takeIf { it.isNotBlank() },
            timeGroup = clampedTime,
            raw = listOfNotNull(name?.takeIf { it.isNotBlank() }, addr).joinToString(" - "),
            assignedDriver = selectedDriver?.number,
            orderIndex = (people.maxOfOrNull { it.orderIndex } ?: -1) + 1
        )
        people = people + person
        employeeStore.recordPeople(listOf(person))
        employeeBaseCount = employeeStore.count()
        rebuildStructured()
        persist()
        scheduleCloudSharedSync()
    }

    fun reorderPerson(personId: String, direction: Int) {
        val person = people.find { it.id == personId } ?: return
        val group = people
            .filter { it.district == person.district && it.timeGroup == person.timeGroup }
            .sortedBy { it.orderIndex }
        val idx = group.indexOfFirst { it.id == personId }
        if (idx < 0) return
        val targetIdx = idx + direction
        if (targetIdx < 0 || targetIdx >= group.size) return

        val reordered = group.toMutableList()
        val moved = reordered.removeAt(idx)
        reordered.add(targetIdx, moved)
        val newIndexes = reordered.mapIndexed { index, item -> item.id to index }.toMap()

        people = people.map { person ->
            val newIndex = newIndexes[person.id]
            if (newIndex != null) person.copy(orderIndex = newIndex, syncUpdatedAt = System.currentTimeMillis()) else person
        }
        rebuildStructured()
        persist()
    }

    private fun finishDeveloperImpersonationTrip() {
        if (tripFinishInProgress || !developerImpersonationActive) return
        tripFinishInProgress = true
        cloudSyncJob?.cancel()
        cloudSharedSyncJob?.cancel()
        stopLocationSharing(clearRemoteLocation = false)
        viewModelScope.launch {
            try {
                if (cloudBoardDirty) pushDeliveryBoard(navigateAfterApply = false)
                if (cloudBoardDirty) throw IllegalStateException("Общий список еще не подтвержден сервером")
                if (!sharedBoardEnabled || !developerImpersonationActive) return@launch
                syncSharedData()
                currentScreen = Screen.Finished
                val finishedAt = System.currentTimeMillis()
                delay(2_200L)
                developerImpersonationActive = false
                selectedDriver = null
                people = emptyList()
                structured = emptyList()
                undefinedPeople = emptyList()
                inputText = ""
                errorMessage = null
                slotMode = SlotMode.AUTO
                isCorrectingSharedList = false
                correctionPreviousInput = null
                store.setCorrectionState(false)
                store.clear()
                store.setActiveSessionMode(shared = true)
                cloudBoardDirty = false
                lastCloudBoardPeopleSnapshot = emptyList()
                lastCloudBoardSlotModeSnapshot = SlotMode.AUTO
                currentScreen = Screen.Help
                cloudStatus = "Инвиз разработчика · общий список синхронизирован"
                persist()
                val elapsed = System.currentTimeMillis() - finishedAt
                if (elapsed < 2_200L) delay(2_200L - elapsed)
            } catch (e: Exception) {
                currentScreen = Screen.Result
                errorMessage = "Не удалось синхронизировать изменения перед завершением: ${e.message ?: "нет связи с сервером"}. Список не очищен. Повторите попытку."
            } finally {
                tripFinishInProgress = false
            }
        }
    }

    fun finishTrip() {
        if (developerImpersonationActive) {
            finishDeveloperImpersonationTrip()
            return
        }
        val finishedDriver = selectedDriver?.number ?: deviceIdentity.leaseDriver
        val finishStartedAt = System.currentTimeMillis()
        val finishingSharedBoard = sharedBoardEnabled
        if (finishingSharedBoard) {
            tripFinishInProgress = true
            sharedModeEpoch++
            cloudSyncJob?.cancel()
            cloudSharedSyncJob?.cancel()
        }
        stopLocationSharing(clearRemoteLocation = false)
        currentScreen = Screen.Finished
        viewModelScope.launch {
            delay(if (finishingSharedBoard) 350L else 1_200L)
            try {
                if (finishingSharedBoard && cloudApi.isConfigured && finishedDriver != null && deviceIdentity.isEnrolled) {

                    if (sharedBoardEnabled) {
                        cloudSyncJob?.cancel()
                        if (cloudBoardDirty) pushDeliveryBoard(navigateAfterApply = false)
                    }
                    val confirmed = cloudApi.finishDriver(finishedDriver)
                    if (!confirmed) throw IllegalStateException("сервер не подтвердил завершение рабочей сессии")
                }
            } catch (e: Exception) {
                tripFinishInProgress = false
                currentScreen = Screen.Result
                errorMessage = "Не удалось завершить развоз: ${e.message ?: "нет связи с сервером"}. Данные сохранены. Повторите при восстановлении связи."

                if (finishingSharedBoard && finishedDriver != null &&
                    deviceIdentity.leaseDriver == finishedDriver && !deviceIdentity.leaseToken.isNullOrBlank()) {
                    startLocationSharing()
                }
                return@launch
            }

            stopLocationSharing(clearRemoteLocation = false)
            people = emptyList()
            structured = emptyList()
            undefinedPeople = emptyList()
            inputText = ""
            selectedDriver = null
            errorMessage = null
            slotMode = SlotMode.AUTO
            deviceIdentity.leaseToken = null
            deviceIdentity.leaseDriver = null
            store.clear()
            store.setActiveSessionMode(shared = finishingSharedBoard)
            if (finishingSharedBoard) {
                store.setSharedTripFinishedSinceLastModeSwitch(true)
            }
            if (!finishingSharedBoard) {
                store.clearLocalBoardBackup()
                store.setPersonalPlanningSlotMode(SlotMode.AUTO)
            }

            cloudSyncJob?.cancel()
            cloudSharedSyncJob?.cancel()
            cloudBoardDirty = false
            cloudBoardMutationCounter++
            cloudRevisionByDocument.remove("delivery_board")
            lastSyncedBoardPayload = null
            lastCloudBoardPeopleSnapshot = emptyList()
            lastCloudBoardSlotModeSnapshot = SlotMode.AUTO
            if (finishingSharedBoard) {
                val elapsed = System.currentTimeMillis() - finishStartedAt
                if (elapsed < 2_200L) delay(2_200L - elapsed)
            }
            tripFinishInProgress = false
            currentScreen = Screen.Help
            if (finishingSharedBoard && cloudApi.isConfigured) runCatching { updateDriverSlots() }
        }
    }

    fun goBackToInput() {
        stopLocationSharing(clearRemoteLocation = sharedBoardEnabled)
        currentScreen = Screen.InputList
        persist()
    }

    fun resetToDriverSelect() {
        if (isCorrectingSharedList) {
            cancelCorrectingSharedList()
            return
        }
        stopLocationSharing(clearRemoteLocation = sharedBoardEnabled)
        currentScreen = Screen.DriverSelect
        persist()
    }

    fun openStatistics() {
        if (currentScreen == Screen.DriverSelect || currentScreen == Screen.Result) {
            statisticsReturnScreen = currentScreen
        }
        if (currentScreen == Screen.Result) {
            stopLocationSharing(clearRemoteLocation = sharedBoardEnabled)
        }
        currentScreen = Screen.Statistics
        statisticsRefreshJob?.cancel()
        statisticsRefreshJob = viewModelScope.launch {
            while (currentScreen == Screen.Statistics) {
                if (sharedBoardEnabled && cloudApi.isConfigured && deviceIdentity.isEnrolled) {
                    val driverNumber = selectedDriver?.number
                    val hasLease = driverNumber != null &&
                        deviceIdentity.leaseDriver == driverNumber &&
                        !deviceIdentity.leaseToken.isNullOrBlank()
                    val refreshed = if (developerImpersonationActive || hasLease) {
                        runCatching { syncSharedData() }.isSuccess
                    } else {
                        false
                    }
                    if (!refreshed) {
                        runCatching {
                            deliveryStatsStore.mergeSyncJson(cloudApi.pullSharedStatistics())
                        }
                    }
                }
                statisticsRevision++
                delay(30_000L)
            }
        }
    }

    fun closeStatistics() {
        statisticsRefreshJob?.cancel()
        statisticsRefreshJob = null
        currentScreen = statisticsReturnScreen
        if (currentScreen == Screen.Result && sharedBoardEnabled && people.isNotEmpty()) {
            startLocationSharing()
        }
    }

    fun loadDeliveryAnalytics(startInclusiveMillis: Long?, endExclusiveMillis: Long?): DeliveryStatsStore.Analytics {
        return deliveryStatsStore.analytics(
            startInclusiveMillis,
            endExclusiveMillis,
            sharedBoard = sharedBoardEnabled
        )
    }

    fun viewEmployeeBase(): List<EmployeeStore.EmployeeRecord> = employeeStore.loadAll()

    fun exportEmployeeBase(): Boolean {
        lastBaseMessage = null
        val file = employeeStore.exportToExcel()
        if (file == null || !file.exists()) {
            lastBaseMessage = if (employeeStore.count() == 0) {
                "База сотрудников пуста"
            } else {
                "Не удалось создать файл Excel"
            }
            return false
        }
        return try {
            val uri: Uri = try {
                FileProvider.getUriForFile(
                    getApplication(),
                    "${getApplication<Application>().packageName}.fileprovider",
                    file
                )
            } catch (_: Exception) {
                Uri.fromFile(file)
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "База сотрудников Квели")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, "Сохранить / Открыть базу сотрудников")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            getApplication<Application>().startActivity(chooser)
            lastBaseMessage = "Экспортировано: ${file.name} (${employeeStore.count()} записей)"
            true
        } catch (e: Exception) {
            lastBaseMessage = "Ошибка: ${e.message}"
            false
        }
    }

    fun saveEmployeeBaseToDownloads(): Boolean {
        lastBaseMessage = null
        val file = employeeStore.exportToExcel()
        if (file == null || !file.exists()) {
            lastBaseMessage = if (employeeStore.count() == 0) {
                "База сотрудников пуста"
            } else {
                "Не удалось создать файл Excel"
            }
            return false
        }
        return try {
            val ctx = getApplication<Application>()
            val displayName = file.name
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = ctx.contentResolver
                val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val itemUri = resolver.insert(collection, values)
                    ?: run {
                        lastBaseMessage = "Не удалось создать файл в Загрузках"
                        return false
                    }
                resolver.openOutputStream(itemUri)?.use { out ->
                    FileInputStream(file).use { input -> input.copyTo(out) }
                } ?: run {
                    lastBaseMessage = "Не удалось записать файл"
                    return false
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
                lastBaseMessage = "Сохранено в Загрузки: $displayName (${employeeStore.count()} записей)"
                true
            } else {
                @Suppress("DEPRECATION")
                val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!downloads.exists()) downloads.mkdirs()
                val dest = File(downloads, displayName)
                FileInputStream(file).use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                }
                lastBaseMessage = "Сохранено в Загрузки: $displayName (${employeeStore.count()} записей)"
                true
            }
        } catch (e: Exception) {
            lastBaseMessage = "Ошибка сохранения: ${e.message}"
            false
        }
    }

    fun importEmployeeBase(uri: Uri) {
        lastBaseMessage = null
        val targetStore = employeeStore
        val targetSharedMode = sharedBoardEnabled
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                targetStore.importFromExcel(uri)
            }
            if (employeeStore === targetStore) employeeBaseCount = targetStore.count()
            lastBaseMessage = result.message
            if (result.imported > 0 && targetSharedMode) {
                if (cloudApi.isConfigured && deviceIdentity.isEnrolled) {
                    try {
                        val canonical = cloudApi.pushSharedEmployees(sharedEmployeeStore.exportSyncJson())
                        sharedEmployeeStore.mergeSyncJson(canonical)
                        if (employeeStore === sharedEmployeeStore) employeeBaseCount = sharedEmployeeStore.count()
                        lastBaseMessage = "${result.message} · общая база синхронизирована"
                    } catch (e: Exception) {
                        if (!handleDeviceAuthorizationRevoked(e)) {
                            lastBaseMessage = "${result.message} · не удалось отправить общую базу: ${e.message ?: "нет связи с сервером"}"
                        }
                    }
                } else {
                    lastBaseMessage = "${result.message} · для общей синхронизации подключите устройство"
                }
            }
        }
    }

    fun clearBaseMessage() {
        lastBaseMessage = null
    }

    fun checkForUpdates() {
        if (updateSkippedThisSession) return
        viewModelScope.launch {
            when (val result = updateChecker.checkForUpdate()) {
                is UpdateChecker.CheckResult.Available -> {
                    updateAvailable = result.info
                    updateDialogVisible = true
                    updateError = null
                }
                is UpdateChecker.CheckResult.UpToDate -> {
                    updateAvailable = null
                    updateDialogVisible = false
                }
                is UpdateChecker.CheckResult.Error -> {
                    updateAvailable = null
                    updateDialogVisible = false
                }
            }
        }
    }

    fun skipUpdate() {
        updateDialogVisible = false
        updateSkippedThisSession = true
        updateDownloading = false
        updateProgress = 0
        updateError = null
    }

    fun startDownloadUpdate() {
        val info = updateAvailable ?: return
        updateDownloading = true
        updateProgress = 0
        updateError = null
        viewModelScope.launch {
            when (val result = updateChecker.downloadApk(info) { pct ->
                updateProgress = pct
            }) {
                is UpdateChecker.DownloadResult.Success -> {
                    updateDownloading = false
                    when (val install = updateChecker.installApk(result.file, info)) {
                        UpdateChecker.InstallResult.Started -> updateDialogVisible = false
                        UpdateChecker.InstallResult.PermissionRequired -> {
                            updateError = "Разрешите установку из неизвестных источников в настройках, затем скачайте снова."
                        }
                        is UpdateChecker.InstallResult.Error -> updateError = install.message
                    }
                }
                is UpdateChecker.DownloadResult.Error -> {
                    updateDownloading = false
                    updateError = result.message
                }
            }
        }
    }

    fun dismissUpdateError() {
        updateError = null
    }
}