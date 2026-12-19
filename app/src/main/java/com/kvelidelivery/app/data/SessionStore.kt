package com.kvelidelivery.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import com.kvelidelivery.app.cloud.BusinessDayClock

class SessionStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val localBoardPrefs = context.getSharedPreferences(LOCAL_BOARD_PREFS, Context.MODE_PRIVATE)
    private val syncSettingsPrefs = context.getSharedPreferences(SYNC_SETTINGS_PREFS, Context.MODE_PRIVATE)

    data class Session(
        val screen: String,
        val driverNumber: Int?,
        val inputText: String,
        val people: List<Person>,
        val slotMode: SlotMode = SlotMode.AUTO
    )

    fun save(
        screen: String,
        driverNumber: Int?,
        inputText: String,
        people: List<Person>,
        slotMode: SlotMode = SlotMode.AUTO,
        trackDeletions: Boolean = true
    ) {
        val screenToSave = when (screen) {
            "Processing" -> "Result"
            "Finished" -> "Help"
            else -> screen
        }
        val previousIds = if (trackDeletions) readStoredPeopleIds() else emptySet()
        val currentIds = people.map { it.id }.toSet()
        if (trackDeletions) recordDeletedIds(previousIds - currentIds)

        val arr = JSONArray()
        for (p in people) {
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("address", p.address)
                put("district", p.district)
                put("role", p.role)
                put("timeGroup", p.timeGroup)
                put("raw", p.raw)
                put("isDelivered", p.isDelivered)
                put("assignedDriver", p.assignedDriver)
                put("orderIndex", p.orderIndex)
                put("syncUpdatedAt", p.syncUpdatedAt)
            })
        }

        val previousDriver = prefs.getInt(KEY_DRIVER, -1)
        val previousBusinessDay = prefs.getString(KEY_BUSINESS_DAY, null)
        val businessDay = if (driverNumber != null && previousDriver == driverNumber && !previousBusinessDay.isNullOrBlank()) {
            previousBusinessDay
        } else {
            BusinessDayClock.current().toString()
        }
        val now = System.currentTimeMillis()
        val slotModeChanged = prefs.getString(KEY_SLOT_MODE, SlotMode.AUTO.name) != slotMode.name
        val editor = prefs.edit()
            .putString(KEY_SCREEN, screenToSave)
            .putInt(KEY_DRIVER, driverNumber ?: -1)
            .putString(KEY_INPUT, inputText)
            .putString(KEY_PEOPLE, arr.toString())
            .putString(KEY_SLOT_MODE, slotMode.name)
            .putString(KEY_BUSINESS_DAY, businessDay)
            .putLong(KEY_UPDATED_AT, now)
            .remove(KEY_EXTENDED)
        if (slotModeChanged) editor.putLong(KEY_SLOT_MODE_UPDATED_AT, now)
        editor.apply()
    }

    fun load(): Session? {
        if (!prefs.contains(KEY_SCREEN)) return null
        val storedBusinessDay = prefs.getString(KEY_BUSINESS_DAY, null)
        val savedAt = prefs.getLong(KEY_UPDATED_AT, -1L)
        val savedBusinessDay = storedBusinessDay ?: if (savedAt > 0L) {
            val zone = java.time.ZoneId.of("Europe/Moscow")
            BusinessDayClock.current(now = java.time.Instant.ofEpochMilli(savedAt).atZone(zone)).toString()
        } else null
        val isLegacySessionPastReset = savedBusinessDay == null && savedAt <= 0L &&
            !java.time.ZonedDateTime.now(java.time.ZoneId.of("Europe/Moscow"))
                .toLocalTime().isBefore(java.time.LocalTime.of(7, 0))
        if ((savedBusinessDay != null && savedBusinessDay != BusinessDayClock.current().toString()) || isLegacySessionPastReset) {
            clear()
            return null
        }
        val screen = prefs.getString(KEY_SCREEN, null) ?: return null
        val driverNum = prefs.getInt(KEY_DRIVER, -1).let { if (it < 0) null else it }
        val input = prefs.getString(KEY_INPUT, "") ?: ""
        val peopleJson = prefs.getString(KEY_PEOPLE, "[]") ?: "[]"
        val people = mutableListOf<Person>()
        try {
            val arr = JSONArray(peopleJson)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                people.add(
                    Person(
                        id = o.optString("id"),
                        name = if (o.isNull("name")) null else o.optString("name"),
                        address = o.optString("address"),
                        district = if (o.isNull("district") || o.optString("district").isEmpty()) null else o.optString("district"),
                        role = if (o.isNull("role") || o.optString("role").isEmpty()) null else o.optString("role"),
                        timeGroup = o.optString("timeGroup", "23:00"),
                        raw = o.optString("raw"),
                        isDelivered = o.optBoolean("isDelivered", false),
                        assignedDriver = if (o.isNull("assignedDriver")) null else o.optInt("assignedDriver"),
                        orderIndex = o.optInt("orderIndex", 0),
                        syncUpdatedAt = o.optLong("syncUpdatedAt", savedAt.takeIf { it > 0L } ?: System.currentTimeMillis())
                    )
                )
            }
        } catch (_: Exception) {
        }
        val slotMode = when {
            prefs.contains(KEY_SLOT_MODE) -> {
                try {
                    SlotMode.valueOf(prefs.getString(KEY_SLOT_MODE, SlotMode.AUTO.name)!!)
                } catch (_: Exception) {
                    SlotMode.AUTO
                }
            }
            prefs.getBoolean(KEY_EXTENDED, false) -> SlotMode.UNTIL_01
            else -> SlotMode.AUTO
        }
        return Session(screen, driverNum, input, people, slotMode)
    }

    fun exportSyncJson(): JSONObject {
        val session = load() ?: return JSONObject().put("active", false)
        val arr = JSONArray()
        session.people.forEach { person ->
            arr.put(JSONObject().apply {
                put("id", person.id)
                put("name", person.name)
                put("address", person.address)
                put("district", person.district)
                put("role", person.role)
                put("timeGroup", person.timeGroup)
                put("raw", person.raw)
                put("isDelivered", person.isDelivered)
                put("assignedDriver", person.assignedDriver)
                put("orderIndex", person.orderIndex)
                put("syncUpdatedAt", person.syncUpdatedAt)
            })
        }
        return JSONObject().apply {
            put("active", true)
            put("screen", session.screen)
            put("driverNumber", session.driverNumber)
            put("inputText", session.inputText)
            put("people", arr)
            put("slotMode", session.slotMode.name)
            put("businessDay", BusinessDayClock.current().toString())
            put("updatedAt", prefs.getLong(KEY_UPDATED_AT, System.currentTimeMillis()))
        }
    }

    fun importSyncJson(json: JSONObject): Boolean {
        if (!json.optBoolean("active", false)) return false
        val savedDay = json.optString("businessDay")
        if (savedDay.isNotBlank() && savedDay != BusinessDayClock.current().toString()) return false
        val arr = json.optJSONArray("people") ?: JSONArray()
        val restored = mutableListOf<Person>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            restored += Person(
                id = o.optString("id", java.util.UUID.randomUUID().toString()),
                name = if (o.isNull("name")) null else o.optString("name"),
                address = o.optString("address"),
                district = if (o.isNull("district")) null else o.optString("district"),
                role = if (o.isNull("role")) null else o.optString("role"),
                timeGroup = o.optString("timeGroup", "23:00"),
                raw = o.optString("raw"),
                isDelivered = o.optBoolean("isDelivered"),
                assignedDriver = if (o.isNull("assignedDriver")) null else o.optInt("assignedDriver"),
                orderIndex = o.optInt("orderIndex"),
                syncUpdatedAt = o.optLong("syncUpdatedAt", json.optLong("updatedAt", System.currentTimeMillis()))
            )
        }
        val slotMode = runCatching { SlotMode.valueOf(json.optString("slotMode", SlotMode.AUTO.name)) }
            .getOrDefault(SlotMode.AUTO)
        save(
            screen = json.optString("screen", "InputList"),
            driverNumber = json.optInt("driverNumber").takeIf { it in 1..3 },
            inputText = json.optString("inputText"),
            people = restored,
            slotMode = slotMode,
            trackDeletions = false
        )
        setActiveSessionMode(shared = false)
        setPersonalPlanningSlotMode(slotMode)
        return true
    }

    fun isSharedBoardEnabled(): Boolean = syncSettingsPrefs.getBoolean(KEY_SHARED_BOARD_ENABLED, true)

    fun setSharedBoardEnabled(enabled: Boolean) {
        syncSettingsPrefs.edit().putBoolean(KEY_SHARED_BOARD_ENABLED, enabled).apply()
    }

    fun setActiveSessionMode(shared: Boolean) {
        prefs.edit().putString(KEY_ACTIVE_SESSION_MODE, if (shared) MODE_SHARED else MODE_PERSONAL).apply()
    }

    fun activeSessionMode(): String? = prefs.getString(KEY_ACTIVE_SESSION_MODE, null)

    fun isActivePersonalSession(): Boolean = activeSessionMode() == MODE_PERSONAL

    fun hasMigratedLegacyEmployeeBase(): Boolean =
        syncSettingsPrefs.getBoolean(KEY_LEGACY_EMPLOYEE_BASE_MIGRATED, false)

    fun markLegacyEmployeeBaseMigrated() {
        syncSettingsPrefs.edit().putBoolean(KEY_LEGACY_EMPLOYEE_BASE_MIGRATED, true).apply()
    }

    fun preferServerBoardOnNextSync(): Boolean = syncSettingsPrefs.getBoolean(KEY_PREFER_SERVER_BOARD, false)

    fun setPreferServerBoardOnNextSync(value: Boolean) {
        syncSettingsPrefs.edit().putBoolean(KEY_PREFER_SERVER_BOARD, value).apply()
    }

    fun personalPlanningSlotMode(fallback: SlotMode = SlotMode.AUTO): SlotMode {
        val stored = syncSettingsPrefs.getString(KEY_PERSONAL_PLANNING_SLOT_MODE, null)
        return runCatching {
            if (stored.isNullOrBlank()) fallback else SlotMode.valueOf(stored)
        }.getOrDefault(fallback)
    }

    fun setPersonalPlanningSlotMode(mode: SlotMode) {
        syncSettingsPrefs.edit().putString(KEY_PERSONAL_PLANNING_SLOT_MODE, mode.name).apply()
    }

    fun sharedTripFinishedSinceLastModeSwitch(): Boolean =
        syncSettingsPrefs.getBoolean(KEY_SHARED_TRIP_FINISHED_SINCE_SWITCH, false)

    fun setSharedTripFinishedSinceLastModeSwitch(value: Boolean) {
        syncSettingsPrefs.edit().putBoolean(KEY_SHARED_TRIP_FINISHED_SINCE_SWITCH, value).apply()
    }

    fun backupLocalBoard(force: Boolean = false): Boolean {
        if (activeSessionMode() == MODE_SHARED) return false
        if (!force && localBoardPrefs.contains(KEY_LOCAL_BOARD_SNAPSHOT)) return true
        val snapshot = exportSyncJson()
        if (!snapshot.optBoolean("active", false)) {
            if (!force) return false
            snapshot.put("active", true)
                .put("businessDay", BusinessDayClock.current().toString())
                .put("inputText", "")
                .put("people", JSONArray())
                .put("slotMode", SlotMode.AUTO.name)
                .put("updatedAt", System.currentTimeMillis())
        }
        snapshot.put(KEY_LOCAL_SNAPSHOT_KIND, MODE_PERSONAL)
        snapshot.put(KEY_LOCAL_SNAPSHOT_VERSION, LOCAL_SNAPSHOT_VERSION)
        localBoardPrefs.edit().putString(KEY_LOCAL_BOARD_SNAPSHOT, snapshot.toString()).apply()
        return true
    }

    fun restoreLocalBoard(): Boolean {
        val raw = localBoardPrefs.getString(KEY_LOCAL_BOARD_SNAPSHOT, null) ?: return false
        val snapshot = runCatching { JSONObject(raw) }.getOrNull()
        val isVerifiedPersonalSnapshot = snapshot != null &&
            snapshot.optString(KEY_LOCAL_SNAPSHOT_KIND) == MODE_PERSONAL &&
            snapshot.optInt(KEY_LOCAL_SNAPSHOT_VERSION, 0) >= LOCAL_SNAPSHOT_VERSION
        if (!isVerifiedPersonalSnapshot) {
            localBoardPrefs.edit().remove(KEY_LOCAL_BOARD_SNAPSHOT).apply()
            return false
        }
        val restored = importSyncJson(snapshot!!)
        if (!restored) {
            localBoardPrefs.edit().remove(KEY_LOCAL_BOARD_SNAPSHOT).apply()
        }
        return restored
    }

    fun clearLocalBoardBackup() {
        localBoardPrefs.edit().remove(KEY_LOCAL_BOARD_SNAPSHOT).apply()
    }

    fun lastUpdatedAt(): Long = prefs.getLong(KEY_UPDATED_AT, 0L)

    fun exportBoardJson(): JSONObject {
        val session = load()
        val arr = JSONArray()
        session?.people?.forEach { person ->
            arr.put(JSONObject().apply {
                put("id", person.id)
                put("name", person.name)
                put("address", person.address)
                put("district", person.district)
                put("role", person.role)
                put("timeGroup", person.timeGroup)
                put("raw", person.raw)
                put("isDelivered", person.isDelivered)
                put("assignedDriver", person.assignedDriver)
                put("orderIndex", person.orderIndex)
                put("syncUpdatedAt", person.syncUpdatedAt)
            })
        }
        val updatedAt = lastUpdatedAt().takeIf { it > 0L } ?: System.currentTimeMillis()
        return JSONObject().apply {
            put("active", true)
            put("businessDay", BusinessDayClock.current().toString())
            put("people", arr)
            put("sourceText", session?.inputText.orEmpty())
            put("sourceRevision", prefs.getLong(KEY_SOURCE_REVISION, 0L))
            put("tombstones", readTombstones())
            put("slotMode", session?.slotMode?.name ?: SlotMode.AUTO.name)
            put("slotModeUpdatedAt", prefs.getLong(KEY_SLOT_MODE_UPDATED_AT, 0L))
            put("updatedAt", updatedAt)
            put("adminClearAt", prefs.getLong(KEY_ADMIN_CLEAR_AT, 0L))
        }
    }

    fun exportBoardJson(peopleOverride: List<Person>, sourceTextOverride: String, slotModeOverride: SlotMode): JSONObject {
        val payload = exportBoardJson()
        val arr = JSONArray()
        peopleOverride.forEach { person ->
            arr.put(JSONObject().apply {
                put("id", person.id)
                put("name", person.name)
                put("address", person.address)
                put("district", person.district)
                put("role", person.role)
                put("timeGroup", person.timeGroup)
                put("raw", person.raw)
                put("isDelivered", person.isDelivered)
                put("assignedDriver", person.assignedDriver)
                put("orderIndex", person.orderIndex)
                put("syncUpdatedAt", person.syncUpdatedAt)
            })
        }
        val now = System.currentTimeMillis()
        payload.put("people", arr)
            .put("sourceText", sourceTextOverride)
            .put("slotMode", slotModeOverride.name)
            .put("slotModeUpdatedAt", now)
            .put("updatedAt", now)
        return payload
    }

    fun setCorrectionState(active: Boolean, previousSource: String? = null) {
        val edit = syncSettingsPrefs.edit().putBoolean(KEY_CORRECTION_MODE, active)
        if (active) edit.putString(KEY_CORRECTION_PREVIOUS_SOURCE, previousSource.orEmpty())
        else edit.remove(KEY_CORRECTION_PREVIOUS_SOURCE)
        edit.apply()
    }

    fun isCorrectionMode(): Boolean = syncSettingsPrefs.getBoolean(KEY_CORRECTION_MODE, false)
    fun correctionPreviousSource(): String? = syncSettingsPrefs.getString(KEY_CORRECTION_PREVIOUS_SOURCE, null)

    fun importBoardJson(json: JSONObject, driverNumber: Int): Boolean {
        if (activeSessionMode() == MODE_PERSONAL) return false
        if (!json.optBoolean("active", true)) return false
        val savedDay = json.optString("businessDay")
        if (savedDay.isNotBlank() && savedDay != BusinessDayClock.current().toString()) return false
        val arr = json.optJSONArray("people") ?: JSONArray()
        val restored = mutableListOf<Person>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            restored += Person(
                id = id,
                name = if (o.isNull("name")) null else o.optString("name"),
                address = o.optString("address"),
                district = if (o.isNull("district")) null else o.optString("district"),
                role = if (o.isNull("role")) null else o.optString("role"),
                timeGroup = o.optString("timeGroup", "23:00"),
                raw = o.optString("raw"),
                isDelivered = o.optBoolean("isDelivered"),
                assignedDriver = if (o.isNull("assignedDriver")) null else o.optInt("assignedDriver"),
                orderIndex = o.optInt("orderIndex"),
                syncUpdatedAt = o.optLong("syncUpdatedAt", json.optLong("updatedAt", System.currentTimeMillis()))
            )
        }
        val current = load()
        val adminClearAt = json.optLong("adminClearAt", 0L)
        val previousAdminClearAt = prefs.getLong(KEY_ADMIN_CLEAR_AT, 0L)
        val inputAfterImport = if (adminClearAt > previousAdminClearAt) "" else
            json.optString("sourceText").takeIf { it.isNotBlank() } ?: current?.inputText.orEmpty()
        val localSlotMode = current?.slotMode ?: SlotMode.AUTO
        val remoteSlotMode = runCatching {
            SlotMode.valueOf(json.optString("slotMode", localSlotMode.name))
        }.getOrDefault(localSlotMode)
        val remoteSlotModeUpdatedAt = json.optLong("slotModeUpdatedAt", 0L)
        val localSlotModeUpdatedAt = prefs.getLong(KEY_SLOT_MODE_UPDATED_AT, 0L)
        val resolvedSlotMode = if (restored.isNotEmpty() || remoteSlotModeUpdatedAt > localSlotModeUpdatedAt) {
            remoteSlotMode
        } else {
            localSlotMode
        }
        save(
            screen = if (restored.isNotEmpty()) "Result" else current?.screen ?: "InputList",
            driverNumber = driverNumber,
            inputText = inputAfterImport,
            people = restored,
            slotMode = resolvedSlotMode,
            trackDeletions = false
        )
        val remoteTombstones = json.optJSONArray("tombstones") ?: JSONArray()
        prefs.edit()
            .putString(KEY_SYNC_TOMBSTONES, remoteTombstones.toString())
            .putLong(KEY_SOURCE_REVISION, json.optLong("sourceRevision", 0L))
            .putLong(KEY_SLOT_MODE_UPDATED_AT, json.optLong("slotModeUpdatedAt", 0L))
            .putLong(KEY_ADMIN_CLEAR_AT, adminClearAt)
            .putString(KEY_ACTIVE_SESSION_MODE, MODE_SHARED)
            .apply()
        return true
    }

    fun importLegacyBoardJson(payloads: List<JSONObject>, driverNumber: Int): Boolean {
        if (activeSessionMode() == MODE_PERSONAL) return false
        val latestById = linkedMapOf<String, Person>()
        fun addPeople(array: JSONArray?, fallbackUpdatedAt: Long, fallbackDriver: Int) {
            if (array == null) return
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank()) continue
                val item = Person(
                    id = id,
                    name = if (o.isNull("name")) null else o.optString("name"),
                    address = o.optString("address"),
                    district = if (o.isNull("district")) null else o.optString("district"),
                    role = if (o.isNull("role")) null else o.optString("role"),
                    timeGroup = o.optString("timeGroup", "23:00"),
                    raw = o.optString("raw"),
                    isDelivered = o.optBoolean("isDelivered"),
                    assignedDriver = if (o.isNull("assignedDriver")) fallbackDriver else o.optInt("assignedDriver"),
                    orderIndex = o.optInt("orderIndex"),
                    syncUpdatedAt = o.optLong("syncUpdatedAt", fallbackUpdatedAt)
                )
                val previous = latestById[id]
                if (previous == null || item.syncUpdatedAt >= previous.syncUpdatedAt) latestById[id] = item
            }
        }
        payloads.forEach { payload ->
            if (payload.optBoolean("active", false) && payload.optString("businessDay") == BusinessDayClock.current().toString()) {
                val fallbackDriver = payload.optInt("driverNumber", driverNumber).takeIf { it in 1..3 } ?: driverNumber
                addPeople(payload.optJSONArray("people"), payload.optLong("updatedAt", 0L), fallbackDriver)
            }
        }
        val local = load()
        local?.people?.forEach { person ->
            val localOwner = person.assignedDriver ?: (local.driverNumber ?: driverNumber)
            val ownedPerson = if (person.assignedDriver == null) person.copy(assignedDriver = localOwner) else person
            val previous = latestById[ownedPerson.id]
            if (previous == null || ownedPerson.syncUpdatedAt >= previous.syncUpdatedAt) latestById[ownedPerson.id] = ownedPerson
        }
        val merged = latestById.values.sortedBy { it.orderIndex }
        if (merged.isEmpty() && local == null && payloads.isEmpty()) return false
        save(
            screen = if (merged.isNotEmpty()) "Result" else "InputList",
            driverNumber = driverNumber,
            inputText = local?.inputText ?: "",
            people = merged,
            slotMode = local?.slotMode ?: SlotMode.AUTO,
            trackDeletions = false
        )
        prefs.edit().putLong(KEY_SOURCE_REVISION, 0L).apply()
        return true
    }

    private fun readStoredPeopleIds(): Set<String> {
        val raw = prefs.getString(KEY_PEOPLE, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            buildSet<String> { for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }?.let { add(it) } }
        }.getOrDefault(emptySet())
    }

    private fun recordDeletedIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        val current = readTombstones()
        val byId = linkedMapOf<String, Long>()
        for (i in 0 until current.length()) {
            val item = current.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (id.isNotBlank()) byId[id] = maxOf(byId[id] ?: 0L, item.optLong("deletedAt"))
        }
        val now = System.currentTimeMillis()
        ids.forEach { byId[it] = now }
        val updated = JSONArray()
        byId.forEach { (id, time) -> updated.put(JSONObject().put("id", id).put("deletedAt", time)) }
        prefs.edit().putString(KEY_SYNC_TOMBSTONES, updated.toString()).apply()
    }

    private fun readTombstones(): JSONArray = runCatching {
        JSONArray(prefs.getString(KEY_SYNC_TOMBSTONES, "[]") ?: "[]")
    }.getOrDefault(JSONArray())

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "razvoz_kveli_session"
        private const val LOCAL_BOARD_PREFS = "kveli_local_board_backup"
        private const val SYNC_SETTINGS_PREFS = "kveli_sync_settings"
        private const val KEY_LOCAL_BOARD_SNAPSHOT = "local_board_snapshot"
        private const val KEY_SHARED_BOARD_ENABLED = "shared_board_enabled"
        private const val KEY_ACTIVE_SESSION_MODE = "active_session_mode"
        private const val KEY_LOCAL_SNAPSHOT_KIND = "localSnapshotKind"
        private const val KEY_LOCAL_SNAPSHOT_VERSION = "localSnapshotVersion"
        private const val MODE_SHARED = "shared"
        private const val MODE_PERSONAL = "personal"
        private const val LOCAL_SNAPSHOT_VERSION = 3
        private const val KEY_LEGACY_EMPLOYEE_BASE_MIGRATED = "legacy_employee_base_migrated_v1"
        private const val KEY_PREFER_SERVER_BOARD = "prefer_server_board_next_sync"
        private const val KEY_PERSONAL_PLANNING_SLOT_MODE = "personal_planning_slot_mode"
        private const val KEY_SHARED_TRIP_FINISHED_SINCE_SWITCH = "shared_trip_finished_since_switch"
        private const val KEY_CORRECTION_MODE = "shared_source_correction_mode"
        private const val KEY_CORRECTION_PREVIOUS_SOURCE = "shared_source_correction_previous"
        private const val KEY_SCREEN = "screen"
        private const val KEY_DRIVER = "driver"
        private const val KEY_INPUT = "input"
        private const val KEY_PEOPLE = "people"
        private const val KEY_EXTENDED = "extended_slots"
        private const val KEY_SLOT_MODE = "slot_mode"
        private const val KEY_BUSINESS_DAY = "business_day"
        private const val KEY_UPDATED_AT = "updated_at"
        private const val KEY_SYNC_TOMBSTONES = "sync_tombstones"
        private const val KEY_SOURCE_REVISION = "shared_source_revision"
        private const val KEY_SLOT_MODE_UPDATED_AT = "slot_mode_updated_at"
        private const val KEY_ADMIN_CLEAR_AT = "admin_clear_at"
    }
}
