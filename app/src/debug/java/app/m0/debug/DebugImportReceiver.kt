package app.m0.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.m0.M0Application
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Evaluation copy only. `adb shell am broadcast -a app.m0.debug.IMPORT -p app.m0.personal.eval`
 * imports every file pushed to the app's external `files/corpus/` folder through the normal import
 * path (the same as picking files in the app). Files are copied under `files/camera/`, the folder the
 * app's FileProvider already serves, so the import sees real file names and sizes. Does nothing in
 * any other package, so the owner's app can never be filled with test files.
 */
class DebugImportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!isEvalApp(context)) return
        val app = context.applicationContext as? M0Application ?: return
        scope.launch {
            runCatching {
                // Asking Android for the folder (not building the path) makes it hand the folder to
                // the app: one created by `adb shell mkdir` belongs to the shell and cannot be read.
                val source = app.getExternalFilesDir("corpus") ?: error("no external files dir")
                val target = File(app.filesDir, "camera/eval-corpus").apply { mkdirs() }
                val files = source.listFiles()?.filter { it.isFile }.orEmpty().sortedBy { it.name }
                val uris = files.map { file ->
                    val copy = File(target, file.name)
                    file.copyTo(copy, overwrite = true)
                    FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", copy).toString()
                }
                val imported = app.folderRepository.importFiles(uris)
                android.util.Log.i(TAG, "files=${files.size} imported=$imported")
            }.onFailure { android.util.Log.w(TAG, "import failed", it) }
        }
    }

    private companion object {
        const val TAG = "EvalImport"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
