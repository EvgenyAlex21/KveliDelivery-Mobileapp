package com.kvelidelivery.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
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
        val checkedPeople: Int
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
    fun recordProcessedList(input: String, people: List<Person>, structured: List<TimeSlotGroup>) {
        val digest = digestFor(input) ?: return
        val history = readHistory().toMutableList()
        val existingIndex = history.indexOfFirst { it.hash == digest }
        if (existingIndex >= 0) {
            val originalTimestamp = history[existingIndex].createdAt
            history[existingIndex] = buildRecord(digest, originalTimestamp, people, structured)
        } else {
            history += buildRecord(digest, System.currentTimeMillis(), people, structured)
        }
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
        val today = LocalDate.now()
        val source = normalizeInput(input)
        if (source.isBlank()) return null
        return sha256("$source|$today")
    }

    @Synchronized
    fun analytics(startInclusiveMillis: Long? = null, endExclusiveMillis: Long? = null): Analytics {
        val records = readHistory().filter { record ->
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
        val days = records.groupBy { Instant.ofEpochMilli(it.createdAt).atZone(ZoneId.systemDefault()).toLocalDate() }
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

    fun summary(): Analytics = analytics()

    private fun readHistory(): List<Record> {
        val json = try {
            JSONArray(prefs.getString(KEY_HISTORY, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        val result = mutableListOf<Record>()
        for (i in 0 until json.length()) {
            val row = json.optJSONObject(i) ?: continue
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
                checkedPeople = row.optInt("checkedPeople")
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
    }
}
