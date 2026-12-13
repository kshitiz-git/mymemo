package app.m0.core.domain.navigation

import android.net.Uri

sealed class Screen(val route: String) {
    // Bottom navigation tabs
    data object MemoryTab : Screen("tab_memory")
    data object ChatTab : Screen("tab_chat")
    data object SearchTab : Screen("tab_search")

    // Sub-screens
    data object MemoryDetail : Screen("memory_detail/{memoryId}") {
        fun createRoute(memoryId: String): String = "memory_detail/$memoryId"
    }

    data object CategoryView : Screen("category_view/{categoryName}") {
        fun createRoute(categoryName: String): String = "category_view/$categoryName"
    }

    data object ChatHistory : Screen("chat_history")

    data object Preview : Screen("preview/{documentId}?page={page}&query={query}&qrBounds={qrBounds}") {
        fun createRoute(
            documentId: String,
            page: Int = 1,
            query: String = "",
            qrBoundsJson: String? = null
        ): String =
            "preview/${Uri.encode(documentId)}?page=$page&query=${Uri.encode(query)}" +
                "&qrBounds=${Uri.encode(qrBoundsJson.orEmpty())}"
    }

    data object Onboarding : Screen("onboarding")
    data object Folders : Screen("folders")
    data object Settings : Screen("settings")
    data object Models : Screen("models")
    data object ImportStatus : Screen("import_status")
}
