package app.m0.intelligence

import app.m0.intelligence.engine.TopK
import app.m0.intelligence.engine.VectorMath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VectorSearchTest {

    private fun bytesOf(vector: FloatArray): ByteArray =
        ByteBuffer.allocate(vector.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .also { it.asFloatBuffer().put(vector) }.array()

    private fun randomVector(random: Random, dimension: Int): FloatArray =
        FloatArray(dimension) { random.nextFloat() * 2f - 1f }

    private fun unit(vector: FloatArray): FloatArray =
        vector.copyOf().also { assertTrue(VectorMath.normalize(it)) }

    /** The cosine similarity the old Kotlin full scan computed, in double precision. */
    private fun referenceCosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i].toDouble() * b[i]
            na += a[i].toDouble() * a[i]
            nb += b[i].toDouble() * b[i]
        }
        return dot / sqrt(na * nb)
    }

    // ---- TopK -------------------------------------------------------------------------------

    @Test
    fun `top-k keeps exactly the k best of many offers, best first`() {
        val random = Random(7)
        val scores = FloatArray(10_000) { random.nextFloat() }
        val topK = TopK(50)
        scores.forEachIndexed { id, score -> topK.offer(id.toLong(), score) }

        val expected = scores.withIndex().sortedByDescending { it.value }.take(50).map { it.index.toLong() }
        assertEquals(expected, topK.sortedDescending().map { it.chunkId })
        assertEquals(50, topK.size)
    }

    @Test
    fun `top-k with fewer offers than capacity returns them all`() {
        val topK = TopK(50)
        topK.offer(3, 0.2f)
        topK.offer(1, 0.9f)
        topK.offer(2, 0.5f)
        assertEquals(listOf(1L, 2L, 3L), topK.sortedDescending().map { it.chunkId })
        assertEquals(Float.NEGATIVE_INFINITY, topK.threshold())
    }

    @Test
    fun `top-k threshold is the weakest kept score once full`() {
        val topK = TopK(3)
        listOf(0.1f, 0.9f, 0.5f, 0.7f, 0.3f).forEachIndexed { id, score -> topK.offer(id.toLong(), score) }
        assertEquals(0.5f, topK.threshold())
        topK.offer(99, 0.4f)
        assertEquals(listOf(1L, 3L, 2L), topK.sortedDescending().map { it.chunkId })
    }

    @Test
    fun `ties are broken by lower chunk id whatever order they arrive in`() {
        val forward = TopK(2)
        val backward = TopK(2)
        (1L..5L).forEach { forward.offer(it, 0.8f) }
        (5L downTo 1L).forEach { backward.offer(it, 0.8f) }
        assertEquals(listOf(1L, 2L), forward.sortedDescending().map { it.chunkId })
        assertEquals(listOf(1L, 2L), backward.sortedDescending().map { it.chunkId })
    }

    @Test
    fun `NaN scores never enter the heap`() {
        val topK = TopK(2)
        topK.offer(1, Float.NaN)
        topK.offer(2, 0.4f)
        assertEquals(listOf(2L), topK.sortedDescending().map { it.chunkId })
    }

    // ---- VectorMath -------------------------------------------------------------------------

    @Test
    fun `dot of unit vectors read from bytes equals the double-precision cosine`() {
        val random = Random(11)
        val query = unit(randomVector(random, 768))
        repeat(200) {
            val raw = randomVector(random, 768)
            val stored = bytesOf(unit(raw))
            val dot = VectorMath.dot(query, stored).toDouble()
            assertEquals(referenceCosine(query, raw), dot, 1e-5)
        }
    }

    @Test
    fun `unitLengthBytes writes a unit vector and is idempotent`() {
        val random = Random(3)
        val raw = randomVector(random, 768)
        val once = VectorMath.unitLengthBytes(bytesOf(raw), 768)
        assertNotNull(once)
        val decoded = VectorMath.decode(once!!, 768)!!
        assertEquals(1.0, decoded.sumOf { it.toDouble() * it }, 1e-5)
        assertArrayEquals(once, VectorMath.unitLengthBytes(once, 768))
    }

    @Test
    fun `unusable vectors are rejected rather than stored`() {
        assertNull(VectorMath.unitLengthBytes(bytesOf(FloatArray(768)), 768), "zero vector")
        assertNull(VectorMath.unitLengthBytes(bytesOf(FloatArray(768) { Float.NaN }), 768), "NaN")
        assertNull(VectorMath.unitLengthBytes(bytesOf(FloatArray(768) { Float.POSITIVE_INFINITY }), 768), "infinite")
        assertNull(VectorMath.unitLengthBytes(bytesOf(FloatArray(10) { 1f }), 768), "wrong length")
        assertNull(VectorMath.decode(ByteArray(7), 2), "not a whole number of floats")
    }

    // ---- The whole scan, at the size the phone has to handle ---------------------------------

    @Test
    fun `scanning 50,000 stored vectors returns exactly the brute-force top 50`() {
        val random = Random(42)
        val dimension = 768
        // 50,000 vectors drawn from 250 distinct ones: the heap sees a realistic number of rows and
        // many exact ties, without a 150 MB array in the test JVM.
        val pool = Array(250) { unit(randomVector(random, dimension)) }
        val poolBytes = pool.map(::bytesOf)
        val query = unit(randomVector(random, dimension))
        val threshold = -1.0f

        val startedAt = System.nanoTime()
        val best = TopK(50)
        for (id in 0 until 50_000) {
            val score = VectorMath.dot(query, poolBytes[id % pool.size])
            if (score >= threshold && score > best.threshold()) best.offer(id.toLong(), score)
        }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        println("VectorSearchTest: scored 50,000 x 768-d vectors in $elapsedMs ms on this JVM (not a phone)")

        val expected = (0 until 50_000)
            .map { it to referenceCosine(query, pool[it % pool.size]) }
            .sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first })
            .take(50)
        val actual = best.sortedDescending()
        assertEquals(50, actual.size)
        // Float and double sums can differ in the last digit and reorder two near-equal scores, so
        // compare the score at every rank rather than the ids.
        actual.forEachIndexed { rank, hit ->
            assertTrue(abs(hit.score - expected[rank].second) < 1e-4, "rank $rank")
        }
    }
}
