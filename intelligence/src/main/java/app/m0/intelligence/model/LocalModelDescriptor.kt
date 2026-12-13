package app.m0.intelligence.model

/**
 * A model's declared role is a hard safety boundary. A generation model cannot be selected for
 * semantic indexing merely because it is stored in a GGUF file.
 */
enum class ModelCapability {
    GENERATION,
    EMBEDDING
}

/** The runtime understands the format, not the filename extension alone. */
enum class LocalModelFormat {
    MEDIAPIPE_TASK,
    GGUF
}

/**
 * Describes a local model without loading it. This keeps model selection/test logic independent
 * of Android UI and native inference runtimes.
 */
data class LocalModelDescriptor(
    val id: String,
    val displayName: String,
    val description: String,
    val format: LocalModelFormat,
    val capabilities: Set<ModelCapability>,
    val minimumMemoryMb: Int,
    val minimumFreeStorageBytes: Long,
    val supportedAbis: Set<String>,
    val embeddingDimension: Int? = null,
    val isBundledDefault: Boolean = false
) {
    init {
        require(id.isNotBlank()) { "Model id cannot be blank" }
        require(displayName.isNotBlank()) { "Model display name cannot be blank" }
        require(capabilities.isNotEmpty()) { "A model must declare at least one capability" }
        require(minimumMemoryMb > 0) { "Model minimum memory must be positive" }
        require(minimumFreeStorageBytes > 0) { "Model storage requirement must be positive" }
        require(supportedAbis.isNotEmpty()) { "A model must declare supported ABIs" }
        if (ModelCapability.EMBEDDING in capabilities) {
            require(embeddingDimension != null && embeddingDimension > 0) {
                "Embedding models must declare a positive output dimension"
            }
        } else {
            require(embeddingDimension == null) {
                "Only embedding models may declare an embedding dimension"
            }
        }
    }

    fun supports(capability: ModelCapability): Boolean = capability in capabilities
}

/**
 * Catalogue entries are declarations, not evidence that a model weight has been packaged. The
 * runtime resolver is responsible for reporting whether the corresponding local file exists and
 * is verified.
 */
object DefaultLocalModelCatalogue {
    const val ARM64_V8A = "arm64-v8a"
    const val X86_64 = "x86_64"

    val gemma3_1b = LocalModelDescriptor(
        id = "gemma-3-1b-it",
        displayName = "Gemma 3 1B",
        description = "Default grounded-answer model for the personal edition.",
        format = LocalModelFormat.GGUF,
        capabilities = setOf(ModelCapability.GENERATION),
        minimumMemoryMb = 2048,
        minimumFreeStorageBytes = 750L * MEBIBYTE,
        supportedAbis = setOf(ARM64_V8A, X86_64),
        isBundledDefault = true
    )

    val embeddingGemma = LocalModelDescriptor(
        id = "embeddinggemma-308m-q-256d",
        displayName = "EmbeddingGemma 308M",
        description = "Default multilingual semantic-search model for the personal edition.",
        format = LocalModelFormat.GGUF,
        capabilities = setOf(ModelCapability.EMBEDDING),
        minimumMemoryMb = 1024,
        minimumFreeStorageBytes = 300L * MEBIBYTE,
        supportedAbis = setOf(ARM64_V8A, X86_64),
        embeddingDimension = 768,
        isBundledDefault = true
    )

    val defaults: List<LocalModelDescriptor> = listOf(gemma3_1b, embeddingGemma)

    private const val MEBIBYTE = 1024L * 1024L
}

enum class ModelCompatibilityStatus {
    READY,
    MAY_BE_SLOW,
    INSUFFICIENT_STORAGE,
    UNSUPPORTED_PROCESSOR
}

data class ModelDeviceProfile(
    val supportedAbis: Set<String>,
    val availableStorageBytes: Long,
    val memoryClassMb: Int
)

data class ModelCompatibilityReport(
    val status: ModelCompatibilityStatus,
    val detail: String
)

/** Pure compatibility checks; native loading is still separately verified before activation. */
object ModelCompatibilityEvaluator {
    fun evaluate(
        descriptor: LocalModelDescriptor,
        device: ModelDeviceProfile
    ): ModelCompatibilityReport = when {
        descriptor.supportedAbis.none { it in device.supportedAbis } -> {
            ModelCompatibilityReport(
                status = ModelCompatibilityStatus.UNSUPPORTED_PROCESSOR,
                detail = "This model has no native runtime for the device processor."
            )
        }

        device.availableStorageBytes < descriptor.minimumFreeStorageBytes -> {
            ModelCompatibilityReport(
                status = ModelCompatibilityStatus.INSUFFICIENT_STORAGE,
                detail = "Free storage is below the model safety requirement."
            )
        }

        device.memoryClassMb < descriptor.minimumMemoryMb -> {
            ModelCompatibilityReport(
                status = ModelCompatibilityStatus.MAY_BE_SLOW,
                detail = "The device can try this model, but memory pressure may make it slow."
            )
        }

        else -> ModelCompatibilityReport(
            status = ModelCompatibilityStatus.READY,
            detail = "The device meets the model's declared local requirements."
        )
    }
}

/** A generator and an embedder are selected independently and validated before persistence. */
data class LocalModelSelection(
    val generatorModelId: String,
    val embedderModelId: String
) {
    fun validate(catalogue: Collection<LocalModelDescriptor>): List<String> {
        val byId = catalogue.associateBy(LocalModelDescriptor::id)
        val generator = byId[generatorModelId]
        val embedder = byId[embedderModelId]
        return buildList {
            if (generator?.supports(ModelCapability.GENERATION) != true) {
                add("Selected answer model does not support generation.")
            }
            if (embedder?.supports(ModelCapability.EMBEDDING) != true) {
                add("Selected search model does not support embeddings.")
            }
        }
    }

    companion object {
        val Default = LocalModelSelection(
            generatorModelId = DefaultLocalModelCatalogue.gemma3_1b.id,
            embedderModelId = DefaultLocalModelCatalogue.embeddingGemma.id
        )
    }
}
