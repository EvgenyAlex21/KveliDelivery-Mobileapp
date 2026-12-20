package com.kvelidelivery.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import com.kvelidelivery.app.cloud.BusinessDayClock
import java.time.ZoneId
import java.util.Locale

class DeliveryStatsStore(context: Context) {
    private val prefs = context.getSharedPreferences("kveli_delivery_stats", Context.MODE_PRIVATE)

    data class DailyPoint(
        val date: LocalDate,
        val lists: Int,
        val people: Int
    )

    data class Record(
        val hash: String,
        val createdAt: Long,
        val people: Int,
        val driver1: Int,
        val driver2: Int,
        val driver3: Int,
        val districts: Map<String, Int>,
        val timeSlots: Map<String, Int>,
        val roles: Map<String, Int>,
        val unassigned: Int,
        val unknownDistrict: Int,
        val unknownRole: Int,
        val checkedPeople: Int,
        val sharedBoardRecord: Boolean = false,
        val supersededAt: Long = 0L,
        val updatedAt: Long = 0L
    )

    data class Analytics(
        val uniqueLists: Int,
        val totalPeople: Int,
        val driver1: Int,
        val driver2: Int,
        val driver3: Int,
        val districts: Map<String, Int>,
        val timeSlots: Map<String, Int>,
        val roles: Map<String, Int>,
        val unassignedPeople: Int,
        val unknownDistrictPeople: Int,
        val unknownRolePeople: Int,
        val checkedPeople: Int,
        val activeDays: Int,
        val averagePeoplePerList: Double,
        val averagePeoplePerDay: Double,
        val largestList: Int,
        val largestListDate: Long?,
        val daily: List<DailyPoint>
    ) {
        val assignedPeople: Int get() = driver1 + driver2 + driver3
        val activePeople: Int get() = (totalPeople - checkedPeople).coerceAtLeast(0)
        val averageListsPerDay: Double get() = if (activeDays == 0) 0.0 else uniqueLists.toDouble() / activeDays
    }

    @Synchronized
    fun recordProcessedList(
        input: String,
        people: List<Person>,
        structured: List<TimeSlotGroup>,
        sharedBoard: Boolean = false
    ) {
        val digest = digestFor(input) ?: return
        val now = System.currentTimeMillis()
        val history = readHistory().toMutableList()
        val existingIndex = history.indexOfFirst {
            it.hash == digest && it.sharedBoardRecord == sharedBoard
        }
        if (existingIndex >= 0) {
            val previous = history[existingIndex]
            history[existingIndex] = buildRecord(digest, previous.createdAt, people, structured).copy(
                sharedBoardRecord = sharedBoard,
                supersededAt = 0L,
                updatedAt = now
            )
        } else {
            history += buildRecord(digest, now, people, structured).copy(
                sharedBoardRecord = sharedBoard,
                updatedAt = now
            )
        }
        prefs.edit().putString(KEY_HISTORY, encode(history)).apply()
    }

    @Synchronized
    fun supersedeProcessedList(input: String) {
        val digest = digestFor(input) ?: return
        val now = System.currentTimeMillis()
        val history = readHistory().toMutableList()
        val index = history.indexOfFirst { it.hash == digest && it.sharedBoardRecord }
        if (index < 0) return
        history[index] = history[index].copy(supersededAt = now, updatedAt = now)
        prefs.edit().putString(KEY_HISTORY, encode(history)).apply()
    }

