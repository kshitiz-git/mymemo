package app.m0.answering

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Counts the answers in progress right now (search, generation and save) and starts [AnswerForegroundService] when the first
 * one begins. The service watches [running] and stops itself when it reaches zero, so a stop never
 * races a start that Android has not delivered yet (stopping a service before it called
 * `startForeground` is a crash on Android 12 and later).
 *
 * @param startService asks Android to start the service; false when Android refused (for example a
 * start from the background on Android 12+). The answer then runs as plain background work.
 */
class AnswerKeepAlive(private val startService: () -> Boolean) {

    private val count = MutableStateFlow(0)

    /** Answers in flight. The service stays in the foreground while this is above zero. */
    val running: StateFlow<Int> = count.asStateFlow()

    /** Call when the reader sends a question, while M0 is still in the foreground. */
    fun begin() {
        var first = false
        count.update { current -> (current + 1).also { first = current == 0 } }
        if (first) startService()
    }

    /** Call in a `finally` after every [begin]. An unmatched call is ignored. */
    fun end() {
        count.update { current -> (current - 1).coerceAtLeast(0) }
    }
}
