package com.kvelidelivery.app.cloud

import com.kvelidelivery.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class CloudApi(private val identity: DeviceIdentityStore) {
    val isConfigured: Boolean
        get() = BuildConfig.SUPABASE_URL.isNotBlank() && BuildConfig.SUPABASE_ANON_KEY.isNotBlank()

    data class DriverSlot(
        val number: Int,
        val occupied: Boolean,
        val displayName: String?,
        val deviceModel: String?,
        val leaseUntil: String?,
        val isMine: Boolean
    )

    data class ClaimResult(val leaseToken: String, val leaseUntil: String)
    data class CloudDocument(val key: String, val payload: Any, val revision: Long)
    data class SyncWriteResult(
        val revision: Long,
        val conflict: Boolean,
        val payload: JSONObject?,
        val staleSource: Boolean = false,
        val reset: Boolean = false
    )
    data class AdminDevice(
        val id: String,
        val name: String,
        val model: String,
        val active: Boolean,
        val lastSeen: String?,
        val isDeveloper: Boolean = false,
        val isCurrentDeveloper: Boolean = false
    )
    data class AdminAudit(val id: Long, val action: String, val target: String?, val createdAt: String)
    data class AdminOverview(
        val slots: List<DriverSlot>,
        val devices: List<AdminDevice>,
        val audit: List<AdminAudit>,
        val sharedBoardEnabled: Boolean = true
    )
    data class DriverLocation(val deviceId: String, val driverNumber: Int, val displayName: String, val latitude: Double, val longitude: Double, val accuracyM: Double?, val recordedAt: String)
    data class ListSubmission(
        val id: String,
        val driverNumber: Int,
        val status: String,
        val createdAt: String,
        val deviceId: String,
        val sourceText: String? = null
    )

    suspend fun enroll(displayName: String, pairingCode: String): String = withContext(Dispatchers.IO) {
        val pendingToken = identity.ensurePendingDeviceToken()
        val response = request(
            path = "driver-api",
            body = JSONObject().apply {
                put("action", "enroll")
                put("display_name", displayName)
                put("device_id", identity.deviceId)
                put("device_model", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
                put("pairing_code", pairingCode)
                put("device_token", pendingToken)
            }
        )
        response.getString("device_token").also {
            identity.displayName = displayName
            identity.deviceToken = it
            identity.markEnrolled()
        }
    }

    suspend fun enrollAsDeveloper(displayName: String): String = withContext(Dispatchers.IO) {
        val adminToken = identity.adminToken ?: throw CloudApiException("Сначала выполните вход разработчика")
        val pendingToken = identity.ensurePendingDeviceToken()
        val response = request(
            path = "developer-api",
            body = JSONObject()
                .put("action", "enroll_device")
                .put("device_id", identity.deviceId)
                .put("display_name", displayName)
                .put("device_model", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
                .put("device_token", pendingToken),
            adminToken = adminToken
        )
        response.getString("device_token").also {
            identity.displayName = displayName
            identity.deviceToken = it
            identity.markEnrolled()
        }
    }

    suspend fun renameCurrentDevice(displayName: String) = withContext(Dispatchers.IO) {
        val cleanName = displayName.trim()
        if (cleanName.length !in 2..20) throw CloudApiException("Имя должно содержать от 2 до 20 символов")
        val response = deviceRequest("rename_device", JSONObject().put("display_name", cleanName))
        if (!response.optBoolean("ok")) throw CloudApiException(response.optString("error", "Не удалось изменить имя устройства"))
        identity.displayName = cleanName
    }

    suspend fun getSlots(): List<DriverSlot> = withContext(Dispatchers.IO) {
        val response = deviceRequest("slots")
        val array = response.optJSONArray("slots") ?: JSONArray()
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                add(
                    DriverSlot(
                        number = item.optInt("driver_number"),
                        occupied = item.optBoolean("occupied"),
                        displayName = item.optString("display_name").takeIf { it.isNotBlank() && it != "null" },
                        deviceModel = item.optString("device_model").takeIf { it.isNotBlank() && it != "null" },
                        leaseUntil = item.optString("lease_until").takeIf { it.isNotBlank() && it != "null" },
                        isMine = item.optBoolean("is_mine")
                    )
                )
            }
        }
    }

    suspend fun isSharedBoardEnabled(): Boolean = withContext(Dispatchers.IO) {
        deviceRequest("settings").optBoolean("shared_board_enabled", true)
    }

    suspend fun claimDriver(driverNumber: Int): ClaimResult = withContext(Dispatchers.IO) {
        val response = deviceRequest(
            "claim",
            JSONObject().put("driver_number", driverNumber),
            allowApplicationError = true
        )
        if (!response.optBoolean("ok")) {
            val owner = response.optString("display_name").takeIf { it.isNotBlank() && it != "null" }
            val message = when (response.optString("reason")) {
                "busy" -> if (owner != null) "Водитель №$driverNumber уже занят: $owner" else "Водитель №$driverNumber уже занят"
                "device_already_holds_slot" -> "На этом устройстве уже открыта другая сессия"
                else -> response.optString("message", "Не удалось занять рабочее место")
            }
            throw CloudApiException(message)
        }
        ClaimResult(response.getString("lease_token"), response.getString("lease_until")).also {
            identity.leaseToken = it.leaseToken
            identity.leaseDriver = driverNumber
        }
    }

    suspend fun heartbeat(driverNumber: Int): Boolean = withContext(Dispatchers.IO) {
        val token = identity.leaseToken ?: return@withContext false
        val response = deviceRequest(
            "heartbeat",
            JSONObject().put("driver_number", driverNumber).put("lease_token", token),
            allowApplicationError = true
        )
        response.optBoolean("ok")
    }

    suspend fun finishDriver(driverNumber: Int): Boolean = withContext(Dispatchers.IO) {
        if (identity.leaseDriver != driverNumber) return@withContext false
        val token = identity.leaseToken ?: return@withContext false
        val response = deviceRequest(
            "finish",
            JSONObject().put("driver_number", driverNumber).put("lease_token", token),
            allowApplicationError = true
        )
        val finished = response.optBoolean("finished")
        if (finished) {
            identity.leaseToken = null
            identity.leaseDriver = null
        }
        finished
    }

    suspend fun releaseDriver(driverNumber: Int) = withContext(Dispatchers.IO) {
        if (identity.leaseDriver != driverNumber) return@withContext
        val token = identity.leaseToken ?: return@withContext
        deviceRequest(
            "release",
            JSONObject().put("driver_number", driverNumber).put("lease_token", token)
        )
        identity.leaseToken = null
        identity.leaseDriver = null
    }

    suspend fun pullSharedStatistics(): JSONArray = withContext(Dispatchers.IO) {
        val response = deviceRequest("stats_pull", JSONObject())
        response.optJSONArray("payload") ?: JSONArray()
    }

    suspend fun pullSharedEmployees(): JSONArray = withContext(Dispatchers.IO) {
        val response = deviceRequest("employees_pull", JSONObject())
        response.optJSONArray("payload") ?: JSONArray()
    }

    suspend fun pushSharedEmployees(payload: JSONArray): JSONArray = withContext(Dispatchers.IO) {
        val response = deviceRequest("employees_push", JSONObject().put("payload", payload))
        response.optJSONArray("payload") ?: payload
    }

    suspend fun pullDocuments(): Map<String, CloudDocument> = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        val response = deviceRequest("sync_pull", JSONObject().put("lease_token", leaseToken))
        val array = response.optJSONArray("documents") ?: JSONArray()
        buildMap {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val key = item.optString("document_key")
                val payload = item.opt("payload") ?: JSONObject()
                if (key.isNotBlank()) put(key, CloudDocument(key, payload, item.optLong("revision")))
            }
        }
    }

    suspend fun pullDeliveryBoardDocuments(): Map<String, CloudDocument> = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        val response = deviceRequest("sync_board_pull", JSONObject().put("lease_token", leaseToken))
        val array = response.optJSONArray("documents") ?: JSONArray()
        buildMap {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val key = item.optString("document_key")
                val payload = item.opt("payload") ?: JSONObject()
                if (key.isNotBlank()) put(key, CloudDocument(key, payload, item.optLong("revision")))
            }
        }
    }

    suspend fun pushDocument(key: String, payload: Any, expectedRevision: Long? = null): SyncWriteResult = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        val body = JSONObject()
            .put("document_key", key)
            .put("payload", payload)
            .put("lease_token", leaseToken)
        if (expectedRevision != null) body.put("expected_revision", expectedRevision)
        val response = deviceRequest("sync_push", body)
        SyncWriteResult(
            revision = response.optLong("revision"),
            conflict = response.optBoolean("conflict"),
            payload = response.opt("payload") as? JSONObject
        )
    }

    suspend fun pushDeliveryBoard(payload: JSONObject): SyncWriteResult = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        val response = deviceRequest(
            "sync_board_push",
            JSONObject().put("payload", payload).put("lease_token", leaseToken)
        )
        SyncWriteResult(
            revision = response.optLong("revision"),
            conflict = response.optBoolean("conflict"),
            payload = response.opt("payload") as? JSONObject,
            staleSource = response.optBoolean("stale_source"),
            reset = response.optBoolean("reset")
        )
    }

    suspend fun submitOriginalList(
        driverNumber: Int,
        payload: JSONObject,
        contentHash: String,
        boardPayload: JSONObject
    ): JSONObject = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        deviceRequest(
            "submit_list",
            JSONObject()
                .put("driver_number", driverNumber)
                .put("payload", payload)
                .put("content_hash", contentHash)
                .put("board_payload", boardPayload)
                .put("lease_token", leaseToken)
        )
    }


    suspend fun replaceOriginalList(
        driverNumber: Int,
        sourcePayload: JSONObject,
        contentHash: String,
        expectedPreviousHash: String,
        boardPayload: JSONObject
    ): JSONObject = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        deviceRequest(
            "replace_list",
            JSONObject()
                .put("driver_number", driverNumber)
                .put("payload", sourcePayload)
                .put("content_hash", contentHash)
                .put("expected_previous_hash", expectedPreviousHash)
                .put("board_payload", boardPayload)
                .put("lease_token", leaseToken)
        )
    }

    suspend fun developerPullDeliveryBoard(): CloudDocument = withContext(Dispatchers.IO) {
        val response = developerAction("impersonation_pull")
        val item = response.optJSONObject("document") ?: throw CloudApiException("Общий список еще не создан")
        CloudDocument(
            key = "delivery_board",
            payload = item.opt("payload") ?: JSONObject(),
            revision = item.optLong("revision")
        )
    }

    suspend fun developerPushDeliveryBoard(payload: JSONObject): SyncWriteResult = withContext(Dispatchers.IO) {
        val response = developerAction("impersonation_push", JSONObject().put("payload", payload))
        SyncWriteResult(
            revision = response.optLong("revision"),
            conflict = response.optBoolean("conflict"),
            payload = response.opt("payload") as? JSONObject,
            staleSource = response.optBoolean("stale_source"),
            reset = response.optBoolean("reset")
        )
    }

    suspend fun developerReplaceOriginalList(
        driverNumber: Int,
        sourcePayload: JSONObject,
        contentHash: String,
        expectedPreviousHash: String,
        boardPayload: JSONObject
    ): JSONObject = withContext(Dispatchers.IO) {
        developerAction(
            "impersonation_replace_list",
            JSONObject()
                .put("driver_number", driverNumber)
                .put("payload", sourcePayload)
                .put("content_hash", contentHash)
                .put("expected_previous_hash", expectedPreviousHash)
                .put("board_payload", boardPayload)
        )
    }

    suspend fun developerPullSharedDocuments(): Map<String, CloudDocument> = withContext(Dispatchers.IO) {
        val response = developerAction("shared_data_pull")
        val array = response.optJSONArray("documents") ?: JSONArray()
        buildMap {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val key = item.optString("document_key")
                if (key.isNotBlank()) {
                    put(key, CloudDocument(key, item.opt("payload") ?: JSONArray(), item.optLong("revision")))
                }
            }
        }
    }

    suspend fun developerPushSharedDocuments(employees: JSONArray, stats: JSONArray): JSONObject =
        withContext(Dispatchers.IO) {
            developerAction(
                "shared_data_push",
                JSONObject().put("employees", employees).put("stats", stats)
            )
        }

    suspend fun pullListSubmissions(): List<ListSubmission> = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        val response = deviceRequest("list_submissions", JSONObject().put("lease_token", leaseToken))
        val rows = response.optJSONArray("submissions") ?: JSONArray()
        (0 until rows.length()).mapNotNull { i -> rows.optJSONObject(i)?.let { row ->
            ListSubmission(
                row.optString("id"), row.optInt("driver_number"), row.optString("status"),
                row.optString("created_at"), row.optString("device_id"),
                row.optJSONObject("payload")?.optString("sourceText")?.takeIf { it.isNotBlank() }
            )
        } }
    }

    suspend fun enableOwnLocationSharing(driverNumber: Int) = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        deviceRequest("location_start", JSONObject()
            .put("driver_number", driverNumber)
            .put("lease_token", leaseToken))
    }

    suspend fun clearOwnDriverLocation() = withContext(Dispatchers.IO) {
        deviceRequest("location_stop", JSONObject())
    }

    suspend fun publishLocation(driverNumber: Int, latitude: Double, longitude: Double, accuracyM: Float?, bearing: Float?, speedMps: Float?) = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        deviceRequest("location_update", JSONObject().put("driver_number", driverNumber).put("latitude", latitude).put("longitude", longitude)
            .put("accuracy_m", accuracyM?.toDouble()).put("bearing", bearing?.toDouble()).put("speed_mps", speedMps?.toDouble()).put("lease_token", leaseToken))
    }

    suspend fun pullDriverLocations(): List<DriverLocation> = withContext(Dispatchers.IO) {
        val response = deviceRequest("locations_pull", JSONObject())
        val rows = response.optJSONArray("locations") ?: JSONArray()
        (0 until rows.length()).mapNotNull { i -> rows.optJSONObject(i)?.let { row ->
            DriverLocation(row.optString("device_id"), row.optInt("driver_number"), row.optString("display_name"), row.optDouble("latitude"), row.optDouble("longitude"), if (row.isNull("accuracy_m")) null else row.optDouble("accuracy_m"), row.optString("recorded_at"))
        } }
    }

    suspend fun deleteTripDocument(driverNumber: Int) = withContext(Dispatchers.IO) {
        val leaseToken = identity.leaseToken ?: throw CloudApiException("Нет активного места")
        deviceRequest("sync_delete", JSONObject().put("document_key", "trip:$driverNumber").put("lease_token", leaseToken))
    }

    suspend fun developerLogin(login: String, password: String): String = withContext(Dispatchers.IO) {
        val response = request(
            path = "developer-api",
            body = JSONObject().put("action", "login").put("login", login).put("password", password).put("device_id", identity.deviceId)
        )
        response.getString("admin_token").also { identity.adminToken = it }
    }

    suspend fun getAdminOverview(): AdminOverview = withContext(Dispatchers.IO) {
        val token = identity.adminToken ?: throw CloudApiException("Войдите в режим разработчика")
        val response = request("developer-api", JSONObject().put("action", "overview"), adminToken = token)
        val slots = response.optJSONArray("slots") ?: JSONArray()
        val devices = response.optJSONArray("devices") ?: JSONArray()
        val audit = response.optJSONArray("audit") ?: JSONArray()
        val slotModels = (0 until slots.length()).mapNotNull { i ->
            slots.optJSONObject(i)?.let { item ->
                DriverSlot(
                    number = item.optInt("driver_number"),
                    occupied = item.optBoolean("occupied"),
                    displayName = item.optString("display_name").takeIf { it.isNotBlank() && it != "null" },
                    deviceModel = item.optString("device_model").takeIf { it.isNotBlank() && it != "null" },
                    leaseUntil = item.optString("lease_until").takeIf { it.isNotBlank() && it != "null" },
                    isMine = false
                )
            }
        }
        val deviceModels = (0 until devices.length()).mapNotNull { i ->
            devices.optJSONObject(i)?.let { item ->
                AdminDevice(
                    id = item.optString("device_id"),
                    name = item.optString("display_name"),
                    model = item.optString("device_model"),
                    active = item.optBoolean("active"),
                    lastSeen = item.optString("last_seen_at").takeIf { it.isNotBlank() && it != "null" },
                    isDeveloper = item.optBoolean("is_developer", false),
                    isCurrentDeveloper = item.optBoolean("is_current_developer", false)
                )
            }
        }
        val auditModels = (0 until audit.length()).mapNotNull { i ->
            audit.optJSONObject(i)?.let { item ->
                AdminAudit(
                    id = item.optLong("id"),
                    action = item.optString("action"),
                    target = item.optString("target").takeIf { it.isNotBlank() && it != "null" },
                    createdAt = item.optString("created_at")
                )
            }
        }
        AdminOverview(slotModels, deviceModels, auditModels, response.optBoolean("shared_board_enabled", true))
    }

    suspend fun developerAction(action: String, parameters: JSONObject = JSONObject()) = withContext(Dispatchers.IO) {
        val token = identity.adminToken ?: throw CloudApiException("Сессия разработчика завершена")
        request("developer-api", JSONObject().put("action", action).put("parameters", parameters), adminToken = token)
    }

    suspend fun logoutDeveloper() = withContext(Dispatchers.IO) {
        val token = identity.adminToken
        identity.adminToken = null
        if (!token.isNullOrBlank()) {
            runCatching {
                request("developer-api", JSONObject().put("action", "logout"), adminToken = token)
            }
        }
    }

    private suspend fun deviceRequest(
        action: String,
        parameters: JSONObject = JSONObject(),
        allowApplicationError: Boolean = false
    ): JSONObject = withContext(Dispatchers.IO) {
        val token = identity.deviceToken ?: throw CloudApiException("Устройство не подключено к группе")
        request(
            "driver-api",
            JSONObject().put("action", action).put("parameters", parameters),
            deviceToken = token,
            allowApplicationError = allowApplicationError
        )
    }

    private fun request(
        path: String,
        body: JSONObject,
        deviceToken: String? = null,
        adminToken: String? = null,
        allowApplicationError: Boolean = false
    ): JSONObject {
        if (!isConfigured) throw CloudApiException("Не настроено подключение к серверу. Проверьте SUPABASE_URL и SUPABASE_ANON_KEY.")
        val endpoint = URL(BuildConfig.SUPABASE_URL.trimEnd('/') + "/functions/v1/$path")
        if (endpoint.protocol != "https") throw CloudApiException("Сервер должен использовать защищенное HTTPS-соединение")
        val connection = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 18_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("apikey", BuildConfig.SUPABASE_ANON_KEY)
            setRequestProperty("Authorization", "Bearer ${BuildConfig.SUPABASE_ANON_KEY}")
            deviceToken?.let { setRequestProperty("x-device-token", it) }
            adminToken?.let { setRequestProperty("x-admin-token", it) }
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { input -> BufferedReader(InputStreamReader(input)).readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            val errorMessage = json.optString("error").takeIf { it.isNotBlank() }
            if (status == 401 && adminToken != null && (
                    errorMessage.orEmpty().contains("сессия разработчика истекла", ignoreCase = true) ||
                        errorMessage.orEmpty().contains("требуется вход разработчика", ignoreCase = true)
                    )) {
                identity.adminToken = null
            }
            if (status !in 200..299 || (!allowApplicationError && !json.optBoolean("ok", status in 200..299))) {
                val deviceAccessDisabled = deviceToken != null && status == 403 &&
                    errorMessage.orEmpty().contains("доступ к команде временно отключен", ignoreCase = true)
                val authorizationRevoked = deviceToken != null && !deviceAccessDisabled && (
                    status == 401 ||
                        errorMessage.orEmpty().contains("устройство не авторизовано", ignoreCase = true) ||
                        errorMessage.orEmpty().contains("устройство отключено", ignoreCase = true)
                    )
                throw CloudApiException(
                    errorMessage ?: "Ошибка сервера ($status)",
                    deviceAuthorizationRevoked = authorizationRevoked,
                    deviceAccessDisabled = deviceAccessDisabled
                )
            }
            return json
        } finally {
            connection.disconnect()
        }
    }

    class CloudApiException(message: String, val deviceAuthorizationRevoked: Boolean = false, val deviceAccessDisabled: Boolean = false) : Exception(message)
}
