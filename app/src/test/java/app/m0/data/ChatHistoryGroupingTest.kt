package app.m0.data

import app.m0.core.domain.model.ChatHistoryGroup
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** C2 groups chats by the calendar day they were last used (UI_SPEC section 3). */
class ChatHistoryGroupingTest {

    private val zone = ZoneId.of("Asia/Kolkata")

    private fun at(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    // Tuesday 10 November 2026, 14:00
    private val now = at(2026, 11, 10, 14)

    @Test
    fun `today means the same calendar day, even just after midnight`() {
        assertEquals(ChatHistoryGroup.Today, chatHistoryGroupFor(at(2026, 11, 10, 0, 1), now, zone))
        assertEquals(ChatHistoryGroup.Today, chatHistoryGroupFor(now, now, zone))
    }

    @Test
    fun `a chat from 23 50 last night is yesterday at 00 10, not today`() {
        val justAfterMidnight = at(2026, 11, 10, 0, 10)
        assertEquals(ChatHistoryGroup.Yesterday, chatHistoryGroupFor(at(2026, 11, 9, 23, 50), justAfterMidnight, zone))
    }

    @Test
    fun `two to six days ago is this week`() {
        assertEquals(ChatHistoryGroup.ThisWeek, chatHistoryGroupFor(at(2026, 11, 8), now, zone))
        assertEquals(ChatHistoryGroup.ThisWeek, chatHistoryGroupFor(at(2026, 11, 4, 0, 0), now, zone))
    }

    @Test
    fun `seven days ago and older is earlier`() {
        assertEquals(ChatHistoryGroup.Earlier, chatHistoryGroupFor(at(2026, 11, 3, 23, 59), now, zone))
        assertEquals(ChatHistoryGroup.Earlier, chatHistoryGroupFor(at(2025, 1, 1), now, zone))
    }

    @Test
    fun `a timestamp in the future counts as today`() {
        assertEquals(ChatHistoryGroup.Today, chatHistoryGroupFor(at(2026, 11, 12), now, zone))
    }

    @Test
    fun `the zone decides the day`() {
        // 20:00 UTC on 9 Nov is already 01:30 on 10 Nov in India.
        val utcEvening = ZonedDateTime.of(2026, 11, 9, 20, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(ChatHistoryGroup.Today, chatHistoryGroupFor(utcEvening, now, zone))
        assertEquals(ChatHistoryGroup.Yesterday, chatHistoryGroupFor(utcEvening, now, ZoneId.of("America/New_York")))
    }

    @Test
    fun `row timestamps follow the group`() {
        assertEquals("09:05", formatChatTimestamp(at(2026, 11, 10, 9, 5), now, zone, Locale.ENGLISH))
        assertEquals("21:30", formatChatTimestamp(at(2026, 11, 9, 21, 30), now, zone, Locale.ENGLISH))
        assertEquals("Sun", formatChatTimestamp(at(2026, 11, 8), now, zone, Locale.ENGLISH))
        assertEquals("12 Mar 2026", formatChatTimestamp(at(2026, 3, 12), now, zone, Locale.ENGLISH))
    }

    @Test
    fun `added date reads as 12 Mar 2026 and is blank when unknown`() {
        assertEquals("12 Mar 2026", formatAddedDate(at(2026, 3, 12), zone, Locale.ENGLISH))
        assertEquals("", formatAddedDate(0L, zone, Locale.ENGLISH))
    }
}
