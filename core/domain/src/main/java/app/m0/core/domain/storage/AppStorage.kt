package app.m0.core.domain.storage

/** Directory names under `Context.filesDir` that more than one module reads or clears. */
object AppStorage {
    /**
     * Photos taken from the chat attach sheet. A photo is an imported document's source file, so
     * it is removed with the document (deletion purge) and by "Delete everything".
     */
    const val CAMERA_PHOTOS_DIRECTORY = "camera"
}
