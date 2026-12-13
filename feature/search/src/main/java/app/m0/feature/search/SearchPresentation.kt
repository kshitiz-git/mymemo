package app.m0.feature.search

import app.m0.core.domain.model.Category
import app.m0.core.domain.model.SearchResultItem
import java.text.NumberFormat
import java.util.Locale

/** "1 item", "1,284 items": the library size shown in the idle state. */
fun formatItemCount(count: Int, locale: Locale = Locale.getDefault()): String =
    "${NumberFormat.getIntegerInstance(locale).format(count)} ${if (count == 1) "item" else "items"}"

/** The idle recent grid shows at most this many documents, [RECENT_GRID_COLUMNS] to a row. */
const val RECENT_GRID_LIMIT = 9
const val RECENT_GRID_COLUMNS = 3

/** The newest documents as grid rows. [browse] is the unfiltered library list, newest first. */
fun recentGridRows(
    browse: List<SearchResultItem>,
    limit: Int = RECENT_GRID_LIMIT,
    columns: Int = RECENT_GRID_COLUMNS
): List<List<SearchResultItem>> = browse.take(limit).chunked(columns)

data class CategoryGroup(val category: Category, val items: List<SearchResultItem>)

/**
 * Groups results by category for the sticky headers. Groups appear in the order their best result
 * appears and each group keeps the incoming (relevance) order, so grouping never buries the top hit.
 */
fun groupByCategory(results: List<SearchResultItem>): List<CategoryGroup> =
    results.groupBy { it.category }.map { (category, items) -> CategoryGroup(category, items) }
