package app.m0.intelligence.engine

import kotlin.math.sqrt

/** A chunk id with its similarity to the query. */
internal class ScoredChunk(val chunkId: Long, val score: Float)

/**
 * The k best-scoring chunks seen so far, in memory proportional to k and not to the number of
 * chunks scanned. A binary min-heap keeps the weakest kept entry at the root, so a candidate is
 * compared with one value and either rejected or swapped in at O(log k).
 *
 * Equal scores are ordered by chunk id (lower id wins), so a result never depends on scan order.
 */
internal class TopK(private val capacity: Int) {

    private val ids = LongArray(capacity)
    private val scores = FloatArray(capacity)
    var size = 0
        private set

    init {
        require(capacity > 0) { "Top-k needs room for at least one result." }
    }

    /** A candidate scoring at or below this cannot enter, so the caller may skip the offer. */
    fun threshold(): Float = if (size < capacity) Float.NEGATIVE_INFINITY else scores[0]

    fun offer(id: Long, score: Float) {
        if (score.isNaN()) return
        if (size < capacity) {
            ids[size] = id
            scores[size] = score
            siftUp(size++)
        } else if (isWorse(scores[0], ids[0], score, id)) {
            ids[0] = id
            scores[0] = score
            siftDown(0)
        }
    }

    /** Best first. */
    fun sortedDescending(): List<ScoredChunk> =
        (0 until size)
            .map { ScoredChunk(ids[it], scores[it]) }
            .sortedWith(compareByDescending<ScoredChunk> { it.score }.thenBy { it.chunkId })

    /** True when entry A ranks below entry B. */
    private fun isWorse(scoreA: Float, idA: Long, scoreB: Float, idB: Long): Boolean =
        scoreA < scoreB || (scoreA == scoreB && idA > idB)

    private fun siftUp(start: Int) {
        var child = start
        while (child > 0) {
            val parent = (child - 1) / 2
            if (!isWorse(scores[child], ids[child], scores[parent], ids[parent])) return
            swap(child, parent)
            child = parent
        }
    }

    private fun siftDown(start: Int) {
        var parent = start
        while (true) {
            val left = 2 * parent + 1
            if (left >= size) return
            val right = left + 1
            val weaker =
                if (right < size && isWorse(scores[right], ids[right], scores[left], ids[left])) right else left
            if (!isWorse(scores[weaker], ids[weaker], scores[parent], ids[parent])) return
            swap(weaker, parent)
            parent = weaker
        }
    }

    private fun swap(a: Int, b: Int) {
        val id = ids[a]; ids[a] = ids[b]; ids[b] = id
        val score = scores[a]; scores[a] = scores[b]; scores[b] = score
    }
}

/**
 * Vector arithmetic for semantic search. Every stored vector and every query vector has unit
 * length, so cosine similarity is a plain dot product: no square root and no second pass for the
 * norms, per stored vector. Vectors are persisted as little-endian float32, the layout
 * `LlamaCppLocalEmbedder` writes.
 *
 * Vectors written by earlier builds were already normalized by the native layer; [unitLengthBytes]
 * now guarantees it at the single write path instead of trusting the embedder.
 */
internal object VectorMath {

    /** Decodes [bytes] into floats, or null when the length is not [dimension] floats. */
    fun decode(bytes: ByteArray, dimension: Int): FloatArray? {
        if (dimension <= 0 || bytes.size != dimension * Float.SIZE_BYTES) return null
        return FloatArray(dimension) { floatAt(bytes, it * Float.SIZE_BYTES) }
    }

    /** Scales [vector] to length 1 in place. False for a zero, NaN or infinite vector. */
    fun normalize(vector: FloatArray): Boolean {
        var squared = 0.0
        for (value in vector) squared += value.toDouble() * value
        if (!squared.isFinite() || squared <= 0.0) return false
        val inverse = (1.0 / sqrt(squared)).toFloat()
        for (i in vector.indices) vector[i] *= inverse
        return true
    }

    /** [bytes] decoded and scaled to unit length, or null when it is not a usable vector. */
    fun unitLength(bytes: ByteArray, dimension: Int): FloatArray? {
        val vector = decode(bytes, dimension) ?: return null
        return if (normalize(vector)) vector else null
    }

    /** The storage form of [unitLength]: unit-length little-endian float32, or null. */
    fun unitLengthBytes(bytes: ByteArray, dimension: Int): ByteArray? {
        val vector = unitLength(bytes, dimension) ?: return null
        val output = ByteArray(bytes.size)
        for (i in vector.indices) putFloat(output, i * Float.SIZE_BYTES, vector[i])
        return output
    }

    /**
     * Dot product of [query] with a stored vector read straight from its bytes. Allocates nothing,
     * which matters because it runs once per stored chunk. The caller has checked that [stored] is
     * exactly `query.size` floats long.
     */
    fun dot(query: FloatArray, stored: ByteArray): Float {
        var sum = 0f
        var offset = 0
        for (i in query.indices) {
            sum += query[i] * floatAt(stored, offset)
            offset += Float.SIZE_BYTES
        }
        return sum
    }

    private fun floatAt(bytes: ByteArray, offset: Int): Float = Float.fromBits(
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    )

    private fun putFloat(bytes: ByteArray, offset: Int, value: Float) {
        val bits = value.toRawBits()
        bytes[offset] = bits.toByte()
        bytes[offset + 1] = (bits shr 8).toByte()
        bytes[offset + 2] = (bits shr 16).toByte()
        bytes[offset + 3] = (bits shr 24).toByte()
    }
}