    private fun buildRecord(
        digest: String,
        createdAt: Long,
        people: List<Person>,
        structured: List<TimeSlotGroup>
    ): Record {
        val distinctPeople = people.distinctBy { it.id }
        val driverPersonIds = Driver.entries.associate { it.number to mutableSetOf<String>() }
        structured.forEach { slot ->
            slot.drivers.forEach { section ->
                driverPersonIds[section.driver.number]?.addAll(
                    section.districts.flatMap { it.people }.filter { !it.isDelivered }.map { it.id }
                )
            }
        }
        val assignedIds = driverPersonIds.values.flatten().toSet()
        val byDriver = driverPersonIds.mapValues { it.value.size }
        return Record(
            hash = digest,
            createdAt = createdAt,
            people = distinctPeople.size,
            driver1 = byDriver[Driver.ONE.number] ?: 0,
            driver2 = byDriver[Driver.TWO.number] ?: 0,
            driver3 = byDriver[Driver.THREE.number] ?: 0,
            districts = distinctPeople.groupingBy { it.district?.trim()?.takeIf(String::isNotBlank) ?: "Не определен" }.eachCount(),
            timeSlots = distinctPeople.groupingBy { it.timeGroup.trim().ifBlank { "Без времени" } }.eachCount(),
            roles = distinctPeople.groupingBy { it.role?.trim()?.takeIf(String::isNotBlank) ?: "Без роли" }.eachCount(),
            unassigned = (distinctPeople.count { !it.isDelivered } - assignedIds.size).coerceAtLeast(0),
            unknownDistrict = distinctPeople.count { it.district.isNullOrBlank() },
            unknownRole = distinctPeople.count { it.role.isNullOrBlank() },
            checkedPeople = distinctPeople.count { it.isDelivered }
        )
    }

    private fun digestFor(input: String): String? {
        val today = BusinessDayClock.current()
        val source = normalizeInput(input)
        if (source.isBlank()) return null
        return sha256("$source|$today")
    }

    @Synchronized
    fun analytics(
        startInclusiveMillis: Long? = null,
        endExclusiveMillis: Long? = null,
        sharedBoard: Boolean = true
    ): Analytics {
        val sharedResetAt = prefs.getLong(KEY_SHARED_RESET_AT, 0L)
        val records = readHistory().filter { record ->
            record.sharedBoardRecord == sharedBoard && record.supersededAt == 0L &&
                (!sharedBoard || sharedResetAt <= 0L || record.updatedAt > sharedResetAt) &&
                (startInclusiveMillis == null || record.createdAt >= startInclusiveMillis) &&
                (endExclusiveMillis == null || record.createdAt < endExclusiveMillis)
        }

        val lists = records.size
        val people = records.sumOf { it.people }
        val d1 = records.sumOf { it.driver1 }
        val d2 = records.sumOf { it.driver2 }
        val d3 = records.sumOf { it.driver3 }
        val districts = mergeCounts(records.map { it.districts })
        val timeSlots = mergeCounts(records.map { it.timeSlots })
        val roles = mergeCounts(records.map { it.roles })
        val days = records.groupBy { Instant.ofEpochMilli(it.createdAt).atZone(ZoneId.of("Europe/Moscow")).toLocalDate() }
            .toSortedMap()
        val daily = days.map { (date, dayRecords) ->
            DailyPoint(date, dayRecords.size, dayRecords.sumOf { it.people })
        }
        val peak = records.maxByOrNull { it.people }

        return Analytics(
            uniqueLists = lists,
            totalPeople = people,
            driver1 = d1,
            driver2 = d2,
            driver3 = d3,
            districts = districts,
            timeSlots = timeSlots,
            roles = roles,
            unassignedPeople = records.sumOf { it.unassigned },
            unknownDistrictPeople = records.sumOf { it.unknownDistrict },
            unknownRolePeople = records.sumOf { it.unknownRole },
            checkedPeople = records.sumOf { it.checkedPeople },
            activeDays = days.size,
            averagePeoplePerList = if (lists == 0) 0.0 else people.toDouble() / lists,
            averagePeoplePerDay = if (days.isEmpty()) 0.0 else people.toDouble() / days.size,
            largestList = peak?.people ?: 0,
            largestListDate = peak?.createdAt,
            daily = daily
        )
    }

