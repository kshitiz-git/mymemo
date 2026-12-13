package app.m0.ui.shared

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.m0.core.data.backup.BackupManager
import app.m0.core.data.backup.BackupManifest
import app.m0.core.design.theme.M0ThemeTokens
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Import flow in two steps. Step 1 takes the passphrase and decrypts the backup far enough to read
 * its manifest (nothing is restored, so a wrong passphrase is caught here). Step 2 shows what is
 * inside and only then offers Restore, which hands the passphrase to [onConfirm].
 */
@Composable
internal fun BackupImportDialog(
    backupManager: BackupManager?,
    sourceUri: Uri?,
    onConfirm: (passphrase: String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val spacing = M0ThemeTokens.spacing
    val scope = rememberCoroutineScope()

    var passphrase by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var manifest by remember { mutableStateOf<BackupManifest?>(null) }

    val preview = manifest

    AlertDialog(
        onDismissRequest = { if (!checking) onDismiss() },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text(if (preview == null) "Import backup" else "Restore this backup?", style = typography.cardTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                if (preview == null) {
                    Text("Enter the passphrase used when creating this backup file.", style = typography.body)
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = {
                            passphrase = it
                            error = null
                        },
                        label = { Text("Passphrase") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        isError = error != null,
                        enabled = !checking,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.border
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    error?.let { Text(it, style = typography.body.copy(color = colors.destructive)) }
                } else {
                    Text(backupSummary(preview), style = typography.body)
                    Text(
                        "Restoring replaces everything currently in MyMemo on this phone. Original files are not part of a " +
                            "backup, so documents whose files are not on this phone will show as missing.",
                        style = typography.body
                    )
                }
            }
        },
        confirmButton = {
            if (preview == null) {
                TextButton(
                    enabled = passphrase.isNotEmpty() && !checking,
                    onClick = {
                        val manager = backupManager
                        val uri = sourceUri
                        if (manager == null || uri == null) {
                            error = "Backup restore is not available right now."
                            return@TextButton
                        }
                        checking = true
                        error = null
                        scope.launch {
                            val result = manager.readBackupManifest(uri, passphrase.toCharArray())
                            checking = false
                            result.onSuccess { manifest = it }
                            result.onFailure { error = it.message ?: "This backup could not be read." }
                        }
                    }
                ) {
                    Text(if (checking) "Checking…" else "Check backup", style = typography.button.copy(color = colors.accent))
                }
            } else {
                TextButton(onClick = { onConfirm(passphrase) }) {
                    Text("Restore", style = typography.button.copy(color = colors.accent))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (preview == null) onDismiss() else manifest = null }, enabled = !checking) {
                Text(if (preview == null) "Cancel" else "Back", style = typography.button.copy(color = colors.textSecondary))
            }
        }
    )
}

/** "This backup has 128 documents, 54 memories and 12 chats. Made on 10 Nov 2026, 14:03 with M0 1.0.0." */
internal fun backupSummary(manifest: BackupManifest): String {
    val counts = listOfNotNull(
        manifest.documentCount?.let { countOf(it, "document", "documents") },
        manifest.memoryCount?.let { countOf(it, "memory", "memories") },
        manifest.entityCount?.let { countOf(it, "entity", "entities") },
        manifest.chatCount?.let { countOf(it, "chat", "chats") }
    )
    val contents = when {
        counts.isEmpty() -> "This backup has no item counts (it was made by an older version of MyMemo)."
        counts.size == 1 -> "This backup has ${counts.single()}."
        else -> "This backup has ${counts.dropLast(1).joinToString(", ")} and ${counts.last()}."
    }
    val made = buildString {
        if (manifest.createdAtEpochMs > 0) {
            append(" Made on ")
            append(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(manifest.createdAtEpochMs)))
            manifest.appVersion?.let { append(" with MyMemo $it") }
            append('.')
        }
    }
    return contents + made
}

private fun countOf(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
