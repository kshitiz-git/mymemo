package app.m0.ui.preview

import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Platform text-search result for one rendered PDF page, in page points (see [PdfPageRect]). */
internal data class PdfPageSearch(
    val matchCount: Int,
    val rects: List<PdfPageRect>,
    val pageWidthPoints: Float,
    val pageHeightPoints: Float
)

internal sealed interface PdfNextMatch {
    data class Found(val page: Int) : PdfNextMatch
    data object None : PdfNextMatch
    data object Unavailable : PdfNextMatch
}

/**
 * Searches one open page with the platform PDF text search. Returns null when the search cannot run
 * (below API 35) or throws, so the caller keeps the retained-text excerpt.
 *
 * Guard: PdfRenderer.Page#searchText is "Added in API level 35" only. Unlike PdfRendererPreV and
 * PageMatchBounds it carries no "S Extensions 13" membership (compileSdk 35 api-versions.xml has
 * since="35" without an sdks attribute), so a plain SDK_INT check is the correct guard.
 * Long-running: call from a background thread.
 */
internal fun searchPdfPageOrNull(page: PdfRenderer.Page, query: String): PdfPageSearch? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
    return try {
        PdfPlatformSearch.search(page, query)
    } catch (failure: Exception) {
        null
    } catch (failure: LinkageError) {
        null
    }
}

/**
 * First page after [fromPage] (wrapping) whose text contains [query], searching one page at a time
 * on the IO dispatcher and stopping at the first hit. Cancellable between pages.
 */
internal suspend fun findNextPdfMatchPage(file: File, query: String, fromPage: Int): PdfNextMatch {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return PdfNextMatch.Unavailable
    return withContext(Dispatchers.IO) {
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    for (candidate in pdfSearchPageOrder(fromPage, renderer.pageCount)) {
                        ensureActive()
                        val search = renderer.openPage(candidate - 1).use { page -> PdfPlatformSearch.search(page, query) }
                        if (search.matchCount > 0) return@withContext PdfNextMatch.Found(candidate)
                    }
                    PdfNextMatch.None
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            PdfNextMatch.Unavailable
        } catch (failure: LinkageError) {
            PdfNextMatch.Unavailable
        }
    }
}

/** Kept in its own class so devices below API 35 never have to resolve PageMatchBounds. */
@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
private object PdfPlatformSearch {
    fun search(page: PdfRenderer.Page, query: String): PdfPageSearch {
        val matches = page.searchText(query)
        return PdfPageSearch(
            matchCount = matches.size,
            rects = matches.flatMap { match ->
                match.bounds.map { PdfPageRect(it.left, it.top, it.right, it.bottom) }
            },
            pageWidthPoints = page.width.toFloat(),
            pageHeightPoints = page.height.toFloat()
        )
    }
}
