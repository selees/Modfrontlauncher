package com.tossfront.launcher.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

data class LauncherAlarm(
    val id: String,
    val hour: Int,       // 0..23
    val minute: Int,     // 0..59
    val label: String = "기상 알람",
    val enabled: Boolean = true,
    val daysOfWeek: Set<Int> = ALL_DAYS // 1=Mon .. 7=Sun (ISO DayOfWeek)
) {
    fun formatTime24(): String = String.format(Locale.US, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))

    fun formatTimeKr(): String {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val amPm = if (h < 12) "오전" else "오후"
        val h12 = when {
            h == 0 -> 12
            h > 12 -> h - 12
            else -> h
        }
        return String.format(Locale.KOREA, "%s %d:%02d", amPm, h12, m)
    }

    fun formatDaysKr(): String {
        val normalized = daysOfWeek.filter { it in 1..7 }.toSet()
        return when {
            normalized.isEmpty() || normalized.size == 7 -> "매일"
            normalized == WEEKDAYS -> "평일"
            normalized == WEEKEND -> "주말"
            else -> normalized.sorted().joinToString("·") { dayShortKr(it) }
        }
    }

    fun matchesDay(isoDayOfWeek: Int): Boolean {
        return daysOfWeek.isEmpty() || daysOfWeek.contains(isoDayOfWeek)
    }

    fun nextTrigger(from: ZonedDateTime): ZonedDateTime? {
        if (!enabled) return null
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        for (offsetDays in 0..7) {
            val candidate = from.plusDays(offsetDays.toLong())
                .withHour(h)
                .withMinute(m)
                .withSecond(0)
                .withNano(0)
            if (candidate.isAfter(from) && matchesDay(candidate.dayOfWeek.value)) {
                return candidate
            }
        }
        return null
    }

    companion object {
        val ALL_DAYS: Set<Int> = setOf(1, 2, 3, 4, 5, 6, 7)
        val WEEKDAYS: Set<Int> = setOf(1, 2, 3, 4, 5)
        val WEEKEND: Set<Int> = setOf(6, 7)

        fun defaultAlarms(): List<LauncherAlarm> = listOf(
            LauncherAlarm(
                id = "default_morning_0815",
                hour = 8,
                minute = 15,
                label = "기상 알람",
                enabled = true,
                daysOfWeek = ALL_DAYS
            )
        )

        fun dayShortKr(isoDay: Int): String = when (isoDay) {
            1 -> "월"
            2 -> "화"
            3 -> "수"
            4 -> "목"
            5 -> "금"
            6 -> "토"
            7 -> "일"
            else -> ""
        }

        fun toJson(alarms: List<LauncherAlarm>): String {
            val arr = JSONArray()
            alarms.forEach { a ->
                val obj = JSONObject().apply {
                    put("id", a.id)
                    put("hour", a.hour.coerceIn(0, 23))
                    put("minute", a.minute.coerceIn(0, 59))
                    put("label", a.label)
                    put("enabled", a.enabled)
                    val daysArr = JSONArray()
                    a.daysOfWeek.filter { it in 1..7 }.sorted().forEach { daysArr.put(it) }
                    put("days", daysArr)
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        fun fromJson(raw: String?): List<LauncherAlarm> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("id").ifBlank { "alarm_$i" }
                        val hour = obj.optInt("hour", 8).coerceIn(0, 23)
                        val minute = obj.optInt("minute", 15).coerceIn(0, 59)
                        val label = obj.optString("label", "알람")
                        val enabled = obj.optBoolean("enabled", true)
                        val daysArr = obj.optJSONArray("days")
                        val days = mutableSetOf<Int>()
                        if (daysArr != null) {
                            for (j in 0 until daysArr.length()) {
                                val d = daysArr.optInt(j, -1)
                                if (d in 1..7) days.add(d)
                            }
                        }
                        add(
                            LauncherAlarm(
                                id = id,
                                hour = hour,
                                minute = minute,
                                label = label,
                                enabled = enabled,
                                daysOfWeek = if (days.isEmpty()) ALL_DAYS else days
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

object SleepAndAlarmUtils {
    fun isWithinSleepWindow(
        now: ZonedDateTime,
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int
    ): Boolean {
        val nowMin = now.hour * 60 + now.minute
        val startMin = startHour.coerceIn(0, 23) * 60 + startMinute.coerceIn(0, 59)
        val endMin = endHour.coerceIn(0, 23) * 60 + endMinute.coerceIn(0, 59)
        if (startMin == endMin) return false
        return if (startMin < endMin) {
            nowMin in startMin until endMin
        } else {
            // Overnight wrap (e.g., 23:00 -> 06:00)
            nowMin >= startMin || nowMin < endMin
        }
    }

    fun formatHourMinute24(hour: Int, minute: Int): String =
        String.format(Locale.US, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))

    fun nextAlarmSummary(
        alarms: List<LauncherAlarm>,
        snoozeUntilMs: Long?,
        now: ZonedDateTime
    ): String {
        if (snoozeUntilMs != null && snoozeUntilMs > now.toInstant().toEpochMilli()) {
            val zdt = Instant.ofEpochMilli(snoozeUntilMs).atZone(ZoneId.systemDefault())
            return "스누즈 ${formatHourMinute24(zdt.hour, zdt.minute)}"
        }
        val nextPair = alarms
            .mapNotNull { alarm -> alarm.nextTrigger(now)?.let { it to alarm } }
            .minByOrNull { it.first }
            ?: return ""

        val (triggerTime, alarm) = nextPair
        val isToday = triggerTime.toLocalDate() == now.toLocalDate()
        val isTomorrow = triggerTime.toLocalDate() == now.toLocalDate().plusDays(1)
        val prefix = when {
            isToday -> ""
            isTomorrow -> "내일 "
            else -> "${LauncherAlarm.dayShortKr(triggerTime.dayOfWeek.value)} "
        }
        return "$prefix${alarm.formatTime24()}"
    }
}
