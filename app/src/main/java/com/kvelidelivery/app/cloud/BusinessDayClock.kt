package com.kvelidelivery.app.cloud

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

object BusinessDayClock {
    val zoneId: ZoneId = ZoneId.of("Europe/Moscow")
    private val resetTime: LocalTime = LocalTime.of(7, 0)

    fun current(zoneId: ZoneId = BusinessDayClock.zoneId, now: ZonedDateTime = ZonedDateTime.now(zoneId)): LocalDate {
        val local = now.withZoneSameInstant(zoneId)
        return if (local.toLocalTime().isBefore(resetTime)) local.toLocalDate().minusDays(1)
        else local.toLocalDate()
    }
}
