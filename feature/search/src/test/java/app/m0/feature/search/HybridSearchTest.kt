package app.m0.feature.search

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.FileType
import app.m0.core.domain.model.SearchResultItem
import app.m0.core.domain.repository.SemanticSearch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Debounce, submit, cancellation, fusion hand-off and fallback of [hybridSearch]. The legs are
 * fakes and every wait is on an event, so the only real time is the debounce under test.
 */
class HybridSearchTest {

    private fun item(id: String) = SearchResultItem(
        id = "sr_$id",
        documentId = "doc_$id",
        filename = "$id.pdf",
        category = Category.Bank,
        fileType = FileType.PDF,
        matchedSnippet = "",
        matchStartIndex = 0,
        matchEndIndex = 0,
        dateFormatted = "Recently"
    )

    private fun input(query: String) = SearchInputs(query, null, null)

    /** The keyword leg: one item named after the query, so each query has its own list. */
    private fun keywordFor(query: String) = listOf(item("kw_$query"))

    private fun keyword(onStart: (SearchInputs) -> Unit = {}): (SearchInputs) -> Flow<List<SearchResultItem>> =
        { input ->
            onStart(input)
            flowOf(keywordFor(input.query))
        }

    private class Run(val job: Job, val emissions: Channel<List<SearchResultItem>>)

    private fun kotlinx.coroutines.CoroutineScope.collecting(flow: Flow<List<SearchResultItem>>): Run {
        val emissions = Channel<List<SearchResultItem>>(Channel.UNLIMITED)
        val job = launch { flow.collect { emissions.send(it) } }
        return Run(job, emissions)
    }

    private suspend fun Run.next(): List<SearchResultItem> = withTimeout(5_000) { emissions.receive() }

    private suspend fun Run.nothingMoreWithin(ms: Long) {
        assertNull(withTimeoutOrNull(ms) { emissions.receive() }, "No further emission was expected")
    }

    @Test
    fun `debounce is 300 ms`() {
        assertEquals(300L, SEMANTIC_DEBOUNCE_MS)
    }

    @Test
    fun `keyword list comes first and the fused list follows the debounce`() = runBlocking {
        val debounceMs = 200L
        var keywordAt = 0L
        var semanticAt = 0L
        val fusedList = keywordFor("gst") + item("semantic_only")
        val semantic = SemanticSearch { _, _, _, kw ->
            semanticAt = System.nanoTime()
            assertEquals(keywordFor("gst"), kw)
            fusedList
        }
        val run = collecting(
            hybridSearch(
                inputs = MutableStateFlow(input("gst")),
                keyword = keyword { keywordAt = System.nanoTime() },
                semantic = semantic,
                debounceMs = debounceMs
            )
        )

        assertEquals(keywordFor("gst"), run.next())
        assertEquals(0L, semanticAt, "The semantic leg must not have started with the keyword list")
        assertEquals(fusedList, run.next())
        val waitedMs = (semanticAt - keywordAt) / 1_000_000
        assertTrue(waitedMs >= debounceMs - 10, "Semantic leg started after only $waitedMs ms")
        run.job.cancel()
    }

    @Test
    fun `the semantic leg gets the query, the chips and the keyword list`() = runBlocking {
        val seen = CompletableDeferred<List<Any?>>()
        val semantic = SemanticSearch { q, cat, type, kw ->
            seen.complete(listOf(q, cat, type, kw))
            kw
        }
        val run = collecting(
            hybridSearch(
                inputs = MutableStateFlow(SearchInputs("  gst  ", Category.Bank, FileType.PDF)),
                keyword = keyword(),
                semantic = semantic,
                debounceMs = 10
            )
        )
        run.next()
        assertEquals(listOf("gst", Category.Bank, FileType.PDF, keywordFor("  gst  ")), withTimeout(5_000) { seen.await() })
        run.job.cancel()
    }

    @Test
    fun `a submit of the same query skips the debounce`() = runBlocking {
        val submitted = MutableStateFlow<String?>(null)
        val fusedList = keywordFor("gst") + item("semantic_only")
        val run = collecting(
            hybridSearch(
                inputs = MutableStateFlow(input("gst")),
                keyword = keyword(),
                semantic = SemanticSearch { _, _, _, _ -> fusedList },
                submittedQuery = submitted,
                debounceMs = 60_000
            )
        )
        assertEquals(keywordFor("gst"), run.next())
        submitted.value = "gst"
        assertEquals(fusedList, run.next())
        run.job.cancel()
    }

    @Test
    fun `a submit of another query does not release this one`() = runBlocking {
        val run = collecting(
            hybridSearch(
                inputs = MutableStateFlow(input("gst")),
                keyword = keyword(),
                semantic = SemanticSearch { _, _, _, kw -> kw + item("semantic_only") },
                submittedQuery = MutableStateFlow("older query"),
                debounceMs = 60_000
            )
        )
        assertEquals(keywordFor("gst"), run.next())
        run.nothingMoreWithin(150)
        run.job.cancel()
    }