    @Synchronized
    fun exportSyncJson(): JSONArray = JSONArray().apply {
        val resetAt = prefs.getLong(KEY_SHARED_RESET_AT, 0L)
        if (resetAt > 0L) {
            put(JSONObject().apply {
                put("hash", SYNC_RESET_HASH)
                put("_adminResetAt", resetAt)
                put("createdAt", resetAt)
                put("updatedAt", resetAt)
                put("sharedBoardRecord", true)
            })
        }
        readHistory().filter { it.sharedBoardRecord && (resetAt <= 0L || it.updatedAt > resetAt) }
            .forEach { record ->
                val encodedRecord = JSONArray(encode(listOf(record))).optJSONObject(0)
                if (encodedRecord != null) put(encodedRecord)
            }
    }

    @Synchronized
    fun mergeSyncJson(remote: JSONArray) {
        val remoteResetAt = (0 until remote.length()).mapNotNull { index ->
            remote.optJSONObject(index)?.takeIf { it.optString("hash") == SYNC_RESET_HASH }
                ?.optLong("_adminResetAt")
        }.maxOrNull() ?: 0L
        val resetAt = maxOf(prefs.getLong(KEY_SHARED_RESET_AT, 0L), remoteResetAt)
        if (resetAt > prefs.getLong(KEY_SHARED_RESET_AT, 0L)) {
            prefs.edit().putLong(KEY_SHARED_RESET_AT, resetAt).apply()
        }
        val merged = linkedMapOf<String, Record>()
        readHistory().filter { !it.sharedBoardRecord || resetAt <= 0L || it.updatedAt > resetAt }
            .forEach { merged[recordKey(it)] = it }
        for (i in 0 until remote.length()) {
            val row = remote.optJSONObject(i) ?: continue
            val hash = row.optString("hash")
            if (hash == SYNC_RESET_HASH || hash.isBlank()) continue
            val total = row.optInt("people")
            val incoming = Record(
                hash = hash,
                createdAt = row.optLong("createdAt"),
                people = total,
                driver1 = row.optInt("driver1"),
                driver2 = row.optInt("driver2"),
                driver3 = row.optInt("driver3"),
                districts = readCountMap(row.optJSONObject("districts")),
                timeSlots = readCountMap(row.optJSONObject("timeSlots")),
                roles = readCountMap(row.optJSONObject("roles")),
                unassigned = row.optInt("unassigned", (total - row.optInt("driver1") - row.optInt("driver2") - row.optInt("driver3")).coerceAtLeast(0)),
                unknownDistrict = row.optInt("unknownDistrict"),
                unknownRole = row.optInt("unknownRole"),
                checkedPeople = row.optInt("checkedPeople"),
                sharedBoardRecord = row.optBoolean("sharedBoardRecord", false),
                supersededAt = row.optLong("supersededAt", 0L),
                updatedAt = row.optLong("updatedAt", row.optLong("createdAt"))
            )
            if (!incoming.sharedBoardRecord || (resetAt > 0L && incoming.updatedAt <= resetAt)) continue
            val key = recordKey(incoming)
            val previous = merged[key]
            if (previous == null || incoming.updatedAt > previous.updatedAt) merged[key] = incoming
        }
        prefs.edit().putString(KEY_HISTORY, encode(merged.values.sortedBy { it.createdAt })).apply()
    }

    @Synchronized
    fun applySharedResetMarker(resetAt: Long) {
        if (resetAt <= 0L) return
        val effectiveResetAt = maxOf(prefs.getLong(KEY_SHARED_RESET_AT, 0L), resetAt)
        prefs.edit().putLong(KEY_SHARED_RESET_AT, effectiveResetAt).apply()
        val retained = readHistory().filter { !it.sharedBoardRecord || it.updatedAt > effectiveResetAt }
        prefs.edit().putString(KEY_HISTORY, encode(retained)).apply()
    }

    fun summary(sharedBoard: Boolean = true): Analytics = analytics(sharedBoard = sharedBoard)

