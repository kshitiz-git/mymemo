package app.m0.intelligence.lifecycle

import app.m0.intelligence.device.MemoryCost

/**
 * DECISIONS 4.6: the answer model and the embedder are never resident together. This is the one
 * exception: when the device budget holds both, keeping them avoids reloading hundreds of
 * megabytes on every question, and keeps the answer model's KV cache alive between turns.
 *
 * Unknown always means no. A budget that has not been measured, or an answer model whose real
 * geometry has not been read from its GGUF yet, never relaxes the rule.
 */
object ModelResidency {

    /**
     * @param budgetBytes what the device lets M0 occupy (`DeviceProfile.usableBytes`), or null.
     * @param generator the answer model's cost at the current config, or null before its first load.
     *   It already includes the app's own overhead, which is therefore counted once.
     * @param embedderBytes the embedding model's cost.
     */
    fun bothFit(budgetBytes: Long?, generator: MemoryCost?, embedderBytes: Long): Boolean {
        if (budgetBytes == null || generator == null) return false
        return generator.totalBytes + embedderBytes <= budgetBytes
    }
}
