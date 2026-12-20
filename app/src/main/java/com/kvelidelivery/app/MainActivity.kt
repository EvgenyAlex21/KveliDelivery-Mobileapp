package com.kvelidelivery.app

import android.Manifest
import android.content.pm.PackageManager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kvelidelivery.app.ui.AppViewModel
import com.kvelidelivery.app.ui.Screen
import com.kvelidelivery.app.data.Driver
import com.kvelidelivery.app.ui.screens.*
import com.kvelidelivery.app.ui.theme.KveliDeliveryTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            KveliDeliveryTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    KveliDeliveryApp()
                }
            }
        }
    }
}

@Composable
fun KveliDeliveryApp(viewModel: AppViewModel = viewModel()) {
    BackHandler(enabled = viewModel.currentScreen == Screen.Statistics) {
        viewModel.closeStatistics()
    }

    val context = LocalContext.current
    var pendingDriverSelection by remember { mutableStateOf<Driver?>(null) }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.any { it }) viewModel.startLocationSharing() else viewModel.onLocationPermissionDenied()
        viewModel.openLiveMap()
    }
    val driverLocationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val pendingDriver = pendingDriverSelection
        pendingDriverSelection = null
        if (result.values.any { it }) {
            pendingDriver?.let(viewModel::selectDriver)
        } else {
            viewModel.onLocationPermissionDenied()
            pendingDriver?.let(viewModel::selectDriver)
        }
    }

    val updateInfo = viewModel.updateAvailable
    if (viewModel.updateDialogVisible && updateInfo != null) {
        UpdateDialog(
            info = updateInfo,
            currentVersionLabel = viewModel.appVersionLabel,
            downloading = viewModel.updateDownloading,
            progress = viewModel.updateProgress,
            error = viewModel.updateError,
            onDownload = { viewModel.startDownloadUpdate() },
            onSkip = { viewModel.skipUpdate() },
            onDismissError = { viewModel.dismissUpdateError() }
        )
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importEmployeeBase(uri)
    }

    AnimatedContent(
        targetState = viewModel.currentScreen,
        transitionSpec = {
            if (viewModel.sharedBoardEnabled) {
                fadeIn(tween(360, easing = FastOutSlowInEasing)) togetherWith
                    fadeOut(tween(280, easing = FastOutSlowInEasing))
            } else {
                (fadeIn(tween(220)) + slideInVertically(
                    animationSpec = tween(260), initialOffsetY = { height -> height / 18 }
                )) togetherWith (fadeOut(tween(170)) + slideOutVertically(
                    animationSpec = tween(170), targetOffsetY = { height -> -height / 24 }
                ))
            }
        },
        label = "screen"
    ) { screen ->
        when (screen) {
            is Screen.Help -> HelpScreen(onSkip = { viewModel.skipHelp() })
            is Screen.DriverSelect -> DriverSelectScreen(
                todayDate = viewModel.todayDate,
                timeSlots = viewModel.timeSlots,
                slotMode = viewModel.slotMode,
                onSlotModeChange = { viewModel.updateSlotMode(it) },
                onSelect = { driver ->
                    if (viewModel.sharedBoardEnabled && !viewModel.developerInvisibleEnabled) {
                        val fineGranted = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        val coarseGranted = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        if (!fineGranted && !coarseGranted) {
                            pendingDriverSelection = driver
                            driverLocationPermissionLauncher.launch(arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            ))
                        } else {
                            viewModel.selectDriver(driver)
                        }
                    } else {
                        viewModel.selectDriver(driver)
                    }
                },
                onOpenStatistics = { viewModel.openStatistics() },
                employeeBaseCount = viewModel.employeeBaseCount,
                baseMessage = viewModel.lastBaseMessage,
                onSaveEmployeeBase = { viewModel.saveEmployeeBaseToDownloads() },
                onImportEmployeeBase = {
                    importLauncher.launch(arrayOf(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/vnd.ms-excel",
                        "application/octet-stream",
                        "*/*"
                    ))
                },
                onViewEmployeeBase = { viewModel.viewEmployeeBase() },
                onDismissBaseMessage = { viewModel.clearBaseMessage() },
                slotStatuses = viewModel.slotStatuses,
                driverSelectionError = viewModel.driverSelectionError,
                onDismissDriverSelectionError = { viewModel.clearDriverSelectionError() },
                driverSelectionLoading = viewModel.sharedBoardEnabled && viewModel.driverSelectionLoading,
                loadingDriverNumber = if (viewModel.sharedBoardEnabled) viewModel.driverSelectionLoadingNumber else null,
                cloudStatus = viewModel.cloudStatus,
                allowOperationalActions = viewModel.hasActiveAccess,
                sharedBoardEnabled = viewModel.sharedBoardEnabled,
                developerInvisibleEnabled = viewModel.developerInvisibleEnabled,
                onSharedBoardEnabledChange = { enabled: Boolean -> viewModel.setPersonalSharedBoardEnabled(enabled) },
                onDeveloperMode = if (BuildConfig.SUPABASE_URL.isNotBlank()) ({ viewModel.openDeveloperMode() }) else null
            )
            is Screen.InputList -> {
                val driver = viewModel.selectedDriver
                if (driver != null) InputScreen(
                    selectedDriver = driver,
                    todayDate = viewModel.todayDate,
                    timeSlots = viewModel.timeSlots,
                    inputText = viewModel.inputText,
                    errorMessage = viewModel.errorMessage,
                    onDismissErrorMessage = { viewModel.clearErrorMessage() },
                    onInputChange = { viewModel.updateInput(it) },
                    onProcess = { viewModel.processList() },
                    onBack = {
                        if (viewModel.isCorrectingSharedList) viewModel.cancelCorrectingSharedList()
                        else viewModel.resetToDriverSelect()
                    },
                    isCorrectingSource = viewModel.isCorrectingSharedList
                )
            }
            is Screen.Processing -> ProcessingScreen()
            is Screen.Result -> {
                val driver = viewModel.selectedDriver
                if (driver != null) ResultScreen(
                    selectedDriver = driver,
                    todayDate = viewModel.todayDate,
                    timeSlots = viewModel.timeSlots,
                    structured = viewModel.structured,
                    undefinedPeople = viewModel.undefinedPeople,
                    onOpenStatistics = { viewModel.openStatistics() },
                    onToggleDelivered = { viewModel.toggleDelivered(it) },
                    onMoveToDriver = { id, drv -> viewModel.movePersonToDriver(id, drv) },
                    onMoveToDistrict = { id, dist -> viewModel.movePersonToDistrict(id, dist) },
                    onMoveToTimeSlot = { id, slot -> viewModel.movePersonToTimeSlot(id, slot) },
                    onReorder = { id, dir -> viewModel.reorderPerson(id, dir) },
                    onUpdatePerson = { id, name, address, district, role, timeGroup ->
                        viewModel.updatePerson(id, name, address, district, role, timeGroup)
                    },
                    onAddPerson = { name, address, district, role, timeGroup ->
                        viewModel.addPerson(name, address, district, role, timeGroup)
                    },
                    onFinish = { viewModel.finishTrip() },
                    cloudStatus = viewModel.cloudStatus,
                    sharedBoardEnabled = viewModel.sharedBoardEnabled,
                    errorMessage = viewModel.errorMessage,
                    onDismissErrorMessage = { viewModel.clearErrorMessage() },
                    onOpenLiveMap = {
                        if (viewModel.sharedBoardEnabled) {
                            if (viewModel.developerImpersonationActive) viewModel.openLiveMap()
                            else locationPermissionLauncher.launch(arrayOf(
                                android.Manifest.permission.ACCESS_FINE_LOCATION,
                                android.Manifest.permission.ACCESS_COARSE_LOCATION
                            ))
                        }
                    },
                    onCorrectOriginalList = { viewModel.startCorrectingSharedList() },
                    canCorrectOriginalList = viewModel.sharedBoardEnabled &&
                        (viewModel.developerImpersonationActive || viewModel.hasActiveAccess) &&
                        (viewModel.inputText.isNotBlank() || viewModel.people.isNotEmpty()),
                    developerImpersonation = viewModel.developerImpersonationActive
                )
            }
            is Screen.Statistics -> StatisticsScreen(
                onBack = { viewModel.closeStatistics() },
                scopeLabel = viewModel.statisticsModeLabel,
                dataRevision = viewModel.statisticsRevision,
                loadAnalytics = { start, end -> viewModel.loadDeliveryAnalytics(start, end) }
            )
            is Screen.Finished -> FinishedScreen()
        }
    }

    if (viewModel.deviceAccessDisabled && !viewModel.deviceAccessNoticeDismissed) {
        DeviceAccessDisabledDialog(onDismiss = { viewModel.dismissDeviceAccessNotice() })
    }

    if (viewModel.showEnrollmentDialog) {
        EnrollmentDialog(
            initialName = viewModel.deviceDisplayName,
            loading = viewModel.enrollmentLoading,
            error = viewModel.enrollmentError,
            onDismissError = { viewModel.clearEnrollmentError() },
            onEnroll = { name, code -> viewModel.enrollDevice(name, code) }
        )
    }

    if (viewModel.driverDisplayNameDialogVisible) {
        DriverDisplayNameDialog(
            initialName = viewModel.deviceDisplayName,
            loading = viewModel.driverDisplayNameLoading,
            error = viewModel.driverDisplayNameError,
            onDismissError = { viewModel.dismissDriverDisplayNameError() },
            onSave = { name -> viewModel.updateDriverDisplayName(name) }
        )
    }

    if (viewModel.developerLoginVisible) {
        DeveloperLoginDialog(
            loading = viewModel.developerLoading,
            error = viewModel.developerError,
            onDismissError = { viewModel.dismissDeveloperError() },
            onLogin = { login, password -> viewModel.developerLogin(login, password) },
            onDismiss = { viewModel.dismissDeveloperLogin() }
        )
    }

    if (viewModel.developerPanelVisible) {
        DeveloperPanelDialog(
            overview = viewModel.developerOverview,
            loading = viewModel.developerLoading,
            message = viewModel.developerError ?: viewModel.developerMessage,
            messageIsError = viewModel.developerError != null,
            onDismissMessage = { viewModel.dismissDeveloperMessage() },
            onRefresh = { viewModel.refreshDeveloperOverview(silent = true) },
            onForceRelease = { number -> viewModel.runDeveloperAction("force_release", org.json.JSONObject().put("driver_number", number)) },
            onDisableDevice = { id -> viewModel.runDeveloperAction("disable_device", org.json.JSONObject().put("device_id", id)) },
            onEnableDevice = { id -> viewModel.runDeveloperAction("enable_device", org.json.JSONObject().put("device_id", id)) },
            onDeleteDevice = { id, password ->
                val parameters = org.json.JSONObject().put("device_id", id)
                if (!password.isNullOrBlank()) parameters.put("developer_password", password)
                viewModel.runDeveloperAction("delete_device", parameters)
            },
            currentDeviceId = viewModel.currentDeviceId,
            onResetAll = { viewModel.runDeveloperAction("reset_all_sessions") },
            onClearBoard = { viewModel.runDeveloperAction("clear_delivery_board") },
            onClearEmployees = { viewModel.runDeveloperAction("clear_employee_database") },
            onClearStatistics = { viewModel.runDeveloperAction("clear_shared_statistics") },
            onCreateInvite = { viewModel.runDeveloperAction("create_invite") },
            inviteCode = viewModel.developerInviteCode,
            onLogout = { viewModel.logoutDeveloper() },
            onDismiss = { viewModel.closeDeveloperPanel() },
            invisibleEnabled = viewModel.developerInvisibleEnabled,
            onInvisibleChange = { viewModel.updateDeveloperInvisibleMode(it) }
        )
    }
    if (viewModel.liveMapVisible && viewModel.sharedBoardEnabled) {
        LiveMapDialog(
            locations = viewModel.liveLocations,
            sharingStatus = viewModel.locationSharingStatus,
            myDeviceId = viewModel.currentDeviceId,
            myLatitude = viewModel.myCurrentLocation?.latitude,
            myLongitude = viewModel.myCurrentLocation?.longitude,
            driverSlots = viewModel.slotStatuses,
            refreshing = viewModel.liveLocationsRefreshing,
            onRefresh = { viewModel.refreshLiveLocations(showIndicator = true) },
            onClose = { viewModel.closeLiveMap() }
        )
    }

}
