package app.m0.intelligence.inference

import java.security.MessageDigest

/**
 * The file name of a saved prefix KV state. A state is only valid for the exact model file, context
 * shape and prefix text it was made from, so all of them go into the name: a different model, a
 * downgraded shape or a renamed assistant simply finds no file and reads the prefix again. Only a
 * hash of the prefix is used, so the text never appears on disk outside the app's own state file.
 */
internal object PrefixStateKey {

    fun of(modelPath: String, modelBytes: Long, modelModifiedMs: Long, shape: List<Int>, prefix: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$modelPath|$modelBytes|$modelModifiedMs|${shape.joinToString(",")}|$prefix".toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) } + FILE_SUFFIX
    }

    const val FILE_SUFFIX = ".kvstate"
}
