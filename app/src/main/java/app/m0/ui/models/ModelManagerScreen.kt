package app.m0.ui.models

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.m0.core.design.theme.M0ThemeTokens
import app.m0.intelligence.device.DeviceProfile
import app.m0.intelligence.device.RuntimeConfig
import app.m0.intelligence.device.RuntimePolicyEngine
import app.m0.models.ImportedGgufModel
import app.m0.models.LocalModelManager
import app.m0.models.LocalModelManagerState
import app.m0.models.LocalModelRole
import app.m0.runtime.AdaptiveRuntime
import kotlinx.coroutines.launch

/** Personal Model Manager. Imports stay in app-private storage and require no account or payment. */
@Composable
fun ModelManagerScreen(
    modelManager: LocalModelManager,
    adaptiveRuntime: AdaptiveRuntime,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by modelManager.state.collectAsState()
    val profile by adaptiveRuntime.profile.collectAsState()
    val runtimeConfig by adaptiveRuntime.config.collectAsState()
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val shapes = M0ThemeTokens.shapes
    val spacing = M0ThemeTokens.spacing
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importError = null
            pendingImportUri = uri
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.base)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.s, vertical = spacing.s),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
            }
            Text("Local models", style = typography.cardTitle, modifier = Modifier.weight(1f))
            IconButton(onClick = { filePicker.launch(arrayOf("application/octet-stream", "*/*")) }) {
                Icon(Icons.Outlined.Add, contentDescription = "Import GGUF model", tint = colors.textPrimary)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = spacing.screenPadding,
                vertical = spacing.s
            ),
            verticalArrangement = Arrangement.spacedBy(spacing.s)
        ) {
            item {
                Text("YOUR PHONE", style = typography.sectionHeader)
                Spacer(Modifier.height(spacing.xs))
                DeviceCapabilityCard(profile = profile, config = runtimeConfig)
            }
            item {
                Text("ON THIS DEVICE", style = typography.sectionHeader)
                Spacer(Modifier.height(spacing.xs))
                Text(
                    "Models run entirely on your phone. MyMemo keeps one model loaded at a time so it stays usable on normal Android devices.",
                    style = typography.body.copy(color = colors.textSecondary)
                )
            }
            item {
                Button(
                    onClick = { filePicker.launch(arrayOf("application/octet-stream", "*/*")) },
                    shape = shapes.primaryButton,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = spacing.minTouchTarget)
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                    Spacer(Modifier.width(spacing.xs))
                    Text("Import .gguf model", style = typography.button)
                }
            }
            item {
                val activeGen = state.selectedGenerator
                val hasAnyGen = state.installedModels.any { it.role == LocalModelRole.GENERATOR }
                val title = activeGen?.displayName ?: "Gemma 3 1B IT"
                val detail = when {
                    activeGen != null -> "Selected answer model · ${activeGen.sizeBytes / (1024 * 1024)} MB"
                    hasAnyGen -> "Answer model installed · select below"
                    else -> "Default answer model · official asset not installed"
                }
                val status = when {
                    activeGen != null -> "Active"
                    hasAnyGen -> "Installed"
                    else -> "Not installed"
                }
                ModelStatusCard(title = title, detail = detail, status = status, isSuccess = activeGen != null)
            }
            item {
                val activeEmb = state.selectedEmbedder
                val hasAnyEmb = state.installedModels.any { it.role == LocalModelRole.EMBEDDER }
                val title = activeEmb?.displayName ?: "EmbeddingGemma 300M"
                val detail = when {
                    activeEmb != null -> "Selected search model · dim ${activeEmb.embeddingDimension ?: 256} · ${activeEmb.sizeBytes / (1024 * 1024)} MB"
                    hasAnyEmb -> "Embedding model installed · select below"
                    else -> "Default semantic-search model · official asset not installed"
                }
                val status = when {
                    activeEmb != null -> "Active"
                    hasAnyEmb -> "Installed"
                    else -> "Not installed"
                }
                ModelStatusCard(title = title, detail = detail, status = status, isSuccess = activeEmb != null)
            }
            item {
                Spacer(Modifier.height(spacing.s))
                Text("IMPORTED MODELS", style = typography.sectionHeader)
            }
            if (state.installedModels.isEmpty()) {
                item {
                    Text(
                        "No custom model is installed. Import a compatible .gguf file from this phone to test it.",
                        style = typography.body.copy(color = colors.textSecondary)
                    )
                }
            } else {
                items(state.installedModels, key = ImportedGgufModel::id) { model ->
                    ImportedModelCard(
                        model = model,
                        state = state,
                        profile = profile,
                        onSelect = modelManager::select
                    )
                }
            }
            importError?.let { message ->
                item {
                    Text(message, style = typography.label.copy(color = colors.destructive))
                }
            }
            item {
                Text(
                    "Use an answer GGUF for chat and an embedding GGUF for semantic search. An answer model is never silently used as an embedding model.",
                    style = typography.label.copy(color = colors.textSecondary)
                )
            }
        }
    }

    pendingImportUri?.let { uri ->
        ImportGgufDialog(
            onDismiss = { pendingImportUri = null },
            onImport = { name, description, role ->
                // The dialog owns its own progress state; close it only after a durable import.
                modelManager.importGguf(uri, name, role, description)
            },
            onSuccess = { pendingImportUri = null },
            onFailure = { error ->
                importError = error
                pendingImportUri = null
            }
        )
    }
}

