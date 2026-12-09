package io.github.cstone1983.homebrain

import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

object Dates {
    private val short = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
    private val withYear = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    fun parse(s: String): LocalDate? = try {
        if (s.length >= 10) LocalDate.parse(s.substring(0, 10)) else null
    } catch (e: Exception) {
        null
    }

    /** "Mon, Dec 8" this year and next, "Dec 8, 2024" otherwise. */
    fun show(s: String, today: LocalDate = LocalDate.now()): String {
        val d = parse(s) ?: return s
        return if (d.year == today.year || d.year == today.year + 1 && d.isBefore(today.plusMonths(6))) d.format(short) else d.format(withYear)
    }

    /** How a due date reads on the Today screen. */
    fun due(s: String, today: LocalDate = LocalDate.now()): String {
        val d = parse(s) ?: return ""
        val n = ChronoUnit.DAYS.between(today, d)
        return when {
            n == 0L -> "due today"
            n == 1L -> "due tomorrow"
            n == -1L -> "1 day overdue"
            n < 0 -> "${-n} days overdue"
            n < 7 -> "due in $n days"
            else -> "due ${show(s, today)}"
        }
    }

    /** "Dec 8, 3:04 PM" for history times (server sends ISO timestamps). */
    fun stamp(s: String): String = try {
        OffsetDateTime.parse(s).atZoneSameInstant(java.time.ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US))
    } catch (e: Exception) {
        s.take(16).replace('T', ' ')
    }

    /** "17:15" -> "5:15 PM". */
    fun clock(hhmm: String): String {
        val t = parseTime(hhmm) ?: return hhmm
        val (h, m) = t.split(":").map { it.toInt() }
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "%d:%02d %s".format(Locale.US, h12, m, if (h < 12) "AM" else "PM")
    }

    /** What someone types for a time ("5:15 pm", "17:15", "7am", "0730") as "HH:MM", or null. */
    fun parseTime(input: String): String? {
        val s = input.trim().lowercase(Locale.US).replace(".", "").replace(" ", "")
        if (s.isEmpty()) return null
        val m = Regex("^(\\d{1,2})(?::?(\\d{2}))?(am|pm|a|p)?$").matchEntire(s) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        val ap = m.groupValues[3]
        if (min > 59) return null
        if (ap.isNotEmpty()) {
            if (h !in 1..12) return null
            if (ap.startsWith("p") && h != 12) h += 12
            if (ap.startsWith("a") && h == 12) h = 0
        }
        if (h > 23) return null
        return "%02d:%02d".format(Locale.US, h, min)
    }
}
