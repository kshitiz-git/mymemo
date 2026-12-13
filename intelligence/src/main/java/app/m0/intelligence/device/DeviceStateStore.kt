package app.m0.intelligence.device

/**
 * The smallest persistence surface the device logic needs: string in, string out. It exists so the
 * profile cache, the poison ledger and the benchmark record are all plain JVM-testable classes; the
 * app backs it with SharedPreferences, tests back it with a map.
 *
 * Writes must be durable when [put] returns. The in-flight generation marker is written moments
 * before a process may be killed, and a write that was only queued would be lost with it.
 */
interface DeviceStateStore {
    fun get(key: String): String?

    /** A null [value] removes the key. */
    fun put(key: String, value: String?)
}
