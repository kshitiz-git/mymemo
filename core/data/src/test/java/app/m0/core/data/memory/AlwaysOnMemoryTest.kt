package app.m0.core.data.memory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AlwaysOnMemoryTest {

    private fun memory(id: Long, text: String, kind: String, createdAt: Long, pinned: Boolean = false) =
        AlwaysOnCandidate(id, text, kind, pinned, createdAt)

    @Test
    fun `the budget is a quarter of the context`() {
        assertEquals(256, AlwaysOnMemory.budgetTokens(1024))
        assertEquals(512, AlwaysOnMemory.budgetTokens(2048))
        assertEquals(1024, AlwaysOnMemory.budgetTokens(4096))
        assertEquals(0, AlwaysOnMemory.budgetTokens(0))
        assertEquals(0, AlwaysOnMemory.budgetTokens(-5))
    }

    @Test
    fun `tokens are estimated as characters over four, rounded up`() {
        assertEquals(0, AlwaysOnMemory.estimateTokens(""))
        assertEquals(1, AlwaysOnMemory.estimateTokens("abcd"))
        assertEquals(2, AlwaysOnMemory.estimateTokens("abcde"))
        assertEquals(25, AlwaysOnMemory.estimateTokens("x".repeat(100)))
    }

    @Test
    fun `order is pinned, then explicit and note, then identity, then preference, newest first inside a group`() {
        val ordered = AlwaysOnMemory.order(
            listOf(
                memory(1, "pref old", "preference", 10),
                memory(2, "identity", "identity", 20),
                memory(3, "note old", "note", 30),
                memory(4, "explicit new", "explicit", 50),
                memory(5, "pinned project", "project", 5, pinned = true),
                memory(6, "pref new", "preference", 40),
                memory(7, "pinned note", "note", 90, pinned = true),
                memory(8, "note new", "note", 60)
            )
        )
        // pinned: 7 (newer) then 5; explicit/note: 8, 4, 3; identity: 2; preference: 6, 1
        assertEquals(listOf(7L, 5L, 8L, 4L, 3L, 2L, 6L, 1L), ordered.map { it.id })
    }

    @Test
    fun `an unpinned project or unknown kind is never always-on`() {
        val ordered = AlwaysOnMemory.order(
            listOf(
                memory(1, "project", "project", 1),
                memory(2, "mystery", "episodic", 2),
                memory(3, "note", "note", 3)
            )
        )
        assertEquals(listOf(3L), ordered.map { it.id })
    }

    @Test
    fun `an equal timestamp falls back to the newer row id`() {
        val ordered = AlwaysOnMemory.order(
            listOf(memory(1, "a", "note", 100), memory(2, "b", "note", 100))
        )
        assertEquals(listOf(2L, 1L), ordered.map { it.id })
    }

    @Test
    fun `everything fits when the budget is large`() {
        val block = AlwaysOnMemory.pack(
            listOf(memory(1, "my name is Kshitiz", "identity", 1), memory(2, "I prefer short answers", "preference", 2)),
            budgetTokens = 256
        )
        assertEquals(listOf(1L, 2L), block.memoryIds)
        val text = block.text!!
        assertTrue(text.startsWith(AlwaysOnMemory.HEADER))
        assertTrue(text.contains("- my name is Kshitiz"))
        assertTrue(text.contains("- I prefer short answers"))
        assertTrue(text.indexOf("my name is Kshitiz") < text.indexOf("I prefer short answers"))
    }

    @Test
    fun `the rendered block never costs more than the budget`() {
        val candidates = (1L..60L).map { memory(it, "note number $it with a few extra words in it", "note", it) }
        listOf(40, 80, 128, 256, 512).forEach { budget ->
            val block = AlwaysOnMemory.pack(candidates, budget)
            val text = block.text
            if (text != null) {
                assertTrue(
                    AlwaysOnMemory.estimateTokens(text) <= budget,
                    "budget $budget but block costs ${AlwaysOnMemory.estimateTokens(text)}"
                )
            }
        }
    }

    @Test
    fun `what does not fit is dropped from the bottom, so lower priority goes first`() {
        val explicit = memory(1, "explicit instruction " + "a".repeat(40), "explicit", 10)
        val identity = memory(2, "identity " + "b".repeat(40), "identity", 10)
        val preference = memory(3, "preference " + "c".repeat(40), "preference", 10)
        val headerCost = AlwaysOnMemory.estimateTokens(AlwaysOnMemory.HEADER + "\n")
        fun cost(m: AlwaysOnCandidate) = AlwaysOnMemory.estimateTokens(AlwaysOnMemory.line(m.text) + "\n")

        // Room for the header and the first two lines only.
        val twoFit = AlwaysOnMemory.pack(listOf(preference, identity, explicit), headerCost + cost(explicit) + cost(identity))
        assertEquals(listOf(1L, 2L), twoFit.memoryIds)

        // Room for the header and one line only: the explicit memory survives, the others are the casualty.
        val oneFits = AlwaysOnMemory.pack(listOf(preference, identity, explicit), headerCost + cost(explicit))
        assertEquals(listOf(1L), oneFits.memoryIds)
    }

    @Test
    fun `a smaller low-priority memory never jumps ahead of a larger one that did not fit`() {
        val big = memory(1, "x".repeat(200), "explicit", 10)
        val small = memory(2, "hi", "preference", 10)
        val headerCost = AlwaysOnMemory.estimateTokens(AlwaysOnMemory.HEADER + "\n")
        val block = AlwaysOnMemory.pack(listOf(big, small), headerCost + 5)
        assertNull(block.text)
        assertTrue(block.memoryIds.isEmpty())
    }

    @Test
    fun `a budget smaller than the header yields no block at all`() {
        val block = AlwaysOnMemory.pack(listOf(memory(1, "my name is Kshitiz", "identity", 1)), budgetTokens = 5)
        assertEquals(AlwaysOnBlock.EMPTY, block)
        assertNull(block.text)
    }

    @Test
    fun `no candidates yield no block`() {
        assertEquals(AlwaysOnBlock.EMPTY, AlwaysOnMemory.pack(emptyList(), 256))
    }

    @Test
    fun `a long memory is cut to the line limit and newlines are flattened`() {
        val line = AlwaysOnMemory.line("first line\n   second   line " + "z".repeat(500))
        assertTrue(line.length <= AlwaysOnMemory.MAX_LINE_CHARS + 2, "line is ${line.length} chars")
        assertTrue(line.startsWith("- first line second line"))
        assertTrue(line.endsWith("..."))
        assertTrue(!line.contains('\n'))
    }

    @Test
    fun `secrets and identifiers never enter the always-on layer, even when pinned`() {
        val kept = listOf(
            "My name is Ravi",
            "I prefer short answers",
            "I work on M0",
            "mujhe Hinglish pasand hai",
            "Keep my notes pinned",
            "I live in Pune since 2019"
        )
        val dropped = listOf(
            "my wifi password is 32010",
            "wifi pass hai sunflower",
            "ATM PIN 4821",
            "my upi mpin 1122",
            "OTP 553201",
            "my phone is 9876543210",
            "PAN ABCPE1234F",
            "GSTIN 29ABCPE1234F1Z7",
            "account 000123456789"
        )
        kept.forEach { assertTrue(!AlwaysOnMemory.isLookupValue(it), "should keep: $it") }
        dropped.forEach { assertTrue(AlwaysOnMemory.isLookupValue(it), "should drop: $it") }

        val block = AlwaysOnMemory.pack(
            listOf(
                memory(1, "my wifi password is 32010", "explicit", 9, pinned = true),
                memory(2, "I prefer short answers", "preference", 1)
            ),
            budgetTokens = 256
        )
        assertEquals(listOf(2L), block.memoryIds)
        assertTrue(!block.text!!.contains("32010"))
    }

    @Test
    fun `a blank memory is skipped without spending budget`() {
        val block = AlwaysOnMemory.pack(
            listOf(memory(1, "   ", "note", 9), memory(2, "real", "note", 1)),
            budgetTokens = 256
        )
        assertEquals(listOf(2L), block.memoryIds)
    }
}
