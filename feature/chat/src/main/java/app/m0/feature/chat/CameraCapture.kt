package app.m0.feature.chat

import android.content.Context
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Must equal the `<provider>` authority in the app manifest. */
internal fun photoAuthority(context: Context): String = "${context.packageName}.fileprovider"

/**
 * An empty file in app-private storage for the camera app to write into. The path matches
 * `res/xml/file_paths.xml`; nothing here is visible to other apps except through the provider.
 */
internal fun newPhotoFile(context: Context, now: Long = System.currentTimeMillis()): File {
    val directory = File(context.filesDir, PHOTO_DIRECTORY).apply { mkdirs() }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
    return File(directory, "M0_$stamp.jpg")
}

internal fun photoUri(context: Context, file: File) =
    FileProvider.getUriForFile(context, photoAuthority(context), file)

internal const val PHOTO_DIRECTORY = app.m0.core.domain.storage.AppStorage.CAMERA_PHOTOS_DIRECTORY
