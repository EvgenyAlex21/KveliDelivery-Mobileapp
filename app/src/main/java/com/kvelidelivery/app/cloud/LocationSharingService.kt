package com.kvelidelivery.app.cloud

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.kvelidelivery.app.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LocationSharingSnapshot(
    val status: String,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val updatedAt: Long? = null
)

object LocationSharingEvents {
    private val mutableState = MutableStateFlow(LocationSharingSnapshot("Местоположение не включено"))
    val state: StateFlow<LocationSharingSnapshot> = mutableState.asStateFlow()

    fun update(snapshot: LocationSharingSnapshot) {
        mutableState.value = snapshot
    }
}

class LocationSharingService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var identity: DeviceIdentityStore
    private lateinit var cloudApi: CloudApi
    private var locationManager: LocationManager? = null
    private var locationListener: LocationListener? = null
    private var startJob: Job? = null
    private var driverNumber: Int? = null
    private var lastPublishedAt = 0L
    private var serverSharingEnabled = false
    private val locationPublishMutex = Mutex()

    override fun onCreate() {
        super.onCreate()
        identity = DeviceIdentityStore(applicationContext)
        cloudApi = CloudApi(identity)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        if (action == ACTION_START) {
            val requestedDriver = intent?.getIntExtra(EXTRA_DRIVER_NUMBER, -1)?.takeIf { it in 1..3 }
            if (requestedDriver == null) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            statePreferences().edit()
                .putBoolean(KEY_ACTIVE, true)
                .putInt(KEY_DRIVER_NUMBER, requestedDriver)
                .apply()
        }

        val requestedDriver = intent?.getIntExtra(EXTRA_DRIVER_NUMBER, -1)?.takeIf { it in 1..3 }
            ?: statePreferences().getInt(KEY_DRIVER_NUMBER, -1).takeIf { it in 1..3 }
        if (!statePreferences().getBoolean(KEY_ACTIVE, false) || requestedDriver == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (identity.leaseDriver != requestedDriver || identity.leaseToken.isNullOrBlank()) {
            statePreferences().edit().putBoolean(KEY_ACTIVE, false).apply()
            LocationSharingEvents.update(LocationSharingSnapshot("Местоположение не передается"))
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val hasLocationPermission = hasLocationPermission()
        if (!hasLocationPermission) {
            statePreferences().edit().putBoolean(KEY_ACTIVE, false).apply()
            LocationSharingEvents.update(LocationSharingSnapshot("Разрешите доступ к местоположению для работы карты"))
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        val locationEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager.isLocationEnabled
        } else {
            runCatching {
                manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }.getOrDefault(false)
        }
        if (!locationEnabled) {
            statePreferences().edit().putBoolean(KEY_ACTIVE, false).apply()
            LocationSharingEvents.update(LocationSharingSnapshot("Включите местоположение в настройках телефона для обновления карты"))
            stopSelf(startId)
            return START_NOT_STICKY
        }

        try {
            startForegroundForLocation()
        } catch (error: Exception) {
            statePreferences().edit().putBoolean(KEY_ACTIVE, false).apply()
            LocationSharingEvents.update(LocationSharingSnapshot("Не удалось запустить фоновое местоположение: ${error.message ?: "ошибка"}"))
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (driverNumber != requestedDriver || locationListener == null) {
            driverNumber = requestedDriver
            startLocationCollection(requestedDriver)
        }
        return START_STICKY
    }

    private fun startLocationCollection(driver: Int) {
        stopLocalCollection()
        driverNumber = driver
        startJob = serviceScope.launch {
            try {
                if (!cloudApi.isConfigured) throw IllegalStateException("Серверная синхронизация не настроена")
                runCatching { cloudApi.enableOwnLocationSharing(driver) }
                    .onSuccess { serverSharingEnabled = true }
                    .onFailure {
                        LocationSharingEvents.update(
                            LocationSharingSnapshot("Местоположение включено · ожидаем соединение")
                        )
                    }

                val manager = getSystemService(LOCATION_SERVICE) as LocationManager
                locationManager = manager
                val fine = ContextCompat.checkSelfPermission(this@LocationSharingService, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val coarse = ContextCompat.checkSelfPermission(this@LocationSharingService, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val providers = buildList {
                    if (fine && manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
                    if ((fine || coarse) && manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
                }.distinct()
                if (providers.isEmpty()) throw IllegalStateException("Включите местоположение в настройках телефона")

                val listener = LocationListener { location ->
                    if (statePreferences().getBoolean(KEY_ACTIVE, false) && driverNumber == driver) {
                        publishLocation(location, driver)
                    }
                }
                locationListener = listener
                withContext(Dispatchers.Main.immediate) {
                    providers.forEach { provider ->
                        manager.requestLocationUpdates(provider, 15_000L, 0f, listener, Looper.getMainLooper())
                    }
                }

                val now = System.currentTimeMillis()
                val lastKnown = providers.mapNotNull { provider ->
                    runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
                }.filter { location ->
                    location.time > 0L && now - location.time <= 90_000L &&
                        (!location.hasAccuracy() || location.accuracy <= 250f)
                }.maxByOrNull { it.time }

                if (lastKnown != null) publishLocation(lastKnown, driver)
                else LocationSharingEvents.update(LocationSharingSnapshot("Фоновое местоположение включено · получаем точку"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: SecurityException) {
                reportStartFailure("Нет разрешения на доступ к местоположению")
            } catch (error: Exception) {
                reportStartFailure(error.message ?: "Не удалось получить местоположение")
            }
        }
    }

    private fun publishLocation(location: Location, driver: Int) {
        if (!statePreferences().getBoolean(KEY_ACTIVE, false) || driverNumber != driver) return
        if (identity.leaseDriver != driver || identity.leaseToken.isNullOrBlank()) {
            stopAfterLeaseLoss()
            return
        }

        val capturedAt = location.time.takeIf { it > 0L } ?: System.currentTimeMillis()
        val snapshot = LocationSharingSnapshot(
            status = "Местоположение получено",
            latitude = location.latitude,
            longitude = location.longitude,
            updatedAt = capturedAt
        )
        LocationSharingEvents.update(snapshot)

        val now = System.currentTimeMillis()
        if (now - lastPublishedAt < PUBLISH_INTERVAL_MS) return
        lastPublishedAt = now

        serviceScope.launch {
            locationPublishMutex.withLock {
                if (!statePreferences().getBoolean(KEY_ACTIVE, false) || driverNumber != driver) {
                    return@withLock
                }
                try {
                    if (!serverSharingEnabled) {
                        cloudApi.enableOwnLocationSharing(driver)
                        serverSharingEnabled = true
                    }
                    cloudApi.publishLocation(
                        driver,
                        location.latitude,
                        location.longitude,
                        if (location.hasAccuracy()) location.accuracy else null,
                        if (location.hasBearing()) location.bearing else null,
                        if (location.hasSpeed()) location.speed else null
                    )
                    val time = SimpleDateFormat("HH:mm:ss", Locale("ru")).format(Date())
                    LocationSharingEvents.update(snapshot.copy(status = "Местоположение обновлено · $time"))
                } catch (error: Exception) {
                    serverSharingEnabled = false
                    LocationSharingEvents.update(snapshot.copy(status = "Ожидаем связь для передачи местоположения"))
                }
            }
        }
    }

    private fun reportStartFailure(message: String) {
        statePreferences().edit().putBoolean(KEY_ACTIVE, false).apply()
        LocationSharingEvents.update(LocationSharingSnapshot(message))
        serviceScope.launch {
            runCatching { cloudApi.clearOwnDriverLocation() }
            stopLocalCollection()
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun stopAfterLeaseLoss() {
        statePreferences().edit().putBoolean(KEY_ACTIVE, false).apply()
        stopLocalCollection()
        stopForegroundCompat()
        LocationSharingEvents.update(LocationSharingSnapshot("Водительское место освобождено · передача местоположения остановлена"))
        stopSelf()
    }

    private fun stopLocalCollection() {
        startJob?.cancel()
        startJob = null
        val manager = locationManager
        val listener = locationListener
        if (manager != null && listener != null) {
            runCatching { manager.removeUpdates(listener) }
        }
        locationListener = null
        locationManager = null
        lastPublishedAt = 0L
        serverSharingEnabled = false
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Местоположение водителей",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Показывает, когда приложение передает местоположение водителя"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun startForegroundForLocation() {
        val openAppIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Развоз Квели · местоположение")
            .setContentText("Местоположение водителя обновляется при выключеном экране")
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun statePreferences() = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopLocalCollection()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "com.kvelidelivery.app.location.START"
        private const val CHANNEL_ID = "kveli_driver_location"
        private const val NOTIFICATION_ID = 7321
        private const val PUBLISH_INTERVAL_MS = 10_000L
        private const val PREFERENCES_NAME = "kveli_location_service_state"
        private const val KEY_ACTIVE = "active"
        private const val KEY_DRIVER_NUMBER = "driver_number"
        private const val EXTRA_DRIVER_NUMBER = "driver_number"

        fun start(context: Context, driverNumber: Int) {
            require(driverNumber in 1..3)
            val appContext = context.applicationContext
            appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ACTIVE, true)
                .putInt(KEY_DRIVER_NUMBER, driverNumber)
                .apply()
            val intent = Intent(appContext, LocationSharingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_DRIVER_NUMBER, driverNumber)
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun isActive(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ACTIVE, false)

        fun stop(context: Context) {
            val appContext = context.applicationContext
            appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ACTIVE, false)
                .apply()
            appContext.stopService(Intent(appContext, LocationSharingService::class.java))
            LocationSharingEvents.update(LocationSharingSnapshot("Передача местоположения остановлена"))
        }
    }
}