/**
 * What M0 measured about this phone, and the shape it chose because of it. Shown here rather than
 * buried in a log because "why is it slow" and "why is it short" both have an answer, and the answer
 * is on this card.
 */
@Composable
private fun DeviceCapabilityCard(profile: DeviceProfile, config: RuntimeConfig) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val shapes = M0ThemeTokens.shapes
    val spacing = M0ThemeTokens.spacing

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border, shapes.card)
            .background(colors.surface, shapes.card)
            .padding(spacing.m),
        verticalArrangement = Arrangement.spacedBy(spacing.xxs)
    ) {
        Text(
            "${formatBytes(profile.totalRamBytes)} RAM · ${profile.cores} cores",
            style = typography.cardTitle
        )
        Text(
            "${formatBytes(profile.availRamBytes)} free right now · " +
                "MyMemo will use up to ${formatBytes(profile.usableBytes)}",
            style = typography.body.copy(color = colors.textSecondary)
        )
        Spacer(Modifier.height(spacing.xxs))
        Text(
            "Conversation memory ${config.contextTokens} tokens · ${config.threads} threads · " +
                "replies up to ${config.openTokenLimit} tokens",
            style = typography.label.copy(color = colors.textSecondary)
        )
        Text(config.reason, style = typography.chip.copy(color = colors.textTertiary))
        if (profile.thermalPressure) {
            Text("Phone is warm — running smaller for now", style = typography.chip.copy(color = colors.uncertain))
        }
        if (profile.powerPressure) {
            Text("Battery saver is on — running smaller for now", style = typography.chip.copy(color = colors.uncertain))
        }
    }
}

/** Plain words for whether this model can actually run here, from the same budget the app uses. */
@Composable
private fun ModelFitBadge(profile: DeviceProfile, model: ImportedGgufModel) {
    if (model.role != LocalModelRole.GENERATOR) return
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography

    val fits = RuntimePolicyEngine.fits(profile = profile, modelWeightsBytes = model.sizeBytes)
    val headroom = profile.usableBytes - model.sizeBytes
    val label: String
    val tint = when {
        !fits -> {
            label = "Too large for this phone right now"
            colors.destructive
        }
        headroom < COMFORTABLE_HEADROOM_BYTES -> {
            label = "Tight fit — expect shorter replies"
            colors.uncertain
        }
        else -> {
            label = "Fits comfortably on this phone"
            colors.confirmed
        }
    }
    Text(label, style = typography.chip.copy(color = tint))
}

private const val COMFORTABLE_HEADROOM_BYTES = 400L * 1024L * 1024L

@Composable
private fun ModelStatusCard(
    title: String,
    detail: String,
    status: String,
    isSuccess: Boolean = false
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val shapes = M0ThemeTokens.shapes
    val spacing = M0ThemeTokens.spacing
    val statusColor = when {
        isSuccess -> colors.confirmed
        status == "Installed" -> colors.accent
        else -> colors.uncertain
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border, shapes.card)
            .background(colors.surface, shapes.card)
            .padding(spacing.m),
        verticalArrangement = Arrangement.spacedBy(spacing.xxs)
    ) {
        Text(title, style = typography.cardTitle)
        Text(detail, style = typography.body.copy(color = colors.textSecondary))
        Text(status, style = typography.chip.copy(color = statusColor))
    }
}