    @Test
    fun `a newer query cancels the older query's running semantic leg`() = runBlocking {
        val inputs = MutableStateFlow(input("gst"))
        val olderStarted = CompletableDeferred<Unit>()
        val olderCancelled = CompletableDeferred<Unit>()
        val fusedForNewer = keywordFor("gstn") + item("semantic_only")
        val semantic = SemanticSearch { q, _, _, _ ->
            if (q == "gst") {
                olderStarted.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await() // an embed that never answers
                    emptyList()
                } finally {
                    olderCancelled.complete(Unit)
                }
            } else {
                fusedForNewer
            }
        }
        val run = collecting(hybridSearch(inputs, keyword(), semantic, debounceMs = 10))

        assertEquals(keywordFor("gst"), run.next())
        withTimeout(5_000) { olderStarted.await() }
        inputs.value = input("gstn")

        withTimeout(5_000) { olderCancelled.await() }
        assertEquals(keywordFor("gstn"), run.next())
        assertEquals(fusedForNewer, run.next())
        run.nothingMoreWithin(100)
        run.job.cancel()
    }

    @Test
    fun `a keystroke inside the debounce window means the older query never runs semantic`() = runBlocking {
        val calls = CopyOnWriteArrayList<String>()
        val inputs = MutableStateFlow(input("g"))
        val run = collecting(
            hybridSearch(
                inputs = inputs,
                keyword = keyword(),
                semantic = SemanticSearch { q, _, _, kw ->
                    calls += q
                    kw + item("semantic_only")
                },
                debounceMs = 300
            )
        )
        assertEquals(keywordFor("g"), run.next())
        inputs.value = input("gs")
        assertEquals(keywordFor("gs"), run.next())
        assertEquals(keywordFor("gs") + item("semantic_only"), run.next())
        assertEquals(listOf("gs"), calls.toList())
        run.job.cancel()
    }

    @Test
    fun `every keystroke gets its keyword list at once`() = runBlocking {
        val inputs = MutableStateFlow(input("g"))
        val run = collecting(
            hybridSearch(inputs, keyword(), semantic = SemanticSearch { _, _, _, _ -> awaitNever() }, debounceMs = 60_000)
        )
        assertEquals(keywordFor("g"), run.next())
        inputs.value = input("gs")
        assertEquals(keywordFor("gs"), run.next())
        inputs.value = input("gst")
        assertEquals(keywordFor("gst"), run.next())
        run.job.cancel()
    }

    @Test
    fun `without a semantic search the keyword list is all there is`() = runBlocking {
        val run = collecting(
            hybridSearch(MutableStateFlow(input("gst")), keyword(), semantic = null, debounceMs = 10)
        )
        assertEquals(keywordFor("gst"), run.next())
        run.nothingMoreWithin(100)
        run.job.cancel()
    }

    @Test
    fun `a failing semantic leg leaves the keyword list and the stream alive`() = runBlocking {
        val inputs = MutableStateFlow(input("gst"))
        var failures = 0
        val semantic = SemanticSearch { _, _, _, _ ->
            failures++
            if (failures == 1) throw IllegalStateException("no embedder") else throw UnsatisfiedLinkError("native")
        }
        val run = collecting(hybridSearch(inputs, keyword(), semantic, debounceMs = 10))

        assertEquals(keywordFor("gst"), run.next())
        run.nothingMoreWithin(150)
        assertTrue(run.job.isActive, "A failed semantic leg must not end the result stream")

        inputs.value = input("gstn")
        assertEquals(keywordFor("gstn"), run.next())
        run.nothingMoreWithin(150)
        assertEquals(2, failures)
        run.job.cancel()
    }

    @Test
    fun `a semantic leg that changes nothing emits nothing more`() = runBlocking {
        val run = collecting(
            hybridSearch(MutableStateFlow(input("gst")), keyword(), semantic = SemanticSearch { _, _, _, kw -> kw }, debounceMs = 10)
        )
        assertEquals(keywordFor("gst"), run.next())
        run.nothingMoreWithin(150)
        run.job.cancel()
    }

    @Test
    fun `a blank query never runs the semantic leg`() = runBlocking {
        val calls = CopyOnWriteArrayList<String>()
        val library = listOf(item("a"), item("b"))
        val run = collecting(
            hybridSearch(
                inputs = MutableStateFlow(input("   ")),
                keyword = { flowOf(library) },
                semantic = SemanticSearch { q, _, _, kw -> calls += q; kw + item("x") },
                debounceMs = 10
            )
        )
        assertEquals(library, run.next())
        run.nothingMoreWithin(150)
        assertTrue(calls.isEmpty())
        run.job.cancel()
    }

    @Test
    fun `a fresh keyword emission for the same query restarts the semantic leg on the new list`() = runBlocking {
        val keywordLists = MutableStateFlow(listOf(item("a")))
        val seenLists = CopyOnWriteArrayList<List<SearchResultItem>>()
        val firstStarted = CompletableDeferred<Unit>()
        val semantic = SemanticSearch { _, _, _, kw ->
            seenLists += kw
            if (kw.size == 1) {
                firstStarted.complete(Unit)
                awaitNever()
            } else {
                kw + item("semantic_only")
            }
        }
        val run = collecting(
            hybridSearch(MutableStateFlow(input("gst")), { keywordLists }, semantic, debounceMs = 10)
        )
        assertEquals(listOf(item("a")), run.next())
        withTimeout(5_000) { firstStarted.await() }

        keywordLists.value = listOf(item("a"), item("b")) // a refresh, for example after a delete
        assertEquals(listOf(item("a"), item("b")), run.next())
        assertEquals(listOf(item("a"), item("b"), item("semantic_only")), run.next())
        assertEquals(listOf(1, 2), seenLists.map { it.size })
        run.job.cancel()
    }

    // ---- calm swap ---------------------------------------------------------------------------

    @Test
    fun `after a typing pause the shown rows keep their order and semantic-only rows follow`() = runBlocking {
        val shown = listOf(item("a"), item("b"), item("c"))
        // The fusion boosted c to the top and found two documents only the vector leg knew.
        val fused = listOf(item("c"), item("s1"), item("a"), item("s2"), item("b"))
        val run = collecting(
            hybridSearch(
                inputs = MutableStateFlow(input("gst")),
                keyword = { flowOf(shown) },
                semantic = SemanticSearch { _, _, _, _ -> fused },
                debounceMs = 10
            )
        )
        assertEquals(shown, run.next())
        assertEquals(listOf(item("a"), item("b"), item("c"), item("s1"), item("s2")), run.next())
        run.job.cancel()
    }

    @Test
    fun `a submit shows the fused order`() = runBlocking {
        val submitted = MutableStateFlow<String?>(null)
        val shown = listOf(item("a"), item("b"), item("c"))
        val fused = listOf(item("c"), item("s1"), item("a"), item("b"))
        val run = collecting(
            hybridSearch(
                inputs = MutableStateFlow(input("gst")),
                keyword = { flowOf(shown) },
                semantic = SemanticSearch { _, _, _, _ -> fused },
                submittedQuery = submitted,
                debounceMs = 60_000
            )
        )
        assertEquals(shown, run.next())
        submitted.value = "gst"
        assertEquals(fused, run.next())
        run.job.cancel()
    }

    @Test
    fun `a fused list that only reorders the shown rows emits nothing after a typing pause`() = runBlocking {
        val shown = listOf(item("a"), item("b"))
        val run = collecting(
            hybridSearch(
                inputs = MutableStateFlow(input("gst")),
                keyword = { flowOf(shown) },
                semantic = SemanticSearch { _, _, _, _ -> shown.reversed() },
                debounceMs = 10
            )
        )
        assertEquals(shown, run.next())
        run.nothingMoreWithin(150)
        run.job.cancel()
    }

    @Test
    fun `stableMerge keeps the shown order and appends the new rows in fused order`() {
        val shown = listOf(item("a"), item("b"), item("c"))
        val fused = listOf(item("s1"), item("c"), item("s2"), item("a"), item("b"))
        assertEquals(
            listOf(item("a"), item("b"), item("c"), item("s1"), item("s2")),
            stableMerge(shown, fused)
        )
    }

    @Test
    fun `stableMerge of an unchanged list is that list`() {
        val rows = listOf(item("a"), item("b"))
        assertEquals(rows, stableMerge(rows, rows))
    }

    @Test
    fun `stableMerge with nothing shown is the fused list`() {
        val fused = listOf(item("s1"), item("s2"))
        assertEquals(fused, stableMerge(emptyList(), fused))
    }

    @Test
    fun `stableMerge drops a shown row the fused list no longer has and never repeats a row`() {
        val shown = listOf(item("a"), item("gone"), item("b"))
        val fused = listOf(item("b"), item("s1"), item("a"))
        val merged = stableMerge(shown, fused)
        assertEquals(listOf(item("a"), item("b"), item("s1")), merged)
        assertEquals(merged.size, merged.map { it.id }.toSet().size)
    }

    @Test
    fun `stableMerge returns the fused copy of a row that is on screen`() {
        val onScreen = item("a")
        val fusedCopy = onScreen.copy(matchedSnippet = "better match")
        assertEquals(listOf(fusedCopy), stableMerge(listOf(onScreen), listOf(fusedCopy)))
    }

    private suspend fun awaitNever(): List<SearchResultItem> {
        CompletableDeferred<Unit>().await()
        return emptyList()
    }

    // ---- idle grid -------------------------------------------------------------------------

    @Test
    fun `the recent grid shows the newest nine in rows of three`() {
        val library = (1..20).map { item("d$it") }
        val rows = recentGridRows(library)
        assertEquals(3, rows.size)
        assertEquals(listOf(3, 3, 3), rows.map { it.size })
        assertEquals(library.take(9), rows.flatten())
    }

    @Test
    fun `a small library fills a short last row and an empty one gives no rows`() {
        assertEquals(listOf(3, 1), recentGridRows((1..4).map { item("d$it") }).map { it.size })
        assertEquals(emptyList(), recentGridRows(emptyList()))
    }
}
