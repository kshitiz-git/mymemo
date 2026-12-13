package app.m0.feature.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import app.m0.core.design.theme.M0ThemeTokens
import kotlinx.coroutines.delay

/** How long typing must pause before the count is read, so each keystroke does not query the database. */
private const val COUNT_DEBOUNCE_MS = 250L

/**
 * "Forget a topic": the user types a word, sees how many memories contain it, and confirms. Nothing
 * is removed until the confirm button, and the button names the number it will remove.
 */
@Composable
fun ForgetTopicDialog(
    countMatches: suspend (topic: String) -> Int,
    onForget: (topic: String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing

    var topic by remember { mutableStateOf("") }
    var matches by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(topic) {
        matches = null
        if (topic.isNotBlank()) {
            delay(COUNT_DEBOUNCE_MS)
            matches = countMatches(topic)
        }
    }

    val count = matches ?: 0
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Forget a topic") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                Text(
                    "Removes every saved memory that contains all of these words. " +
                        "Imported documents are not touched.",
                    style = typography.label.copy(color = colors.textSecondary)
                )
                OutlinedTextField(
                    value = topic,
                    onValueChange = { topic = it },
                    label = { Text("Topic") },
                    singleLine = true
                )
                Text(
                    text = forgetTopicSummary(topic, matches),
                    style = typography.label.copy(color = colors.textSecondary),
                    // The count changes as the user types; TalkBack announces the new number.
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onForget(topic.trim())
                    onDismiss()
                },
                enabled = count > 0
            ) {
                Text(
                    text = if (count > 0) "Forget $count" else "Forget",
                    color = if (count > 0) colors.destructive else colors.textTertiary
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** The line under the topic field: nothing until a word is typed, then how many memories it matches. */
fun forgetTopicSummary(topic: String, matches: Int?): String = when {
    topic.isBlank() -> "Type a word, for example a person, a place or a project."
    matches == null -> "Counting..."
    matches == 0 -> "No saved memory contains that."
    matches == 1 -> "1 memory will be removed."
    else -> "$matches memories will be removed."
}