    private fun recordKey(record: Record): String = "${record.hash}|${if (record.sharedBoardRecord) "shared" else "personal"}"

    private fun readHistory(): List<Record> {
        val json = try {
            JSONArray(prefs.getString(KEY_HISTORY, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        val result = mutableListOf<Record>()
        for (i in 0 until json.length()) {
            val row = json.optJSONObject(i) ?: continue
            if (row.optString("hash") == SYNC_RESET_HASH) continue
            val total = row.optInt("people")
            val d1 = row.optInt("driver1")
            val d2 = row.optInt("driver2")
            val d3 = row.optInt("driver3")
            result += Record(
                hash = row.optString("hash"),
                createdAt = row.optLong("createdAt"),
                people = total,
                driver1 = d1,
                driver2 = d2,
                driver3 = d3,
                districts = readCountMap(row.optJSONObject("districts")),
                timeSlots = readCountMap(row.optJSONObject("timeSlots")),
                roles = readCountMap(row.optJSONObject("roles")),
                unassigned = row.optInt("unassigned", (total - d1 - d2 - d3).coerceAtLeast(0)),
                unknownDistrict = row.optInt("unknownDistrict"),
                unknownRole = row.optInt("unknownRole"),
                checkedPeople = row.optInt("checkedPeople"),
                sharedBoardRecord = if (row.has("sharedBoardRecord")) row.optBoolean("sharedBoardRecord") else true,
                supersededAt = row.optLong("supersededAt", 0L),
                updatedAt = row.optLong("updatedAt", row.optLong("createdAt"))
            )
        }
        return result
    }

    private fun encode(records: List<Record>): String {
        val array = JSONArray()
        records.forEach { record ->
            array.put(JSONObject().apply {
                put("hash", record.hash)
                put("createdAt", record.createdAt)
                put("people", record.people)
                put("driver1", record.driver1)
                put("driver2", record.driver2)
                put("driver3", record.driver3)
                put("districts", writeCountMap(record.districts))
                put("timeSlots", writeCountMap(record.timeSlots))
                put("roles", writeCountMap(record.roles))
                put("unassigned", record.unassigned)
                put("unknownDistrict", record.unknownDistrict)
                put("unknownRole", record.unknownRole)
                put("checkedPeople", record.checkedPeople)
                put("sharedBoardRecord", record.sharedBoardRecord)
                put("supersededAt", record.supersededAt)
                put("updatedAt", record.updatedAt.takeIf { it > 0L } ?: record.createdAt)
            })
        }
        return array.toString()
    }

    private fun writeCountMap(values: Map<String, Int>): JSONObject = JSONObject().apply {
        values.forEach { (key, value) -> put(key, value) }
    }

    private fun readCountMap(json: JSONObject?): Map<String, Int> {
        if (json == null) return emptyMap()
        val result = linkedMapOf<String, Int>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result[key] = json.optInt(key)
        }
        return result
    }

    private fun mergeCounts(maps: List<Map<String, Int>>): Map<String, Int> {
        val result = linkedMapOf<String, Int>()
        maps.forEach { map ->
            map.forEach { (key, value) -> result[key] = (result[key] ?: 0) + value }
        }
        return result.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase(Locale("ru")) }
        ).associate { it.key to it.value }
    }

    private fun normalizeInput(input: String): String = input.lowercase(Locale("ru"))
        .replace('ё', 'е')
        .replace(Regex("\\[\\d{2}\\.\\d{2}\\.\\d{4}\\s+\\d{1,2}:\\d{2}\\]"), " ")
        .replace(Regex("[\\p{So}\\p{Cn}\\p{Cs}\\p{Sk}]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    companion object {
        private const val KEY_HISTORY = "unique_list_history"
        private const val KEY_SHARED_RESET_AT = "shared_admin_reset_at"
        private const val SYNC_RESET_HASH = "__kveli_admin_reset__"
    }
}
