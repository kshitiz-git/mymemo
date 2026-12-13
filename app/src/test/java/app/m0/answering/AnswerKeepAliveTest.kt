package app.m0.answering

import kotlin.test.Test
import kotlin.test.assertEquals

class AnswerKeepAliveTest {

    @Test
    fun startsOnceForOverlappingAnswersAndAgainAfterTheyEnd() {
        var starts = 0
        val keepAlive = AnswerKeepAlive { starts++; true }

        keepAlive.begin()
        keepAlive.begin()
        assertEquals(1, starts)
        assertEquals(2, keepAlive.running.value)

        keepAlive.end()
        assertEquals(1, keepAlive.running.value)
        keepAlive.end()
        assertEquals(0, keepAlive.running.value)

        keepAlive.begin()
        assertEquals(2, starts)
    }

    @Test
    fun unmatchedEndNeverGoesBelowZero() {
        val keepAlive = AnswerKeepAlive { true }
        keepAlive.end()
        assertEquals(0, keepAlive.running.value)
        var starts = 0
        val counting = AnswerKeepAlive { starts++; true }
        counting.end()
        counting.begin()
        assertEquals(1, starts)
    }

    @Test
    fun refusedStartStillCountsTheAnswer() {
        val keepAlive = AnswerKeepAlive { false }
        keepAlive.begin()
        assertEquals(1, keepAlive.running.value)
        keepAlive.end()
        assertEquals(0, keepAlive.running.value)
    }
}
