package com.superline.core.personal

import java.time.DayOfWeek
import java.time.LocalDate

/** Patient-facing dates: "2026-12-01 07:30" reads as "12月1日 周二 07:30", a bare "2026-11-23" as "11月23日". */
object PatientDates {
    private val iso = Regex("""(?<!\d)(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:?\d{2})?)?(?!\d)""")
    private val week = mapOf(
        DayOfWeek.MONDAY to "周一", DayOfWeek.TUESDAY to "周二", DayOfWeek.WEDNESDAY to "周三", DayOfWeek.THURSDAY to "周四",
        DayOfWeek.FRIDAY to "周五", DayOfWeek.SATURDAY to "周六", DayOfWeek.SUNDAY to "周日",
    )

    fun plain(text: String): String = if ('-' !in text) text else iso.replace(text) { m ->
        val (y, mo, d, h, mi) = m.destructured
        val date = runCatching { LocalDate.of(y.toInt(), mo.toInt(), d.toInt()) }.getOrNull() ?: return@replace m.value
        val day = "${date.monthValue}月${date.dayOfMonth}日"
        if (h.isEmpty()) day else "$day ${week.getValue(date.dayOfWeek)} $h:$mi"
    }
}