@Composable
private fun ImportedModelCard(
    model: ImportedGgufModel,
    state: LocalModelManagerState,
    profile: DeviceProfile,
    onSelect: (String, LocalModelRole) -> Unit
) {
    val colors = M0ThemeTokens.colors
    val typography = M0ThemeTokens.typography
    val shapes = M0ThemeTokens.shapes
    val spacing = M0ThemeTokens.spacing
    val selected = when (model.role) {
        LocalModelRole.GENERATOR -> state.generatorModelId == model.id
        LocalModelRole.EMBEDDER -> state.embedderModelId == model.id
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (selected) colors.accent else colors.border, shapes.card)
            .background(colors.surface, shapes.card)
            .padding(spacing.m),
        verticalArrangement = Arrangement.spacedBy(spacing.xs)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(model.displayName, style = typography.cardTitle, modifier = Modifier.weight(1f))
            if (selected) {
                Icon(Icons.Outlined.CheckCircle, contentDescription = "Selected", tint = colors.confirmed)
            }
        }
        Text(
            buildString {
                append(if (model.role == LocalModelRole.GENERATOR) "Answer model" else "Embedding model")
                if (model.embeddingDimension != null) append(" · ${model.embeddingDimension} dimensions")
                append(" · ${formatBytes(model.sizeBytes)}")
            },
            style = typography.label.copy(color = colors.textSecondary)
        )
        ModelFitBadge(profile = profile, model = model)
        model.description.takeIf(String::isNotBlank)?.let {
            Text(it, style = typography.body.copy(color = colors.textSecondary))
        }
        OutlinedButton(
            onClick = { onSelect(model.id, model.role) },
            enabled = !selected,
            modifier = Modifier.fillMaxWidth().heightIn(min = spacing.minTouchTarget)
        ) {
            Text(
                if (selected) "Selected" else if (model.role == LocalModelRole.GENERATOR) {
                    "Use for answers"
                } else {
                    "Use for semantic search"
                }
            )
        }
    }
}

@Composable
private fun ImportGgufDialog(
    onDismiss: () -> Unit,
    onImport: suspend (String, String, LocalModelRole) -> Result<ImportedGgufModel>,
    onSuccess: () -> Unit,
    onFailure: (String) -> Unit
) {
    val colors = M0ThemeTokens.colors
    val spacing = M0ThemeTokens.spacing
    val coroutineScope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(LocalModelRole.GENERATOR) }
    var isImporting by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isImporting) onDismiss() },
        title = { Text("Import local model") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                Text("MyMemo copies the selected .gguf into private app storage. The original file stays untouched.")
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    enabled = !isImporting,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    enabled = !isImporting,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("This file is a", fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    OutlinedButton(
                        onClick = { role = LocalModelRole.GENERATOR },
                        enabled = !isImporting && role != LocalModelRole.GENERATOR
                    ) { Text("Answer model") }
                    OutlinedButton(
                        onClick = { role = LocalModelRole.EMBEDDER },
                        enabled = !isImporting && role != LocalModelRole.EMBEDDER
                    ) { Text("Embedding model") }
                }
                if (role == LocalModelRole.EMBEDDER) {
                    Text(
                        "MyMemo will load the GGUF once and read its embedding dimension automatically.",
                        color = colors.textSecondary
                    )
                }
                validationError?.let { Text(it, color = colors.destructive) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isImporting,
                onClick = {
                    if (name.isBlank()) {
                        validationError = "Enter a name."
                        return@TextButton
                    }
                    coroutineScope.launch {
                        isImporting = true
                        validationError = null
                        onImport(name, description, role)
                            .onSuccess { onSuccess() }
                            .onFailure { error ->
                                isImporting = false
                                onFailure(error.message ?: "MyMemo could not import that model.")
                            }
                    }
                }
            ) { Text(if (isImporting) "Importing…" else "Import") }
        },
        dismissButton = {
            if (!isImporting) TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun formatBytes(value: Long): String = when {
    value >= 1_073_741_824L -> "%.2f GB".format(value / 1_073_741_824.0)
    value >= 1_048_576L -> "%.0f MB".format(value / 1_048_576.0)
    else -> "%.0f KB".format(value / 1_024.0)
}
