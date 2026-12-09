package io.github.cstone1983.homebrain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class DatesTest {
    private val today = LocalDate.of(2026, 12, 8)

    @Test
    fun dueWording() {
        assertEquals("due today", Dates.due("2026-12-08", today))
        assertEquals("due tomorrow", Dates.due("2026-12-09", today))
        assertEquals("due in 3 days", Dates.due("2026-12-11", today))
        assertEquals("1 day overdue", Dates.due("2026-12-07", today))
        assertEquals("10 days overdue", Dates.due("2026-11-28", today))
        assertEquals("due Mon, Dec 21", Dates.due("2026-12-21", today))
        assertEquals("", Dates.due("", today))
    }

    @Test
    fun showDates() {
        assertEquals("Mon, Dec 21", Dates.show("2026-12-21", today))
        assertEquals("Fri, Mar 5", Dates.show("2027-03-05", today))
        assertEquals("Mar 5, 2025", Dates.show("2025-03-05", today))
        assertEquals("Dec 8, 2028", Dates.show("2028-12-08T10:00:00Z", today))
        assertNull(Dates.parse("soon"))
    }

    @Test
    fun collections() {
        assertEquals("entries", collectionOf("entry"))
        assertEquals("people", collectionOf("person"))
        assertEquals("assets", collectionOf("asset"))
        assertEquals("attachments", collectionOf("attachment"))
    }

    @Test
    fun times() {
        assertEquals("17:15", Dates.parseTime("5:15 pm"))
        assertEquals("17:15", Dates.parseTime("17:15"))
        assertEquals("07:00", Dates.parseTime("7am"))
        assertEquals("07:30", Dates.parseTime("0730"))
        assertEquals("00:05", Dates.parseTime("12:05 AM"))
        assertEquals("12:00", Dates.parseTime("12 p.m."))
        assertNull(Dates.parseTime("25:00"))
        assertNull(Dates.parseTime("13pm"))
        assertNull(Dates.parseTime("soon"))
        assertNull(Dates.parseTime(""))
        assertEquals("5:15 PM", Dates.clock("17:15"))
        assertEquals("12:00 AM", Dates.clock("00:00"))
        assertEquals("12:30 PM", Dates.clock("12:30"))
    }
}
