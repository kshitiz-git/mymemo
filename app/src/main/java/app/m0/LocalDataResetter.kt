package app.m0

import android.content.Context
import app.m0.core.data.repository.LocalDataPurger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Coordinates the explicit Settings reset across app-owned storage boundaries.
 *
 * User-selected SAF originals and their persisted grants are intentionally not part of this
 * operation. A future onboarding selection can therefore re-index the same folders without
 * asking the system to revoke access that M0 did not create or own.
 */
class LocalDataResetter(
    private val application: M0Application
) {
    private val appContext: Context = application.applicationContext
    private val dataPurger = LocalDataPurger(application.dbHelper)

    suspend fun deleteEverything(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            application.ingestionScheduler.cancelAllScheduledWork()
            // Also stops the embedding worker, so it cannot write vectors after the purge.
            application.embeddingIndexScheduler.cancel()
            dataPurger.purge()
            application.localModelManager.clearImportedModels()
            clearOwnedArtifacts()
            clearLocalEntitlementCache()
            check(application.clearOnboardingState()) {
                "MyMemo could not reset its onboarding state"
            }
        }
    }

    /** Clears only locations whose ownership and names are defined by this app's source. */
    private fun clearOwnedArtifacts() {
        deleteOwnedDirectory(File(appContext.filesDir, THUMBNAILS_DIRECTORY), appContext.filesDir)
        deleteOwnedDirectory(
            File(appContext.filesDir, app.m0.core.domain.storage.AppStorage.CAMERA_PHOTOS_DIRECTORY),
            appContext.filesDir
        )

        appContext.cacheDir.listFiles()
            ?.filter { file -> file.name.startsWith(INGESTION_TEMP_PREFIX) || file.name.startsWith(PREVIEW_TEMP_PREFIX) }
            ?.forEach { file -> deleteOwnedCacheArtifact(file) }
    }

    private fun clearLocalEntitlementCache() {
        listOf(PLAY_ENTITLEMENT_PREFS, VERIFIED_ENTITLEMENT_PREFS).forEach { preferencesName ->
            check(
                appContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            ) { "MyMemo could not clear its local purchase cache" }
        }
    }

    private fun deleteOwnedDirectory(directory: File, expectedParent: File) {
        if (!directory.exists()) return
        val parent = expectedParent.canonicalFile
        val target = directory.canonicalFile
        check(target.parentFile == parent) { "Refusing to remove a directory outside MyMemo storage" }
        deleteTree(target, parent)
    }

    private fun deleteOwnedCacheArtifact(artifact: File) {
        if (!artifact.exists()) return
        val parent = appContext.cacheDir.canonicalFile
        val target = artifact.canonicalFile
        check(target.parentFile == parent) { "Refusing to remove a cache artifact outside MyMemo storage" }
        deleteTree(target, parent)
    }

    private fun deleteTree(target: File, permittedRoot: File) {
        val canonicalTarget = target.canonicalFile
        check(canonicalTarget.path.startsWith("${permittedRoot.path}${File.separator}")) {
            "Refusing to remove a path outside MyMemo storage"
        }
        if (canonicalTarget.isDirectory) {
            canonicalTarget.listFiles()?.forEach { child -> deleteTree(child, permittedRoot) }
        }
        if (!canonicalTarget.delete() && canonicalTarget.exists()) {
            throw IOException("MyMemo could not remove ${canonicalTarget.name}")
        }
    }

    private companion object {
        const val THUMBNAILS_DIRECTORY = "thumbs"
        const val INGESTION_TEMP_PREFIX = "m0-ingest-"
        const val PREVIEW_TEMP_PREFIX = "m0-preview-"
        // This is M0's local cache only. Clearing it never revokes a Play purchase; a configured
        // billing client may restore the purchase from Google Play later.
        const val PLAY_ENTITLEMENT_PREFS = "m0_play_entitlement_cache_v2"
        const val VERIFIED_ENTITLEMENT_PREFS = "m0_verified_play_entitlement_v1"
    }
}
