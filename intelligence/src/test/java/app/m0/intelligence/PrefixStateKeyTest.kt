package app.m0.intelligence

import app.m0.intelligence.inference.PrefixStateKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PrefixStateKeyTest {

    private val shape = listOf(4096, 256, 4, 0)
    private fun key(path: String = "/m/a.gguf", bytes: Long = 720_425_600L, modified: Long = 1L, s: List<Int> = shape, prefix: String = "You are M0.") =
        PrefixStateKey.of(path, bytes, modified, s, prefix)

    @Test
    fun theSameInputsGiveTheSameName() {
        assertEquals(key(), key())
        assertTrue(key().endsWith(PrefixStateKey.FILE_SUFFIX))
    }

    @Test
    fun anyChangeGivesAnotherName() {
        assertNotEquals(key(), key(path = "/m/b.gguf"))
        assertNotEquals(key(), key(bytes = 1L))
        assertNotEquals(key(), key(modified = 2L))
        assertNotEquals(key(), key(s = listOf(2048, 256, 4, 0)))
        assertNotEquals(key(), key(prefix = "You are Zed."))
    }

    @Test
    fun thePrefixTextIsNotInTheName() {
        assertFalse(key(prefix = "secret words").contains("secret"))
    }
}
