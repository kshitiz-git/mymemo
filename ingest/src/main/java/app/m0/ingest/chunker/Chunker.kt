package app.m0.ingest.chunker

import app.m0.ingest.model.TextChunk

object Chunker {

    const val TARGET_CHUNK_SIZE = 400
    const val CHUNK_OVERLAP = 80
    const val MIN_CHUNK_SIZE = 40

    fun chunkText(text: String, pageNumber: Int? = null): List<TextChunk> {
        if (text.isBlank()) return emptyList()

        val chunks = mutableListOf<TextChunk>()
        var startIdx = 0
        var ordinal = 0

        while (startIdx < text.length) {
            var endIdx = (startIdx + TARGET_CHUNK_SIZE).coerceAtMost(text.length)

            if (endIdx < text.length) {
                // Look for natural boundary near endIdx (prefer blank line > sentence end > line break > space)
                val windowStart = (endIdx - 100).coerceAtLeast(startIdx + MIN_CHUNK_SIZE)
                val windowText = text.substring(windowStart, endIdx)

                val blankLineMatch = windowText.lastIndexOf("\n\n")
                val sentenceMatch = windowText.lastIndexOfAny(charArrayOf('.', '!', '?', '।'))
                val lineBreakMatch = windowText.lastIndexOf('\n')
                val spaceMatch = windowText.lastIndexOf(' ')

                val boundaryOffset = when {
                    blankLineMatch != -1 -> windowStart + blankLineMatch + 2
                    sentenceMatch != -1 -> windowStart + sentenceMatch + 1
                    lineBreakMatch != -1 -> windowStart + lineBreakMatch + 1
                    spaceMatch != -1 -> windowStart + spaceMatch + 1
                    else -> endIdx
                }
                endIdx = boundaryOffset
            }

            val chunkText = text.substring(startIdx, endIdx).trim()
            if (chunkText.length >= MIN_CHUNK_SIZE || chunks.isEmpty()) {
                chunks.add(
                    TextChunk(
                        pageNumber = pageNumber,
                        ordinal = ordinal++,
                        text = chunkText,
                        charStart = startIdx,
                        charEnd = endIdx
                    )
                )
            } else if (chunks.isNotEmpty()) {
                // Merge under-sized trailing chunk with previous chunk
                val last = chunks.removeAt(chunks.size - 1)
                chunks.add(
                    last.copy(
                        text = (last.text + " " + chunkText).trim(),
                        charEnd = endIdx
                    )
                )
            }

            if (endIdx >= text.length) break
            startIdx = (endIdx - CHUNK_OVERLAP).coerceAtLeast(startIdx + 1)
        }

        return chunks
    }
}
